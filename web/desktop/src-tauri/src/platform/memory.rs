//! While the window is minimised or in the tray, nobody sees the page, so it
//! releases what it can and the music plays on. On Windows the memory the app
//! then isn't using goes back to the system.

use tauri::{AppHandle, Manager};

/// The page's `gc()` (web/app/src/lib/gc.ts), when the webview exposes it.
pub fn release_page_memory(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.eval("try { window.gc && window.gc(); } catch (e) {}");
    }
    trim_working_sets();
}

/// Asks Windows to trim the app's processes' working sets. Setting a process's
/// maximum working set (to the soft default it already has) makes Windows page
/// out what's over it; the process takes back what it touches again, so
/// playback keeps what it needs.
#[cfg(target_os = "windows")]
fn trim_working_sets() {
    use windows::Win32::Foundation::{CloseHandle, HANDLE};
    use windows::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W,
        TH32CS_SNAPPROCESS,
    };
    use windows::Win32::System::Threading::{
        GetCurrentProcess, GetCurrentProcessId, OpenProcess, SetProcessWorkingSetSize,
        PROCESS_QUERY_INFORMATION, PROCESS_SET_QUOTA,
    };

    unsafe {
        let snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0).unwrap_or_default();
        if snapshot.is_invalid() {
            return;
        }
        let me = GetCurrentProcessId();
        let mut entry = PROCESSENTRY32W {
            dwSize: std::mem::size_of::<PROCESSENTRY32W>() as u32,
            ..Default::default()
        };
        let mut more = Process32FirstW(snapshot, &mut entry).is_ok();
        while more {
            if entry.th32ProcessID == me || entry.th32ParentProcessID == me {
                if let Ok(process) = OpenProcess(
                    PROCESS_QUERY_INFORMATION | PROCESS_SET_QUOTA,
                    false,
                    entry.th32ProcessID,
                ) {
                    let _ = SetProcessWorkingSetSize(process, usize::MAX, usize::MAX);
                    let _ = CloseHandle(process);
                }
            }
            more = Process32NextW(snapshot, &mut entry).is_ok();
        }
        let _ = SetProcessWorkingSetSize(GetCurrentProcess(), usize::MAX, usize::MAX);
        let _ = CloseHandle(snapshot);
    }
}

#[cfg(not(target_os = "windows"))]
fn trim_working_sets() {}
