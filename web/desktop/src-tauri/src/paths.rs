//! Where BitChord keeps its files.
//!
//! The Electron app used `app.getPath('music')` and `app.getPath('userData')`.
//! The paths here are deliberately the same, so an existing install's config,
//! downloads, addon list and playback state carry over.

use std::fs;
use std::path::{Path, PathBuf};

/// Development builds get their own folder under Music, so they never clobber a
/// release install's downloads or config. `tauri dev` is a debug build; setting
/// `BITCHORD_DEV=1` forces it for any build.
pub fn is_dev() -> bool {
    std::env::var_os("BITCHORD_DEV").is_some() || cfg!(debug_assertions)
}

/// The user's Music directory (the same folder Electron resolved).
pub fn music_dir() -> PathBuf {
    dirs::audio_dir()
        .or_else(|| dirs::home_dir().map(|home| home.join("Music")))
        .unwrap_or_else(|| PathBuf::from("."))
}

/// `Music/BitChord` (or `Music/BitChord-Dev` for a development build).
pub fn app_root() -> PathBuf {
    music_dir().join(if is_dev() { "BitChord-Dev" } else { "BitChord" })
}

/// The subfolders created inside the app root on first run.
pub const APP_SUBFOLDERS: [&str; 5] = ["cache", "config", "thumbnails", "downloads", "lyrics"];

/// Creates the app folder and its subfolders. Returns the root path.
pub fn ensure_app_folders() -> std::io::Result<PathBuf> {
    let root = app_root();
    fs::create_dir_all(&root)?;
    for name in APP_SUBFOLDERS {
        fs::create_dir_all(root.join(name))?;
    }
    Ok(root)
}

/// The folder Electron called `userData`.
///
/// Electron uses `%APPDATA%/BitChord` on Windows,
/// `~/Library/Application Support/BitChord` on macOS and `~/.config/BitChord`
/// on Linux. Tauri's own app-data directory differs on Linux (`~/.local/share`),
/// so the Electron location is rebuilt here to keep existing data.
pub fn user_data_dir() -> PathBuf {
    let base = if cfg!(target_os = "linux") {
        dirs::config_dir()
    } else {
        dirs::data_dir()
    };
    base.unwrap_or_else(|| std::env::temp_dir()).join("BitChord")
}

/// A file inside `userData`.
pub fn user_data_file(name: &str) -> PathBuf {
    let dir = user_data_dir();
    let _ = fs::create_dir_all(&dir);
    dir.join(name)
}

/// The directory holding the built web player (`web/app/dist`), either from the
/// bundle's resources or next to the source tree in development.
pub fn web_dist_dir(resource_dir: Option<&Path>) -> Option<PathBuf> {
    if let Some(dir) = resource_dir {
        let bundled = dir.join("web");
        if bundled.join("index.html").is_file() {
            return Some(bundled);
        }
    }
    // `cargo run` / `tauri dev` without a bundle: the built site sits in the
    // workspace. This path is relative to src-tauri.
    let dev = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join("..")
        .join("app")
        .join("dist");
    if dev.join("index.html").is_file() {
        return Some(dev);
    }
    None
}

/// Writes `bytes` to `path` through a temporary file and an atomic rename, so a
/// crash can never leave a half-written JSON file behind.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let temp = path.with_extension("tmp");
    fs::write(&temp, bytes)?;
    fs::rename(&temp, path)
}
