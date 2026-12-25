//! The JAWT ABI is documented in the JDK's jawt.h and platform jawt_md.h.
use super::ParentError;
use jni::objects::{JObject, JString, JValue};
use jni::sys::{jboolean, jint, jobject, JNIEnv as RawEnv};
use jni::JNIEnv;
use libloading::Library;
use std::ffi::c_void;
use std::path::Path;
use std::sync::OnceLock;

type GetAwt = unsafe extern "system" fn(*mut RawEnv, *mut Awt) -> jboolean;

struct LoadedJawt {
    _lib: Library,
    get_awt: GetAwt,
}

// Keep libjawt.so / jawt.dll loaded for the JVM lifetime instead of repeatedly dlopen/dlclosing
// a core JDK native runtime library on every parented dialog invocation.
static JAWT_LIBRARY: OnceLock<Result<LoadedJawt, ()>> = OnceLock::new();

fn load_get_awt(path: &Path) -> Option<GetAwt> {
    JAWT_LIBRARY
        .get_or_init(|| {
            // SAFETY: Resolved exclusively from the owning JDK's java.home.
            let lib = unsafe { Library::new(path) }.map_err(|_| ())?;
            let get_awt = *unsafe { lib.get::<GetAwt>(b"JAWT_GetAWT\0") }.map_err(|_| ())?;
            Ok(LoadedJawt { _lib: lib, get_awt })
        })
        .as_ref()
        .ok()
        .map(|loaded| loaded.get_awt)
}

#[repr(C)]
struct Awt {
    version: jint,
    get_surface: Option<unsafe extern "system" fn(*mut RawEnv, jobject) -> *mut Surface>,
    free_surface: Option<unsafe extern "system" fn(*mut Surface)>,
    // Slots introduced in JAWT 1.4 and 9, which this adapter does not call.
    unused: [*mut c_void; 6],
}

#[repr(C)]
struct Surface {
    env: *mut RawEnv,
    target: jobject,
    lock: unsafe extern "system" fn(*mut Surface) -> jint,
    info: unsafe extern "system" fn(*mut Surface) -> *mut SurfaceInfo,
    free_info: unsafe extern "system" fn(*mut SurfaceInfo),
    unlock: unsafe extern "system" fn(*mut Surface),
}

#[repr(C)]
struct SurfaceInfo {
    platform_info: *const c_void,
}

struct BorrowedSurface {
    surface: *mut Surface,
    free: unsafe extern "system" fn(*mut Surface),
    locked: bool,
    info: *mut SurfaceInfo,
}

impl Drop for BorrowedSurface {
    fn drop(&mut self) {
        // JAWT requires each nested resource to be disposed in reverse order on this thread.
        unsafe {
            if !self.info.is_null() {
                ((*self.surface).free_info)(self.info);
            }
            if self.locked {
                ((*self.surface).unlock)(self.surface);
            }
            (self.free)(self.surface);
        }
    }
}

/// The callback runs inside the live JAWT borrow. It must finish without dispatching or
/// blocking on a toolkit/UI thread and must not retain platform-info pointers.
pub(super) fn with_platform_info<T>(
    env: &mut JNIEnv,
    owner: &JObject,
    use_info: impl FnOnce(*const c_void) -> Result<T, ParentError>,
) -> Result<T, ParentError> {
    let key = env.new_string("java.home")?;
    let java_home = JString::from(
        env.call_static_method(
            "java/lang/System",
            "getProperty",
            "(Ljava/lang/String;)Ljava/lang/String;",
            &[JValue::Object(&key)],
        )?
        .l()?,
    );
    let java_home: String = env.get_string(&java_home)?.into();
    #[cfg(target_os = "linux")]
    let path = Path::new(&java_home).join("lib/libjawt.so");
    #[cfg(target_os = "windows")]
    let path = Path::new(&java_home).join("bin/jawt.dll");
    let unsupported =
        || ParentError::Unsupported("The current AWT runtime has no compatible JAWT bridge");
    // Resolve from the JDK that owns this peer, not from the user's native search path.
    let get_awt = load_get_awt(&path).ok_or_else(unsupported)?;
    let mut awt = Awt {
        version: 0x0001_0004,
        get_surface: None,
        free_surface: None,
        unused: [std::ptr::null_mut(); 6],
    };
    let raw = env.get_raw();
    if unsafe { get_awt(raw, &mut awt) } == 0 {
        return Err(unsupported());
    }
    let free = awt.free_surface.ok_or_else(unsupported)?;
    let surface = unsafe { awt.get_surface.ok_or_else(unsupported)?(raw, owner.as_raw()) };
    if surface.is_null() {
        return Err(ParentError::Stale);
    }
    let mut borrowed = BorrowedSurface {
        surface,
        free,
        locked: false,
        info: std::ptr::null_mut(),
    };
    if unsafe { ((*surface).lock)(surface) } & 1 != 0 {
        return Err(ParentError::Stale);
    }
    borrowed.locked = true;
    borrowed.info = unsafe { ((*surface).info)(surface) };
    let platform_info = unsafe { borrowed.info.as_ref() }
        .map(|info| info.platform_info)
        .filter(|info| !info.is_null())
        .ok_or(ParentError::Stale)?;
    use_info(platform_info)
}
