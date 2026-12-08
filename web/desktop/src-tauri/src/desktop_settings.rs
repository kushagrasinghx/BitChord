//! The app's own settings (`closeToTray`) and the one-time tray hint, kept in
//! Electron's `userData/bitchord-desktop.json` under the same keys.

use std::sync::Mutex;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::storage::FileStorage;

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DesktopSettings {
    /// Closing the window keeps BitChord running in the system tray.
    pub close_to_tray: bool,
}

impl Default for DesktopSettings {
    fn default() -> Self {
        Self { close_to_tray: true }
    }
}

pub struct DesktopSettingsStore {
    storage: FileStorage,
    current: Mutex<DesktopSettings>,
}

impl DesktopSettingsStore {
    pub fn open() -> Self {
        let storage = FileStorage::open_user_data("bitchord-desktop.json");
        let current = storage
            .get_one("settings")
            .and_then(|value| serde_json::from_value::<DesktopSettings>(value).ok())
            .unwrap_or_default();
        Self {
            storage,
            current: Mutex::new(current),
        }
    }

    /// The settings as last read, for the window's close handler (which can't wait).
    pub fn now(&self) -> DesktopSettings {
        *self.current.lock().expect("desktop settings lock")
    }

    /// Applies a change from the page's Settings section, writes it, and returns
    /// the merged settings.
    pub fn set(&self, change: &Value) -> DesktopSettings {
        let mut next = self.now();
        if let Some(close_to_tray) = change.get("closeToTray").and_then(|value| value.as_bool()) {
            next.close_to_tray = close_to_tray;
        }
        *self.current.lock().expect("desktop settings lock") = next;
        self.storage
            .set_one("settings", serde_json::to_value(next).unwrap_or(Value::Null));
        next
    }

    pub fn tray_hint_shown(&self) -> bool {
        self.storage
            .get_one("trayHintShown")
            .and_then(|value| value.as_bool())
            .unwrap_or(false)
    }

    pub fn mark_tray_hint_shown(&self) {
        self.storage.set_one("trayHintShown", json!(true));
    }
}
