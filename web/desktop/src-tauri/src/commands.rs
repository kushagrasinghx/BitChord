//! The commands the page's compatibility layer calls: the bridge, the app's
//! settings, downloads, config, playback state and the window.

use std::path::{Path, PathBuf};

use serde_json::Value;
use tauri::{AppHandle, Manager};
use tauri_plugin_opener::OpenerExt;

use crate::bridge;
use crate::platform::thumbar::{self, ThumbarState};
use crate::platform::{tray, windows};
use crate::state::AppState;

#[tauri::command]
pub async fn bridge_call(app: AppHandle, request: Value) -> Value {
    bridge::dispatch(&app, request).await
}

#[tauri::command]
pub fn desktop_settings_get(app: AppHandle) -> Value {
    serde_json::to_value(app.state::<AppState>().desktop.now()).unwrap_or(Value::Null)
}

#[tauri::command]
pub fn desktop_settings_set(app: AppHandle, change: Value) -> Value {
    let settings = app.state::<AppState>().desktop.set(&change);
    tray::sync_tray(&app);
    // The desktop section of the site's config mirror.
    app.state::<AppState>().config.set(
        serde_json::Map::from_iter([(
            "desktop".to_string(),
            serde_json::to_value(settings).unwrap_or(Value::Null),
        )]),
    );
    serde_json::to_value(settings).unwrap_or(Value::Null)
}

#[tauri::command]
pub fn app_root() -> Result<String, String> {
    crate::paths::ensure_app_folders()
        .map(|path| path.to_string_lossy().into_owned())
        .map_err(|error| error.to_string())
}

#[tauri::command]
pub fn downloads_save(request: tauri::ipc::Request<'_>) -> Option<String> {
    let headers = request.headers();
    let name = headers
        .get("x-bc-name")
        .and_then(|value| value.to_str().ok())
        .map(str::to_string)?;
    let extension = headers
        .get("x-bc-ext")
        .and_then(|value| value.to_str().ok())
        .map(str::to_string)?;
    let bytes: Vec<u8> = match request.body() {
        tauri::ipc::InvokeBody::Raw(bytes) => bytes.clone(),
        tauri::ipc::InvokeBody::Json(value) => match value {
            Value::Array(numbers) => numbers
                .iter()
                .filter_map(|number| number.as_u64())
                .map(|number| number as u8)
                .collect(),
            Value::String(text) => {
                use base64::Engine;
                base64::engine::general_purpose::STANDARD.decode(text).ok()?
            }
            _ => return None,
        },
    };
    downloads::save(&name, &extension, &bytes)
}

#[tauri::command]
pub fn downloads_reveal(app: AppHandle, path: Option<String>) -> bool {
    downloads::reveal(&app, path.as_deref())
}

#[tauri::command]
pub fn config_get(app: AppHandle) -> Value {
    serde_json::to_value(app.state::<AppState>().config.get()).unwrap_or(Value::Null)
}

#[tauri::command]
pub fn config_set(app: AppHandle, patch: Value) -> Value {
    let Some(patch) = patch.as_object().cloned() else {
        return config_get(app);
    };
    serde_json::to_value(app.state::<AppState>().config.set(patch)).unwrap_or(Value::Null)
}

#[tauri::command]
pub fn playback_get(app: AppHandle) -> Value {
    match app.state::<AppState>().playback.get() {
        Some(state) => serde_json::to_value(state).unwrap_or(Value::Null),
        None => Value::Null,
    }
}

#[tauri::command]
pub fn playback_set(app: AppHandle, state: Value) -> Value {
    match app.state::<AppState>().playback.set(&state) {
        Some(state) => serde_json::to_value(state).unwrap_or(Value::Null),
        None => Value::Null,
    }
}

#[tauri::command]
pub fn playback_save_now(app: AppHandle, state: Value) {
    app.state::<AppState>().playback.set(&state);
}

#[tauri::command]
pub fn thumbar_update(app: AppHandle, state: ThumbarState) {
    thumbar::update(&app, state);
}

#[tauri::command]
pub fn window_state(app: AppHandle) -> Value {
    windows::window_state(&app)
}

#[tauri::command]
pub fn window_set_fullscreen(app: AppHandle, on: bool) -> bool {
    windows::set_fullscreen(&app, on)
}

#[tauri::command]
pub fn window_minimize(app: AppHandle) {
    windows::minimize(&app);
}

#[tauri::command]
pub fn window_maximize(app: AppHandle) {
    windows::toggle_maximize(&app);
}

#[tauri::command]
pub fn window_close(app: AppHandle) {
    windows::close(&app);
}

/// Where a new window goes, as Electron's `setWindowOpenHandler` decided:
/// a sign-in host opens in the app's agent window, everything else in the
/// system browser. init.js calls this for window.open and target="_blank"
/// links; the webview's own new-window handler is the backstop.
///
/// Async on purpose: on Windows, creating a webview window from a
/// *synchronous* command deadlocks the WebView2 event loop — the window
/// opens white, the whole app freezes (Alt+F4 included) and only Task
/// Manager ends it (the `WebviewWindowBuilder` known issue the Tauri docs
/// warn about). Async commands run off the main thread, which is the
/// documented-safe pattern for `build()` — this sync command was exactly
/// what froze the app with Google's white sign-in box.
#[tauri::command]
pub async fn open_url(app: AppHandle, url: String) {
    match crate::platform::agent::kind_for_url(&url) {
        Some(kind) => crate::platform::agent::open_signin(&app, kind, Some(url)),
        None => crate::platform::agent::open_external(&app, &url),
    }
}

/// The agent window's session report: the shim injected into the sign-in
/// page sends the cookies it can see (or Discord's token) from the real
/// service origins, where the session lives. Async for the same reason as
/// open_url — a verified report closes a webview window.
#[tauri::command]
pub async fn agent_report(app: AppHandle, kind: String, payload: String) -> Result<(), String> {
    crate::platform::agent::handle_report(&app, &kind, &payload).await
}

/// Saves audio bytes into `Music/BitChord/downloads`, with the same name
/// cleaning and extension allowlist as the Electron build.
pub mod downloads {
    use super::*;
    use std::fs;
    use std::io::Write;

    const MAX_BYTES: usize = 1024 * 1024 * 1024;
    const AUDIO_EXTENSIONS: [&str; 10] = [
        ".flac", ".m4a", ".mp3", ".opus", ".ogg", ".webm", ".wav", ".aac", ".alac", ".mp4",
    ];

    fn downloads_dir() -> Option<PathBuf> {
        Some(crate::paths::ensure_app_folders().ok()?.join("downloads"))
    }

    /// "AC/DC: Back in Black?" → "AC-DC- Back in Black", trimmed of what
    /// Windows refuses.
    fn clean_name(name: &str) -> String {
        let cleaned: String = name
            .chars()
            .map(|ch| {
                if ('\u{0}'..='\u{1f}').contains(&ch) || "<>:\"/\\|?*".contains(ch) {
                    '-'
                } else {
                    ch
                }
            })
            .collect();
        let cleaned = cleaned.trim_end_matches(['.', ' ']).trim().to_string();
        let cleaned: String = cleaned.chars().take(150).collect();
        let reserved = cleaned.eq_ignore_ascii_case("con")
            || cleaned.eq_ignore_ascii_case("prn")
            || cleaned.eq_ignore_ascii_case("aux")
            || cleaned.eq_ignore_ascii_case("nul")
            || cleaned
                .to_ascii_lowercase()
                .strip_prefix("com")
                .map(|rest| rest.len() == 1 && rest.chars().all(|c| c.is_ascii_digit()))
                .unwrap_or(false)
            || cleaned
                .to_ascii_lowercase()
                .strip_prefix("lpt")
                .map(|rest| rest.len() == 1 && rest.chars().all(|c| c.is_ascii_digit()))
                .unwrap_or(false);
        if cleaned.is_empty() || reserved {
            "Track".to_string()
        } else {
            cleaned
        }
    }

    pub fn save(name: &str, extension: &str, bytes: &[u8]) -> Option<String> {
        let ext = format!(
            ".{}",
            extension.to_ascii_lowercase().replace(|c: char| !c.is_ascii_alphanumeric(), "")
        );
        if !AUDIO_EXTENSIONS.contains(&ext.as_str()) || bytes.is_empty() || bytes.len() > MAX_BYTES
        {
            return None;
        }
        let dir = downloads_dir()?;
        let base = clean_name(name);
        let mut path = dir.join(format!("{base}{ext}"));
        let mut number = 2;
        while path.exists() {
            path = dir.join(format!("{base} ({number}){ext}"));
            number += 1;
        }
        let mut file = fs::File::create(&path).ok()?;
        file.write_all(bytes).ok()?;
        Some(path.to_string_lossy().into_owned())
    }

    /// Shows `path` in the file manager, if it's a download; otherwise opens the
    /// downloads folder.
    pub fn reveal(app: &AppHandle, path: Option<&str>) -> bool {
        let Some(dir) = downloads_dir() else {
            return false;
        };
        if let Some(path) = path {
            let target = Path::new(path);
            if let Ok(relative) = target.strip_prefix(&dir) {
                // The same confinement Electron's relative() check enforced: a
                // path component may not climb out (`..`), but a file merely
                // named `Song..Title.mp3` is fine.
                let rel = relative.to_string_lossy();
                let confined = !rel.starts_with("..")
                    && !rel.contains("../")
                    && !rel.contains("..\\")
                    && !rel.contains('/');
                let extension_ok = AUDIO_EXTENSIONS.contains(
                    &target
                        .extension()
                        .map(|e| format!(".{}", e.to_string_lossy()))
                        .unwrap_or_default()
                        .as_str(),
                );
                if confined && extension_ok && target.exists() {
                    return app.opener().reveal_item_in_dir(target).is_ok();
                }
            }
        }
        let _ = app.opener().open_path(dir.to_string_lossy().into_owned(), None::<&str>);
        false
    }
}
