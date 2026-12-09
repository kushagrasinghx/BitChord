//! Desktop integration that has no web equivalent: windows, the tray, the
//! Windows taskbar buttons and memory release while hidden.

pub mod memory;
pub mod signin;
pub mod thumbar;
pub mod tray;
pub mod windows;

/// The platform name Electron's `process.platform` reported, which the
/// frontend, the addon service and the addons' own logs expect — not Rust's
/// `std::env::consts::OS` ("windows"/"macos"/"linux").
pub fn process_platform() -> &'static str {
    if cfg!(target_os = "windows") {
        "win32"
    } else if cfg!(target_os = "macos") {
        "darwin"
    } else {
        "linux"
    }
}
