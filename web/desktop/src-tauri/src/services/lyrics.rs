//! Lyric providers the page can't reach itself: hosts that send no CORS headers
//! (KuGou, Genius, Apple's catalogue search) and a fallback for the ones that
//! only allow some origins.
//!
//! On the desktop app every host on this list is granted: there is no per-host
//! prompt to show.

use std::collections::HashMap;
use std::time::Duration;

use serde_json::{json, Value};

use tauri::{AppHandle, Manager};

use crate::error::{BridgeError, BridgeResult};
use crate::services::http::{decode_body, header_map, HttpResponse};
use crate::state::AppState;

/// Each host the page may ask for, as `web/extension/lib/lyricHosts.ts` lists them.
pub const LYRIC_ORIGINS: [&str; 16] = [
    "https://lrc.red",
    "https://lyrics-api.binimum.org",
    "https://lyrics-api.boidu.dev",
    "https://unison.boidu.dev",
    "https://lyricsplus.prjktla.my.id",
    "https://lyricsplus.atomix.one",
    "https://lyricsplus.binimum.org",
    "https://lyricsplus.prjktla.workers.dev",
    "https://lyricsplus-seven.vercel.app",
    "https://lyrics-plus-backend.vercel.app",
    "https://lrclib.net",
    "https://mobileservice.kugou.com",
    "https://lyrics.kugou.com",
    "https://genius.com",
    "https://music.apple.com",
    "https://amp-api.music.apple.com",
];

fn origin_of(url: &str) -> Option<String> {
    url::Url::parse(url)
        .ok()
        .map(|parsed| parsed.origin().ascii_serialization())
}

/// Which of `origins` the user has granted: all of the known ones.
pub fn granted_origins(origins: &[String]) -> Vec<String> {
    origins
        .iter()
        .filter(|origin| LYRIC_ORIGINS.contains(&origin.as_str()))
        .cloned()
        .collect()
}

/// The desktop app has no permission prompt, so this is a no-op.
pub fn request_origins(origins: &[String]) {
    let _ = origins;
}

pub async fn fetch(
    app: &AppHandle,
    url: &str,
    method: Option<&str>,
    headers: Option<&HashMap<String, String>>,
    body: Option<&str>,
    body_encoding: Option<&str>,
) -> BridgeResult<HttpResponse> {
    let Some(origin) = origin_of(url) else {
        return Err(BridgeError::forbidden(format!(
            "lyrics.fetch doesn't serve {url}"
        )));
    };
    if !LYRIC_ORIGINS.contains(&origin.as_str()) {
        return Err(BridgeError::forbidden(format!(
            "lyrics.fetch doesn't serve {origin}"
        )));
    }
    let http = app.state::<AppState>().http.clone();
    let method = reqwest::Method::from_bytes(method.unwrap_or("GET").as_bytes())
        .unwrap_or(reqwest::Method::GET);
    let headers = header_map(headers.unwrap_or(&HashMap::new()));
    let body = body
        .filter(|body| !body.is_empty())
        .map(|body| decode_body(body, body_encoding.unwrap_or("text")));
    let request = http.request(method, url, &headers, body);
    let response =
        crate::services::http::send_with_timeout(request, Duration::from_secs(15)).await?;
    http.read(response).await.map_err(BridgeError::from)
}

/// The bridge's `lyrics.permissions` answer.
pub fn permissions(origins: &[String]) -> Value {
    json!({ "granted": granted_origins(origins) })
}
