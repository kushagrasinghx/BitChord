//! `Music/BitChord/config/playback.json`: the last played song and its position,
//! so the player can resume where it left off. The same shape and file the
//! Electron app used.

use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::paths::{app_root, write_atomic};
use crate::storage::read_json;

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SavedArtist {
    pub name: String,
    #[serde(default)]
    pub id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SavedAlbum {
    pub name: String,
    #[serde(default)]
    pub id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SavedTrack {
    pub video_id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artists: Vec<SavedArtist>,
    #[serde(default)]
    pub album: Option<SavedAlbum>,
    #[serde(default)]
    pub duration_sec: Option<f64>,
    #[serde(default)]
    pub explicit: bool,
    #[serde(default)]
    pub thumbnail: Option<String>,
    #[serde(default)]
    pub index: Option<f64>,
    #[serde(default)]
    pub plays: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SavedSource {
    pub title: String,
    #[serde(rename = "type")]
    pub kind: String,
    #[serde(default)]
    pub id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedPlayback {
    /// Signed-in channel id (e.g. "0:own"), 'anonymous', or null.
    #[serde(default)]
    pub account_id: Option<String>,
    pub track: SavedTrack,
    /// Playback position in seconds before close.
    pub position_sec: f64,
    /// Track duration in seconds, if known.
    pub duration_sec: f64,
    #[serde(default)]
    pub source: Option<SavedSource>,
    pub saved_at: f64,
}

fn string(value: &Value) -> Option<String> {
    value.as_str().map(str::to_string)
}

fn number(value: &Value) -> Option<f64> {
    value.as_f64().filter(|n| n.is_finite())
}

fn object(value: &Value) -> Option<&serde_json::Map<String, Value>> {
    value.as_object()
}

fn array(value: &Value) -> Option<&Vec<Value>> {
    value.as_array()
}

/// Checks and cleans a value sent by the page, returning `None` when it cannot
/// be a saved playback state (the track is what matters).
pub fn normalize(raw: &Value) -> Option<SavedPlayback> {
    let root = object(raw)?;
    let track = root.get("track").and_then(object)?;
    let video_id = string(track.get("videoId")?).filter(|id| !id.is_empty())?;

    let mut artists = Vec::new();
    if let Some(list) = track.get("artists").and_then(array) {
        for entry in list {
            let Some(entry) = entry.as_object() else { continue };
            let Some(name) = string(entry.get("name")?) else {
                continue;
            };
            artists.push(SavedArtist {
                name,
                id: entry.get("id").and_then(string),
            });
        }
    }

    let album = track
        .get("album")
        .and_then(object)
        .and_then(|album| string(album.get("name")?))
        .map(|name| SavedAlbum {
            name,
            id: track
                .get("album")
                .and_then(object)
                .and_then(|album| album.get("id"))
                .and_then(string),
        });

    let position = root
        .get("positionSec")
        .and_then(number)
        .filter(|n| *n >= 0.0)
        .unwrap_or(0.0);
    let duration = root
        .get("durationSec")
        .and_then(number)
        .filter(|n| *n >= 0.0)
        .unwrap_or(0.0);

    let source = root
        .get("source")
        .and_then(object)
        .and_then(|source| {
            let title = string(source.get("title")?)?;
            let kind = string(source.get("type")?)?;
            Some(SavedSource {
                title,
                kind,
                id: source.get("id").and_then(string),
            })
        });

    Some(SavedPlayback {
        account_id: root.get("accountId").and_then(string),
        track: SavedTrack {
            video_id,
            title: track.get("title").and_then(string).unwrap_or_default(),
            artists,
            album,
            duration_sec: track
                .get("durationSec")
                .and_then(number)
                .filter(|n| *n > 0.0),
            explicit: track
                .get("explicit")
                .and_then(Value::as_bool)
                .unwrap_or(false),
            thumbnail: track.get("thumbnail").and_then(string),
            index: track.get("index").and_then(number),
            plays: track.get("plays").and_then(string),
        },
        position_sec: position,
        duration_sec: duration,
        source,
        saved_at: {
            // Electron's `Number(obj.savedAt) || Date.now()`: a missing or zero
            // timestamp is replaced, so the resume hint ages honestly.
            let saved = root.get("savedAt").and_then(number).unwrap_or(0.0);
            if saved > 0.0 {
                saved
            } else {
                now_seconds()
            }
        },
    })
}

fn now_seconds() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64() * 1000.0)
        .unwrap_or(0.0)
}

pub struct PlaybackStore {
    file: PathBuf,
    inner: Mutex<Option<SavedPlayback>>,
}

impl PlaybackStore {
    pub fn new() -> Self {
        let file = app_root().join("config").join("playback.json");
        let saved = read_json(&file).and_then(|value| normalize(&value));
        Self {
            file,
            inner: Mutex::new(saved),
        }
    }

    /// The last saved playback state, or `None` when there is none.
    pub fn get(&self) -> Option<SavedPlayback> {
        self.inner.lock().expect("playback lock").clone()
    }

    /// Updates the saved state. An invalid value leaves the old one in place.
    pub fn set(&self, raw: &Value) -> Option<SavedPlayback> {
        let next = normalize(raw);
        if next.is_some() {
            *self.inner.lock().expect("playback lock") = next.clone();
            self.flush();
        }
        self.get()
    }

    pub fn flush(&self) {
        let value = self.inner.lock().expect("playback lock").clone();
        if let Some(value) = value {
            let text = serde_json::to_string_pretty(&value).unwrap_or_else(|_| "{}".into());
            let _ = write_atomic(&self.file, text.as_bytes());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn normalizes_a_saved_track() {
        let value = json!({
            "accountId": "0:own",
            "track": {
                "videoId": "dQw4w9WgXcQ",
                "title": "Never Gonna Give You Up",
                "artists": [{ "name": "Rick Astley", "id": "LCng" }],
                "album": { "name": "Whenever You Need Somebody", "id": null },
                "durationSec": 213,
                "explicit": false,
                "thumbnail": "https://example.test/a.jpg",
                "index": 3,
                "plays": "1"
            },
            "positionSec": 42,
            "durationSec": 213,
            "source": { "title": "Mix", "type": "playlist", "id": "abc" },
            "savedAt": 1700000000000u64
        });
        let saved = normalize(&value).expect("a valid state");
        assert_eq!(saved.track.video_id, "dQw4w9WgXcQ");
        assert_eq!(saved.position_sec, 42.0);
        assert_eq!(saved.source.map(|s| s.kind), Some("playlist".into()));
    }

    #[test]
    fn rejects_a_state_without_a_track() {
        assert!(normalize(&json!({ "positionSec": 1 })).is_none());
        assert!(normalize(&json!({ "track": { "videoId": "" } })).is_none());
    }
}
