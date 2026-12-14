//! The desktop app's JSON config in the user's Music folder
//! (`Music/BitChord/config/settings.json`), the same file the Electron app
//! wrote. The page mirrors its settings into it through `desktop.config`.

use std::path::PathBuf;
use std::sync::Mutex;

use serde_json::{Map, Value};

use crate::paths::{app_root, write_atomic};
use crate::storage::read_json;

#[derive(Default)]
struct Inner {
    values: Map<String, Value>,
}

pub struct ConfigStore {
    file: PathBuf,
    inner: Mutex<Inner>,
}

impl ConfigStore {
    pub fn new() -> Self {
        let file = app_root().join("config").join("settings.json");
        let values = read_json(&file)
            .and_then(|value| value.as_object().cloned())
            .unwrap_or_default();
        Self {
            file,
            inner: Mutex::new(Inner { values }),
        }
    }

    /// A snapshot of everything saved so far.
    pub fn get(&self) -> Map<String, Value> {
        self.inner.lock().expect("config lock").values.clone()
    }

    /// Merges a patch into the saved config and writes it.
    pub fn set(&self, patch: Map<String, Value>) -> Map<String, Value> {
        {
            let mut inner = self.inner.lock().expect("config lock");
            for (key, value) in patch {
                inner.values.insert(key, value);
            }
        }
        self.flush();
        self.get()
    }

    pub fn flush(&self) {
        let text = {
            let inner = self.inner.lock().expect("config lock");
            serde_json::to_string_pretty(&inner.values).unwrap_or_else(|_| "{}".into())
        };
        let _ = write_atomic(&self.file, text.as_bytes());
    }
}
