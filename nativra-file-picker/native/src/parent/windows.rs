use super::{jawt, ParentError, Request, Selection};
use crate::{DialogConfig, DialogKind};
use jni::{objects::JObject, JNIEnv};
use std::collections::HashMap;
use std::ffi::OsString;
use std::os::windows::ffi::OsStringExt;
use std::path::PathBuf;
use std::ptr::{null_mut, NonNull};
use std::sync::{
    atomic::{AtomicUsize, Ordering},
    mpsc, Arc, Mutex, OnceLock,
};
use std::time::Duration;
use winapi::shared::{
    minwindef::{LPARAM, WPARAM},
    windef::{HHOOK, HWND},
    wtypesbase::CLSCTX_INPROC_SERVER,
};
use winapi::um::{
    combaseapi::{CoCreateInstance, CoInitializeEx, CoTaskMemFree, CoUninitialize},
    objbase::COINIT_APARTMENTTHREADED,
    processthreadsapi::{GetCurrentProcessId, GetCurrentThreadId},
    shobjidl::{
        IFileDialog, IFileOpenDialog, IFileSaveDialog, FOS_ALLOWMULTISELECT, FOS_FORCEFILESYSTEM,
        FOS_PICKFOLDERS,
    },
    shobjidl_core::{
        CLSID_FileOpenDialog, CLSID_FileSaveDialog, IShellItem, SHCreateItemFromParsingName,
        SIGDN_FILESYSPATH,
    },
    shtypes::COMDLG_FILTERSPEC,
    unknwnbase::IUnknown,
    winnt::HRESULT,
    winuser::*,
};
use winapi::Interface;

const CANCELLED: HRESULT = 0x800704c7_u32 as i32; // HRESULT_FROM_WIN32(ERROR_CANCELLED)
                                                  // Marker data is an integer, never a dereferenceable address.
const PRESENT: usize = 1;
static NEXT_TICKET: AtomicUsize = AtomicUsize::new(1);

pub(super) struct Parent {
    hwnd: usize,
    thread: u32,
    property: Vec<u16>,
}

impl Parent {
    pub(super) fn acquire(env: &mut JNIEnv, owner: &JObject) -> Result<Self, ParentError> {
        jawt::with_platform_info(env, owner, |info| {
            // The first member of JAWT_Win32DrawingSurfaceInfo is the native window union.
            let hwnd = unsafe { *info.cast::<HWND>() };
            let mut process = 0;
            let thread = unsafe { GetWindowThreadProcessId(hwnd, &mut process) };
            if hwnd.is_null()
                || thread == 0
                || process != unsafe { GetCurrentProcessId() }
                || unsafe { IsWindow(hwnd) == 0 || GetAncestor(hwnd, GA_ROOT) != hwnd }
            {
                return Err(ParentError::Stale);
            }
            let ticket = next_ticket()?;
            let property = wide(&format!(
                "io.github.nativra.picker.{ticket}"
            ))?;
            if unsafe { SetPropW(hwnd, property.as_ptr(), PRESENT as _) } == 0 {
                return Err(ParentError::Native(
                    "Could not register the native picker owner on its HWND".into(),
                ));
            }
            Ok(Self {
                hwnd: hwnd as usize,
                thread,
                property,
            })
        })
    }

    fn require_on_owner_thread(&self) -> Result<HWND, ParentError> {
        let hwnd = self.hwnd as HWND;
        if unsafe { GetCurrentThreadId() } != self.thread {
            return Err(ParentError::Unsupported(
                "The picker is off the HWND owner thread",
            ));
        }
        // Only the owner thread can destroy an HWND. The property disappears with that
        // window, including if Win32 has already recycled the number for another peer.
        if unsafe {
            IsWindow(hwnd) == 0
                || IsWindowVisible(hwnd) == 0
                || GetWindowThreadProcessId(hwnd, null_mut()) != self.thread
                || GetPropW(hwnd, self.property.as_ptr()) as usize != PRESENT
        } {
            return Err(ParentError::Stale);
        }
        Ok(hwnd)
    }
}

impl Drop for Parent {
    fn drop(&mut self) {
        // The key is unique to this lease and cannot refer to a replacement window.
        unsafe {
            RemovePropW(self.hwnd as HWND, self.property.as_ptr());
        }
    }
}

fn next_ticket() -> Result<usize, ParentError> {
    NEXT_TICKET
        .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |n| n.checked_add(1))
        .map_err(|_| ParentError::Native("Windows picker identifiers exhausted".into()))
}

type Work = Box<dyn FnOnce() + Send>;
struct Dispatch {
    ticket: usize,
    work: Option<Work>,
}
fn dispatches() -> &'static Mutex<HashMap<u32, Dispatch>> {
    static WORK: OnceLock<Mutex<HashMap<u32, Dispatch>>> = OnceLock::new();
    WORK.get_or_init(Mutex::default)
}

fn dispatch_message() -> u32 {
    static MESSAGE: OnceLock<u32> = OnceLock::new();
    *MESSAGE.get_or_init(|| {
        let name = "io.github.nativra.picker.dispatch\0"
            .encode_utf16()
            .collect::<Vec<_>>();
        unsafe { RegisterWindowMessageW(name.as_ptr()) }
    })
}

unsafe extern "system" fn get_message(code: i32, wp: WPARAM, lp: LPARAM) -> isize {
    if code != HC_ACTION || wp != PM_REMOVE as usize || lp == 0 {
        return CallNextHookEx(null_mut(), code, wp, lp);
    }
    let message = &mut *(lp as *mut MSG);
    if message.message != dispatch_message() || !message.hwnd.is_null() {
        return CallNextHookEx(null_mut(), code, wp, lp);
    }
    let owner = GetCurrentThreadId();
    let work = dispatches().lock().ok().and_then(|mut entries| {
        entries
            .get_mut(&owner)
            .filter(|entry| entry.ticket == message.wParam)?
            .work
            .take()
    });
    if let Some(work) = work {
        message.message = WM_NULL;
        message.wParam = 0;
        let next = CallNextHookEx(null_mut(), code, wp, lp);
        // No global lock is held while COM pumps the toolkit message queue.
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(work));
        return next;
    }
    CallNextHookEx(null_mut(), code, wp, lp)
}

struct Hook(HHOOK);
impl Drop for Hook {
    fn drop(&mut self) {
        unsafe {
            UnhookWindowsHookEx(self.0);
        }
    }
}

pub(super) fn show(
    parent: &Arc<Parent>,
    config: &Arc<DialogConfig>,
    guard: &Arc<Request>,
) -> Selection {
    // The worker communicates asynchronously with the HWND owner. It cannot be that
    // thread itself, because the owner must be able to process the posted message.
    if unsafe { GetCurrentThreadId() } == parent.thread {
        return Err(ParentError::Unsupported(
            "The picker worker cannot wait on the HWND owner thread",
        ));
    }
    let message = dispatch_message();
    if message == 0 {
        return Err(ParentError::Native(
            "Could not allocate the Windows picker dispatch message".into(),
        ));
    }
    let hook = Hook(unsafe {
        SetWindowsHookExW(WH_GETMESSAGE, Some(get_message), null_mut(), parent.thread)
    });
    if hook.0.is_null() {
        return Err(ParentError::Native(
            "Could not dispatch to the native HWND owner thread".into(),
        ));
    }

    let ticket = next_ticket()?;
    let (send, result) = mpsc::channel();
    let work = {
        let parent = parent.clone();
        let config = config.clone();
        let guard = guard.clone();
        Box::new(move || {
            let _ = send.send(show_on_owner(&parent, &config, &guard));
        })
    };
    {
        use std::collections::hash_map::Entry;
        let mut entries = dispatches()
            .lock()
            .map_err(|_| ParentError::Native("Windows picker dispatch is poisoned".into()))?;
        match entries.entry(parent.thread) {
            Entry::Vacant(entry) => {
                entry.insert(Dispatch {
                    ticket,
                    work: Some(work),
                });
            }
            Entry::Occupied(_) => {
                return Err(ParentError::Native(
                    "The Windows owner thread already has an active picker".into(),
                ))
            }
        }
    }
    let selection = if unsafe { PostThreadMessageW(parent.thread, message, ticket, 0) } == 0 {
        Err(ParentError::Stale)
    } else {
        wait_for_dispatch(parent.thread, &result, guard)
    };
    if let Ok(mut entries) = dispatches().lock() {
        entries.remove(&parent.thread);
    }
    selection
}

fn wait_for_dispatch(
    thread: u32,
    result: &mpsc::Receiver<Selection>,
    guard: &Request,
) -> Selection {
    let deadline = std::time::Instant::now() + Duration::from_secs(10);
    loop {
        match result.recv_timeout(Duration::from_millis(100)) {
            Ok(selection) => return selection,
            Err(mpsc::RecvTimeoutError::Disconnected) => {
                return Err(ParentError::Native(
                    "Windows picker owner-thread dispatch did not complete".into(),
                ));
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
        }
        let interruption = guard.require_current().and_then(|()| {
            if std::time::Instant::now() < deadline {
                Ok(())
            } else {
                Err(ParentError::Native(
                    "Windows picker owner thread did not process the request".into(),
                ))
            }
        });
        if let Err(error) = interruption {
            // Retire queued code atomically. Once the hook consumes the work, the UI
            // thread owns it through modal teardown and signals completion itself.
            if let Some(work) = dispatches()
                .lock()
                .ok()
                .and_then(|mut entries| entries.get_mut(&thread)?.work.take())
            {
                drop(work);
                return Err(error);
            }
            return result.recv().unwrap_or_else(|_| {
                Err(ParentError::Native(
                    "Windows picker lost the active request".into(),
                ))
            });
        }
    }
}

thread_local! {
    static CHECK_OWNER: std::cell::RefCell<Option<Box<dyn FnMut()>>> = std::cell::RefCell::default();
}

unsafe extern "system" fn timer_tick(_: HWND, _: u32, _: usize, _: u32) {
    CHECK_OWNER.with(|slot| {
        // Take the closure before calling Close, which can pump messages recursively.
        let check = slot.borrow_mut().take();
        if let Some(mut check) = check {
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(&mut check));
            slot.replace(Some(check));
        }
    });
}

struct OwnerTimer(usize);
impl OwnerTimer {
    fn start(
        dialog: &Com<IFileDialog>,
        parent: &Arc<Parent>,
        guard: &Arc<Request>,
    ) -> Result<Self, ParentError> {
        let timer = unsafe { SetTimer(null_mut(), 0, 100, Some(timer_tick)) };
        if timer == 0 {
            return Err(ParentError::Native(
                "Could not track Windows picker owner lifetime".into(),
            ));
        }
        let parent = parent.clone();
        let guard = guard.clone();
        let dialog = dialog.as_ptr();
        let mut closing = false;
        CHECK_OWNER.with(|slot| {
            slot.replace(Some(Box::new(move || {
                if !closing
                    && (guard.require_current().is_err()
                        || parent.require_on_owner_thread().is_err())
                {
                    closing = true;
                    unsafe {
                        (*dialog).Close(CANCELLED);
                    }
                }
            })))
        });
        Ok(Self(timer))
    }
}
impl Drop for OwnerTimer {
    fn drop(&mut self) {
        unsafe {
            KillTimer(null_mut(), self.0);
        }
        CHECK_OWNER.with(|slot| slot.replace(None));
    }
}

struct ComApartment;
impl Drop for ComApartment {
    fn drop(&mut self) {
        unsafe {
            CoUninitialize();
        }
    }
}

struct Com<T>(NonNull<T>);
impl<T> Com<T> {
    fn from_out(pointer: *mut T) -> Result<Self, ParentError> {
        NonNull::new(pointer)
            .map(Self)
            .ok_or_else(|| ParentError::Native("Windows picker COM returned a null object".into()))
    }
    fn as_ptr(&self) -> *mut T {
        self.0.as_ptr()
    }
}
impl<T> Drop for Com<T> {
    fn drop(&mut self) {
        // All COM interfaces derive from IUnknown.
        unsafe {
            (*self.as_ptr().cast::<IUnknown>()).Release();
        }
    }
}

fn succeeded(operation: &str, hr: HRESULT) -> Result<(), ParentError> {
    if hr < 0 {
        return Err(ParentError::Native(format!(
            "Windows picker {operation} failed ({hr:#010x})"
        )));
    }
    Ok(())
}

fn show_outcome(hr: HRESULT) -> Result<bool, ParentError> {
    if hr == CANCELLED {
        return Ok(false);
    }
    succeeded("Show", hr)?;
    Ok(true)
}

fn wide(value: &str) -> Result<Vec<u16>, ParentError> {
    if value.contains('\0') {
        return Err(ParentError::Native(
            "A Windows picker option contains a NUL".into(),
        ));
    }
    Ok(value.encode_utf16().chain(std::iter::once(0)).collect())
}

fn show_on_owner(parent: &Arc<Parent>, config: &DialogConfig, guard: &Arc<Request>) -> Selection {
    guard.require_current()?;
    parent.require_on_owner_thread()?;
    // SAFETY: all COM interactions and the timer are scoped to this owner thread.
    unsafe {
        succeeded(
            "CoInitializeEx",
            CoInitializeEx(null_mut(), COINIT_APARTMENTTHREADED),
        )?;
        let _apartment = ComApartment;
        let save = matches!(config.kind, DialogKind::SaveFile { .. });
        let (class, interface) = if save {
            (CLSID_FileSaveDialog, IFileSaveDialog::uuidof())
        } else {
            (CLSID_FileOpenDialog, IFileOpenDialog::uuidof())
        };
        let mut pointer = null_mut();
        succeeded(
            "CoCreateInstance",
            CoCreateInstance(
                &class,
                null_mut(),
                CLSCTX_INPROC_SERVER,
                &interface,
                &mut pointer,
            ),
        )?;
        let dialog = Com::<IFileDialog>::from_out(pointer.cast())?;
        let dlg = &*dialog.as_ptr();
        let mut options = 0;
        succeeded("GetOptions", dlg.GetOptions(&mut options))?;
        options |= FOS_FORCEFILESYSTEM;
        let multiple = matches!(config.kind, DialogKind::PickFiles { multiple: true });
        if multiple {
            options |= FOS_ALLOWMULTISELECT;
        }
        if matches!(config.kind, DialogKind::PickDirectory) {
            options |= FOS_PICKFOLDERS;
        }
        succeeded("SetOptions", dlg.SetOptions(options))?;
        if let Some(title) = &config.title {
            succeeded("SetTitle", dlg.SetTitle(wide(title)?.as_ptr()))?;
        }
        if let DialogKind::SaveFile {
            default_name: Some(name),
        } = &config.kind
        {
            succeeded("SetFileName", dlg.SetFileName(wide(name)?.as_ptr()))?;
        }
        if let Some(directory) = &config.initial_directory {
            let normalized = directory.replace('/', "\\");
            let path = std::path::Path::new(&normalized);
            if path.is_dir() {
                let resolved = std::fs::canonicalize(path)
                    .ok()
                    .and_then(|p| {
                        let s = p.to_string_lossy().into_owned();
                        Some(s.strip_prefix(r"\\?\").unwrap_or(&s).to_owned())
                    })
                    .unwrap_or(normalized);
                let mut item = null_mut();
                if SHCreateItemFromParsingName(
                    wide(&resolved)?.as_ptr(),
                    null_mut(),
                    &IShellItem::uuidof(),
                    &mut item,
                ) >= 0
                {
                    if let Ok(item) = Com::<IShellItem>::from_out(item.cast()) {
                        let _ = dlg.SetFolder(item.as_ptr());
                    }
                }
            }
        }
        if !config.extensions.is_empty() {
            let name = wide("Selected types")?;
            let patterns = crate::filters::windows_spec(&config.extensions);
            let filter = COMDLG_FILTERSPEC {
                pszName: name.as_ptr(),
                pszSpec: patterns.as_ptr(),
            };
            succeeded("SetFileTypes", dlg.SetFileTypes(1, &filter))?;
            if save {
                succeeded(
                    "SetDefaultExtension",
                    dlg.SetDefaultExtension(wide(&config.extensions[0])?.as_ptr()),
                )?;
            }
        }
        let timer = OwnerTimer::start(&dialog, parent, guard)?;
        guard.require_current()?;
        let hwnd = parent.require_on_owner_thread()?;
        let confirmed = show_outcome(dlg.Show(hwnd));
        drop(timer);
        guard.require_current()?;
        parent.require_on_owner_thread()?;
        if !confirmed? {
            return Ok(Vec::new());
        }
        if multiple {
            let open = &*dialog.as_ptr().cast::<IFileOpenDialog>();
            let mut items = null_mut();
            succeeded("GetResults", open.GetResults(&mut items))?;
            let items = Com::from_out(items)?;
            let mut count = 0;
            succeeded("GetCount", (*items.as_ptr()).GetCount(&mut count))?;
            if count == 0 {
                return Err(ParentError::Native(
                    "Empty successful Windows picker selection".into(),
                ));
            }
            (0..count)
                .map(|index| {
                    let mut item = null_mut();
                    succeeded("GetItemAt", (*items.as_ptr()).GetItemAt(index, &mut item))?;
                    item_path(Com::from_out(item)?)
                })
                .collect()
        } else {
            let mut item = null_mut();
            succeeded("GetResult", dlg.GetResult(&mut item))?;
            Ok(vec![item_path(Com::from_out(item)?)?])
        }
    }
}

unsafe fn item_path(item: Com<IShellItem>) -> Result<PathBuf, ParentError> {
    let mut path = null_mut();
    succeeded(
        "GetDisplayName",
        (*item.as_ptr()).GetDisplayName(SIGDN_FILESYSPATH, &mut path),
    )?;
    if path.is_null() {
        return Err(ParentError::Native(
            "Windows picker returned no filesystem path".into(),
        ));
    }
    let len = (0..).find(|&count| *path.add(count) == 0).unwrap();
    let value = OsString::from_wide(std::slice::from_raw_parts(path, len));
    CoTaskMemFree(path.cast());
    Ok(PathBuf::from(value))
}

#[cfg(test)]
mod tests {
    use super::*;
    use winapi::shared::winerror::{ERROR_CANCELLED, E_FAIL, HRESULT_FROM_WIN32, S_OK};

    #[test]
    fn com_filter_spec_keeps_utf16_storage_alive_through_the_call() {
        let name = wide("Selected types").unwrap();
        let extensions = ["webp", "avif", "heic", "heif", "svg", "nckcustom"].map(str::to_owned);
        let patterns = crate::filters::windows_spec(&extensions);
        let spec = COMDLG_FILTERSPEC {
            pszName: name.as_ptr(),
            pszSpec: patterns.as_ptr(),
        };
        let actual = unsafe { std::slice::from_raw_parts(spec.pszSpec, patterns.len()) };
        assert_eq!(actual.last(), Some(&0));
        assert_eq!(
            String::from_utf16(&actual[..actual.len() - 1]).unwrap(),
            "*.webp;*.avif;*.heic;*.heif;*.svg;*.nckcustom"
        );
    }

    #[test]
    fn validates_hwnd_affinity_before_using_the_handle() {
        let mut dummy = Parent {
            hwnd: 0,
            thread: unsafe { GetCurrentThreadId() }.wrapping_add(1),
            property: vec![0],
        };
        assert!(matches!(
            dummy.require_on_owner_thread(),
            Err(ParentError::Unsupported(_))
        ));
        dummy.thread = unsafe { GetCurrentThreadId() };
        assert!(matches!(
            dummy.require_on_owner_thread(),
            Err(ParentError::Stale)
        ));
    }

    #[test]
    fn accepts_the_original_hwnd_and_rejects_it_after_destruction() {
        let class = wide("STATIC").unwrap();
        let title = wide("Nativra HWND lease test").unwrap();
        let hwnd = unsafe {
            CreateWindowExW(
                0,
                class.as_ptr(),
                title.as_ptr(),
                WS_POPUP | WS_VISIBLE,
                0,
                0,
                1,
                1,
                null_mut(),
                null_mut(),
                null_mut(),
                null_mut(),
            )
        };
        assert!(!hwnd.is_null());
        let parent = Parent {
            hwnd: hwnd as usize,
            thread: unsafe { GetCurrentThreadId() },
            property: wide("io.github.nativra.picker.hwnd-test").unwrap(),
        };
        let registered = unsafe { SetPropW(hwnd, parent.property.as_ptr(), PRESENT as _) };
        let report = parent.require_on_owner_thread();
        unsafe {
            RemovePropW(hwnd, parent.property.as_ptr());
        }
        let retired = parent.require_on_owner_thread();
        let destroyed = unsafe { DestroyWindow(hwnd) };
        assert_ne!(registered, 0);
        assert_eq!(report.unwrap(), hwnd);
        assert!(matches!(retired, Err(ParentError::Stale)));
        assert_ne!(destroyed, 0);
        assert!(matches!(
            parent.require_on_owner_thread(),
            Err(ParentError::Stale)
        ));
    }

    #[test]
    fn windows_hresult_classifies_cancellation_without_hiding_other_failures() {
        assert_eq!(CANCELLED, HRESULT_FROM_WIN32(ERROR_CANCELLED));
        assert!(show_outcome(S_OK).unwrap());
        assert!(!show_outcome(CANCELLED).unwrap());
        assert!(matches!(show_outcome(E_FAIL), Err(ParentError::Native(_))));
    }
}
