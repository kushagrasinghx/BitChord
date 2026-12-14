//! The extension's `browser.storage.local`, kept in one JSON file under the
//! app's user data folder.
//!
//! What is stored here is small: bridge preferences, the Spotify device id and
//! the Discord account. Writes are atomic, so a crash cannot lose the file.

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use serde_json::Value;

use crate::paths::write_atomic;

#[derive(Default)]
struct Data {
    values: HashMap<String, Value>,
}

pub struct FileStorage {
    file: PathBuf,
    data: Mutex<Data>,
}

impl FileStorage {
    pub fn open(file: PathBuf) -> Self {
        let values = fs::read_to_string(&file)
            .ok()
            .and_then(|text| serde_json::from_str::<HashMap<String, Value>>(&text).ok())
            .unwrap_or_default();
        Self {
            file,
            data: Mutex::new(Data { values }),
        }
    }

    pub fn open_user_data(name: &str) -> Self {
        Self::open(crate::paths::user_data_file(name))
    }

    /// The whole store, as `browser.storage.local.get()` with no keys returns it.
    pub fn all(&self) -> HashMap<String, Value> {
        self.data.lock().expect("storage lock").values.clone()
    }

    /// The keys asked for; a missing key is simply absent, as in the extension.
    pub fn get(&self, keys: Option<&[String]>) -> HashMap<String, Value> {
        let data = self.data.lock().expect("storage lock");
        match keys {
            None => data.values.clone(),
            Some(keys) => keys
                .iter()
                .filter_map(|key| data.values.get(key).map(|value| (key.clone(), value.clone())))
                .collect(),
        }
    }

    pub fn get_one(&self, key: &str) -> Option<Value> {
        self.data.lock().expect("storage lock").values.get(key).cloned()
    }

    pub fn set(&self, items: &HashMap<String, Value>) {
        let mut data = self.data.lock().expect("storage lock");
        for (key, value) in items {
            data.values.insert(key.clone(), value.clone());
        }
        drop(data);
        self.flush();
    }

    pub fn set_one(&self, key: &str, value: Value) {
        let mut data = self.data.lock().expect("storage lock");
        data.values.insert(key.to_string(), value);
        drop(data);
        self.flush();
    }

    pub fn remove(&self, keys: &[&str]) {
        let mut data = self.data.lock().expect("storage lock");
        for key in keys {
            data.values.remove(*key);
        }
        drop(data);
        self.flush();
    }

    pub fn clear(&self) {
        self.data.lock().expect("storage lock").values.clear();
        self.flush();
    }

    pub fn flush(&self) {
        let data = self.data.lock().expect("storage lock");
        let json = serde_json::to_string(&data.values).unwrap_or_else(|_| "{}".into());
        drop(data);
        if let Some(parent) = self.file.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let _ = write_atomic(&self.file, json.as_bytes());
    }
}

/// Reads a JSON file, returning `None` when it is missing or unreadable.
pub fn read_json(path: &Path) -> Option<Value> {
    let text = fs::read_to_string(path).ok()?;
    serde_json::from_str(&text).ok()
}

/// Writes a JSON file atomically.
pub fn write_json(path: &Path, value: &Value) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(text) = serde_json::to_string_pretty(value) {
        let _ = write_atomic(path, text.as_bytes());
    }
}
