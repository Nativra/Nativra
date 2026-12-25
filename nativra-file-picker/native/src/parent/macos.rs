use super::{ParentError, Request, Selection};
use crate::{DialogConfig, DialogKind};
use block2::RcBlock;
use dispatch2::{run_on_main, MainThreadBound};
use jni::objects::{GlobalRef, JObject};
use jni::JNIEnv;
use objc2::rc::{autoreleasepool, Retained};
use objc2::MainThreadMarker;
use objc2_app_kit::{
    NSModalResponse, NSModalResponseCancel, NSModalResponseOK, NSOpenPanel, NSSavePanel, NSView,
    NSWindow,
};
use objc2_foundation::{NSArray, NSString, NSURL};
use std::path::PathBuf;
use std::ptr::NonNull;
use std::sync::mpsc;
use std::time::Duration;

// Holding the Java resource preserves the identity of the original peer, including across
// dispose/recreate. It does not prevent AWT from retiring that peer and zeroing its pointer.
pub(super) struct Parent(GlobalRef);

impl Parent {
    pub(super) fn acquire(env: &mut JNIEnv, owner: &JObject) -> Result<Self, ParentError> {
        let unsupported =
            || ParentError::Unsupported("The macOS AWT peer implementation is unsupported");
        let peer = env
            .get_field(owner, "peer", "Ljava/awt/peer/ComponentPeer;")?
            .l()?;
        if peer.is_null() {
            return Err(ParentError::Stale);
        }
        if !env.is_instance_of(&peer, "sun/lwawt/LWWindowPeer")? {
            return Err(unsupported());
        }
        let window = env
            .call_method(
                peer,
                "getPlatformWindow",
                "()Lsun/lwawt/PlatformWindow;",
                &[],
            )?
            .l()?;
        let class = env.get_object_class(&window)?;
        let expected = env.find_class("sun/lwawt/macosx/CPlatformWindow")?;
        if !env.is_same_object(&class, expected)? {
            return Err(unsupported());
        }
        Ok(Self(env.new_global_ref(window)?))
    }

    fn retain_window(
        &self,
        env: &mut JNIEnv,
        _main: MainThreadMarker,
    ) -> Result<Retained<NSWindow>, ParentError> {
        // OpenJDK's CFRetainedResource protects ptr with this read/write lock.
        // Acquire a strong native reference while disposal is excluded, inside a bounded
        // JNI local frame so the permanently-attached AppKit main thread never leaks local refs.
        let resource = self.0.as_obj();
        env.with_local_frame(8, |env| -> Result<Retained<NSWindow>, ParentError> {
            let read_lock = env
                .get_field(resource, "readLock", "Ljava/util/concurrent/locks/Lock;")?
                .l()?;
            env.call_method(&read_lock, "lock", "()V", &[])?;
            let pointer = env.get_field(resource, "ptr", "J");
            let window = match pointer.and_then(|value| value.j()) {
                Ok(address) => checked_pointer(address)
                    // SAFETY: the exact AWT platform window class owns this NSWindow while the
                    // read lock is held. The retained reference is only accessed/released on main.
                    .and_then(|ptr| unsafe { Retained::retain(ptr.as_ptr()) })
                    .ok_or(ParentError::Stale),
                Err(err) => {
                    // Clear any pending JNI exception BEFORE unlocking readLock; calling JNI
                    // CallVoidMethod with a pending exception is JNI UB and would deadlock dispose().
                    if env.exception_check().unwrap_or(false) {
                        let _ = env.exception_clear();
                    }
                    Err(ParentError::from(err))
                }
            };
            let unlock_result = env.call_method(read_lock, "unlock", "()V", &[]);
            if let Err(err) = unlock_result {
                return Err(window.err().unwrap_or_else(|| ParentError::from(err)));
            }
            window
        })
    }
}

fn checked_pointer(address: i64) -> Option<NonNull<NSWindow>> {
    if address as usize % std::mem::align_of::<usize>() != 0 {
        return None;
    }
    NonNull::new(address as *mut NSWindow)
}

struct Sheet {
    window: Retained<NSWindow>,
    view: Retained<NSView>,
    panel: Retained<NSSavePanel>,
}

impl Sheet {
    fn owner_is_visible(&self) -> bool {
        self.window.isVisible()
            && self
                .view
                .window()
                .is_some_and(|window| std::ptr::eq(&*window, &*self.window))
    }
}

pub(super) fn show(parent: &Parent, config: &DialogConfig, guard: &Request) -> Selection {
    // Waiting for a sheet on AppKit main would stop its own completion callback.
    if MainThreadMarker::new().is_some() {
        return Err(ParentError::Unsupported(
            "The picker worker cannot wait on the AppKit main thread",
        ));
    }
    let (send, result) = mpsc::channel();
    let sheet = run_on_main(|main| {
        autoreleasepool(|_| {
            guard.require_current()?;
            let mut env = guard.vm.attach_current_thread()?;
            let window = parent.retain_window(&mut env, main)?;
            let view = window.contentView().ok_or(ParentError::Stale)?;
            let panel = build_panel(config, main);
            let sheet = Sheet {
                window,
                view,
                panel,
            };
            guard.require_current()?;
            if !sheet.owner_is_visible() {
                return Err(ParentError::Stale);
            }
            if sheet.window.attachedSheet().is_some() {
                return Err(ParentError::Native(
                    "The AppKit parent already has an active sheet".into(),
                ));
            }
            let panel = sheet.panel.clone();
            let completion = RcBlock::new(move |response: NSModalResponse| {
                // This is the actual AppKit callback thread, not the JVM EDT.
                if MainThreadMarker::new().is_none() {
                    let _ = send.send(Err(ParentError::Native(
                        "AppKit completion ran off main".into(),
                    )));
                    return;
                }
                let selection = classify_response(response, || selection(&panel));
                panel.orderOut(None);
                let _ = send.send(selection);
            });
            sheet
                .panel
                .beginSheetModalForWindow_completionHandler(&sheet.window, &completion);
            Ok(MainThreadBound::new(sheet, main))
        })
    })?;

    loop {
        match result.recv_timeout(Duration::from_millis(100)) {
            Ok(selection) => return selection,
            Err(mpsc::RecvTimeoutError::Disconnected) => {
                return Err(ParentError::Native(
                    "The AppKit panel lost its completion handler".into(),
                ));
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
        }
        let current = guard.require_current();
        let invalid = run_on_main(|main| {
            let sheet = sheet.get(main);
            if current.is_ok() && sheet.owner_is_visible() {
                return false;
            }
            // End only this sheet. Never affect a replacement panel or window.
            if sheet
                .panel
                .sheetParent()
                .is_some_and(|window| std::ptr::eq(&*window, &*sheet.window))
            {
                sheet
                    .window
                    .endSheet_returnCode(&sheet.panel, NSModalResponseCancel);
            }
            sheet.panel.orderOut(None);
            true
        });
        if invalid {
            return current.and(Err(ParentError::Stale));
        }
    }
}

fn build_panel(config: &DialogConfig, main: MainThreadMarker) -> Retained<NSSavePanel> {
    let panel = match &config.kind {
        DialogKind::SaveFile { .. } => NSSavePanel::savePanel(main),
        kind => {
            let panel = NSOpenPanel::openPanel(main);
            let is_directory = matches!(kind, DialogKind::PickDirectory);
            panel.setCanChooseFiles(!is_directory);
            panel.setCanChooseDirectories(is_directory);
            panel.setAllowsMultipleSelection(matches!(
                kind,
                DialogKind::PickFiles { multiple: true }
            ));
            Retained::into_super(panel)
        }
    };
    if let Some(title) = &config.title {
        panel.setMessage(Some(&NSString::from_str(title)));
    }
    if let Some(folder) = &config.initial_directory {
        panel.setDirectoryURL(Some(&NSURL::fileURLWithPath_isDirectory(
            &NSString::from_str(folder),
            true,
        )));
    }
    if let DialogKind::SaveFile {
        default_name: Some(name),
    } = &config.kind
    {
        panel.setNameFieldStringValue(&NSString::from_str(name));
    }
    if !config.extensions.is_empty() {
        #[allow(deprecated)]
        panel.setAllowedFileTypes(Some(&appkit_file_types(&config.extensions)));
        panel.setAllowsOtherFileTypes(false);
    }
    panel
}

fn appkit_file_types(extensions: &[String]) -> Retained<NSArray<NSString>> {
    let extensions: Vec<_> = extensions.iter().map(|ext| NSString::from_str(ext)).collect();
    NSArray::from_retained_slice(&extensions)
}

fn classify_response(response: NSModalResponse, selected: impl FnOnce() -> Selection) -> Selection {
    if response == NSModalResponseOK {
        selected()
    } else if response == NSModalResponseCancel {
        Ok(Vec::new())
    } else {
        Err(ParentError::Native(format!(
            "The AppKit panel returned modal response {response}"
        )))
    }
}

fn selection(panel: &NSSavePanel) -> Selection {
    let paths = if let Some(open) = panel.downcast_ref::<NSOpenPanel>() {
        open.URLs()
            .iter()
            .map(|url| local_path(&url))
            .collect::<Result<Vec<_>, _>>()?
    } else {
        let url = panel
            .URL()
            .ok_or_else(|| ParentError::Native("Missing AppKit save URL".into()))?;
        vec![local_path(&url)?]
    };
    if paths.is_empty() {
        return Err(ParentError::Native(
            "Empty successful AppKit selection".into(),
        ));
    }
    Ok(paths)
}

fn local_path(url: &NSURL) -> Result<PathBuf, ParentError> {
    if !url.isFileURL() {
        return Err(ParentError::Native(
            "The AppKit panel returned a non-file URL".into(),
        ));
    }
    url.path()
        .map(|path| PathBuf::from(path.to_string()))
        .ok_or_else(|| ParentError::Native("Missing AppKit file path".into()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn appkit_filter_array_preserves_modern_and_unknown_custom_extensions() {
        autoreleasepool(|_| {
            let extensions = ["webp", "avif", "heic", "heif", "svg", "nckcustom"].map(str::to_owned);
            let actual = appkit_file_types(&extensions);
            assert_eq!(
                actual.iter().map(|value| value.to_string()).collect::<Vec<_>>(),
                extensions
            );
        });
    }

    #[test]
    fn rejects_null_or_misaligned_nswindow_addresses() {
        assert!(checked_pointer(0).is_none());
        assert!(checked_pointer(3).is_none());
        assert!(checked_pointer(16).is_some());
    }

    #[test]
    fn classifies_appkit_abort_separately_from_user_cancellation() {
        assert!(
            classify_response(NSModalResponseCancel, || panic!("cancel has no paths"))
                .unwrap()
                .is_empty()
        );
        assert!(classify_response(-1001, || panic!("abort has no paths")).is_err());
    }
}
