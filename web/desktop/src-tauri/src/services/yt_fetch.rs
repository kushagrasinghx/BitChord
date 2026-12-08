//! The bridge's `yt.fetch`: a request to YouTube from the app, with YouTube's
//! Origin and Referer (the session rules in `proxy/rules.rs`), anonymous by
//! default or signed as the chosen channel. The page gets the response, as it
//! would from YouTube's own site, but never the cookies or the signature.

use std::collections::HashMap;

use http::header::{HeaderMap, HeaderValue};
use serde::Deserialize;
use serde_json::Value;

use tauri::{AppHandle, Manager};

use crate::error::{BridgeError, BridgeResult};
use crate::services::http::{decode_body, header_map, Http, HttpResponse};
use crate::services::yt_auth;
use crate::state::AppState;

/// Where an anonymous `yt.fetch` may go: BotGuard, which a page can't call with
/// YouTube's Origin.
const ALLOWED_ANONYMOUS: [&str; 1] = ["https://www.youtube.com/api/jnn/"];
/// Where a signed one may go: InnerTube only, never an account or settings page.
const ALLOWED_SIGNED: [&str; 2] = [
    "https://music.youtube.com/youtubei/v1/",
    "https://www.youtube.com/youtubei/v1/",
];
/// The play-reporting pings a player response nominates (playbackTracking).
const STATS: &str = r"^https://(s|music|www)\.youtube\.com/api/stats/(playback|watchtime|atr)(\?|$)";
/// Identity is the app's to set; the page's copies of these are dropped.
const IDENTITY_HEADERS: [&str; 7] = [
    "authorization",
    "cookie",
    "x-goog-authuser",
    "x-goog-pageid",
    "x-origin",
    "origin",
    "referer",
];

#[derive(Debug, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct YtFetchParams {
    pub url: String,
    #[serde(default)]
    pub method: Option<String>,
    #[serde(default)]
    pub headers: Option<HashMap<String, String>>,
    #[serde(default)]
    pub body: Option<String>,
    #[serde(default)]
    pub body_encoding: Option<String>,
    #[serde(default)]
    pub auth: bool,
}

fn allowed_anonymous(url: &str) -> bool {
    ALLOWED_ANONYMOUS.iter().any(|allowed| url.starts_with(allowed))
}

fn allowed_signed(url: &str) -> bool {
    ALLOWED_SIGNED.iter().any(|allowed| url.starts_with(allowed))
}

fn is_stats(url: &str) -> bool {
    static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    RE.get_or_init(|| regex::Regex::new(STATS).expect("stats regex"))
        .is_match(url)
}

fn forbidden(url: &str) -> BridgeError {
    let shown = url::Url::parse(url)
        .map(|parsed| {
            format!(
                "{}{}",
                parsed.origin().ascii_serialization(),
                parsed.path()
            )
        })
        .unwrap_or_else(|_| url.to_string());
    BridgeError::forbidden(format!("yt.fetch doesn't serve {shown}"))
}

pub async fn fetch(app: &AppHandle, params: YtFetchParams) -> BridgeResult<HttpResponse> {
    let http = app.state::<AppState>().http.clone();
    if params.auth {
        return signed(app, &http, params).await;
    }
    if !allowed_anonymous(&params.url) {
        return Err(forbidden(&params.url));
    }
    let method = reqwest::Method::from_bytes(
        params.method.as_deref().unwrap_or("GET").as_bytes(),
    )
    .unwrap_or(reqwest::Method::GET);
    let headers = header_map(params.headers.as_ref().unwrap_or(&HashMap::new()));
    let body = params
        .body
        .as_deref()
        .filter(|body| !body.is_empty())
        .map(|body| decode_body(body, params.body_encoding.as_deref().unwrap_or("text")));
    let request = http.request(method, &params.url, &headers, body);
    let response = crate::services::http::send_with_timeout(request, std::time::Duration::from_secs(45)).await?;
    http.read(response).await.map_err(BridgeError::from)
}

async fn signed(app: &AppHandle, http: &Http, params: YtFetchParams) -> BridgeResult<HttpResponse> {
    let stats = is_stats(&params.url)
        && params.method.as_deref().unwrap_or("GET").eq_ignore_ascii_case("GET");
    if !stats && !allowed_signed(&params.url) {
        return Err(forbidden(&params.url));
    }
    let method = reqwest::Method::from_bytes(
        params.method.as_deref().unwrap_or("GET").as_bytes(),
    )
    .unwrap_or(reqwest::Method::GET);
    let mut headers = HeaderMap::new();
    if let Some(source) = &params.headers {
        for (name, value) in source {
            if IDENTITY_HEADERS.contains(&name.to_ascii_lowercase().as_str()) {
                continue;
            }
            if let (Ok(name), Ok(value)) = (
                http::header::HeaderName::from_bytes(name.as_bytes()),
                HeaderValue::from_str(value),
            ) {
                headers.insert(name, value);
            }
        }
    }
    let body = params
        .body
        .as_deref()
        .filter(|body| !body.is_empty())
        .map(|body| decode_body(body, params.body_encoding.as_deref().unwrap_or("text")));
    let response = yt_auth::signed_request(
        app,
        http,
        &params.url,
        method,
        headers,
        body,
        // A stats ping is signed for YouTube Music, whichever host it goes to,
        // as the web client's are.
        stats.then_some(yt_auth::MUSIC_ORIGIN),
    )
    .await?;
    http.read(response).await.map_err(BridgeError::from)
}

/// Serialises a `serde_json::Value` response as the bridge's envelope.
pub fn ok_value(value: Value) -> Value {
    crate::bridge::ok_response(&uuid::Uuid::new_v4().to_string(), value)
}
