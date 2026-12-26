// j3: the launcher as a library that Chromium's own `bootstrap.exe` starts on Windows.
//
// Since version 138 Chromium's sandbox works only when the program itself is that executable: it holds the sandbox,
// loads the library of its own name beside it (`j364.exe` loads `j364.dll`) and hands the sandbox over. The processes of
// pages are the same executable, started with `--type=`. `bootstrapc.exe` is the same for a console.

use std::env;
use std::ffi::{c_int, c_void};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicPtr, Ordering};

use anyhow::{Context, Result};
use windows::Win32::System::LibraryLoader;
use windows::core::{HSTRING, PCWSTR};

/// The Chromium that the bootstrap and the bundled browser are of. The platform compares it with the browser's own.
pub const CEF_VERSION: &str = "150.0.14+g7c1aa68+chromium-150.0.7871.129";
const CEF_NUMBERS: [c_int; 3] = [150, 0, 14];
const CHROME_NUMBERS: [c_int; 4] = [150, 0, 7871, 129];

/// Where the browser lies, from the folder of the app.
const BROWSER_FOLDER: &str = "plugins\\jcef-plugin\\jcef";

static SANDBOX: AtomicPtr<c_void> = AtomicPtr::new(std::ptr::null_mut());

/// The start of `cef_version_info_t`; later versions add fields after these.
#[repr(C)]
#[allow(missing_copy_implementations, missing_debug_implementations)]
pub struct CefVersionInfo {
    size: usize,
    cef: [c_int; 3],
    commit_number: c_int,
    chrome: [c_int; 4],
}

/// The sandbox of the bootstrap; null when it is of another Chromium: the browser stays closed then.
pub fn sandbox() -> *mut c_void {
    SANDBOX.load(Ordering::Acquire)
}

#[allow(non_snake_case)]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn RunWinMain(
    _instance: *mut c_void, _command_line: *mut u16, _show: c_int, sandbox: *mut c_void, version: *const CefVersionInfo,
) -> c_int {
    run(sandbox, version)
}

#[allow(non_snake_case)]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn RunConsoleMain(
    _count: c_int, _arguments: *mut *mut i8, sandbox: *mut c_void, version: *const CefVersionInfo,
) -> c_int {
    run(sandbox, version)
}

fn run(sandbox: *mut c_void, version: *const CefVersionInfo) -> c_int {
    let same = !version.is_null() && {
        let version = unsafe { &*version };
        version.size >= size_of::<CefVersionInfo>() && version.cef == CEF_NUMBERS && version.chrome == CHROME_NUMBERS
    };
    if env::args().any(|arg| arg.starts_with("--type=")) {
        // A process of a page: nothing of the app is read. It never runs without the sandbox.
        return if same && !sandbox.is_null() { run_page_process(sandbox).unwrap_or(1) } else { 1 };
    }
    if same { SANDBOX.store(sandbox, Ordering::Release) }
    crate::main_lib();
    0
}

fn run_page_process(sandbox: *mut c_void) -> Result<c_int> {
    let exe = env::current_exe()?;
    let home = exe.parent().and_then(Path::parent).context("No folder of the app")?;
    let browser: PathBuf = home.join(BROWSER_FOLDER);
    unsafe {
        LibraryLoader::SetDefaultDllDirectories(LibraryLoader::LOAD_LIBRARY_SEARCH_DEFAULT_DIRS | LibraryLoader::LOAD_LIBRARY_SEARCH_USER_DIRS)?;
        if LibraryLoader::AddDllDirectory(&HSTRING::from(browser.as_path())).is_null() {
            return Err(std::io::Error::last_os_error().into());
        }
        let helper = libloading::Library::new(browser.join("jcef_helper.dll"))?;
        let run: libloading::Symbol<'_, unsafe extern "system" fn(*mut c_void, *mut c_void) -> i32> = helper.get(b"execute_subprocess\0")?;
        let mut instance = LibraryLoader::GetModuleHandleW(PCWSTR::null())?;
        Ok(run(&mut instance as *mut _ as *mut c_void, sandbox))
    }
}
