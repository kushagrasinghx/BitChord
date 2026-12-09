//! Spotify, with the user's own open.spotify.com session: the `sp_dc` cookie
//! stays in the webview's jar and the tokens minted from it stay here. The page
//! only gets playlists, tracks and canvas URLs.
//!
//! Ported from `web/extension/lib/spotify.ts` (SpotifyLibrary.kt,
//! SpotifyCanvasQuery.kt and DesktopSpotifyToken on Android).

use std::collections::HashMap;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use hmac::{Hmac, Mac};
use http::header::{HeaderMap, HeaderValue};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha1::Sha1;
use tauri::{AppHandle, Emitter, Manager};

use crate::error::{BridgeError, BridgeResult};
use crate::services::http::cookie;
use crate::state::AppState;

const WEB_PLAYER: &str = "https://open.spotify.com";
const CDN: &str = "https://open.spotifycdn.com/cdn/build/web-player/";
const PATHFINDER: &str = "https://api-partner.spotify.com/pathfinder/v2/query";
const CLIENT_TOKEN: &str = "https://clienttoken.spotify.com/v1/clienttoken";

const OPERATIONS: [&str; 6] = [
    "libraryV3",
    "fetchPlaylist",
    "fetchLibraryTracks",
    "canvas",
    "searchTracks",
    "profileAttributes",
];

/// The last hashes known to work (SpotifyLibrary.kt, SpotifyCanvasQuery.kt).
fn known_hash(operation: &str) -> &'static str {
    match operation {
        "libraryV3" => "390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455",
        "fetchPlaylist" => "21ea11a6ac75a5f3e01fd365d29c18e0a4a8b7dc09f89bbb5d73910190c6acaf",
        "fetchLibraryTracks" => "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240",
        "canvas" => "575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f",
        "searchTracks" => "b02683192a98dde7966b5e6655a79eeb62713eab703eda9902c932818dd52751",
        "profileAttributes" => "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0",
        _ => "",
    }
}

/// Liked Songs has no playlist uri; SpotifyLibrary.LIKED_ID.
pub const LIKED_ID: &str = "liked";
const LIKED_COVER: &str = "https://misc.scdn.co/liked-songs/liked-songs-640.png";

const FOUND_TTL_MS: f64 = 12.0 * 60.0 * 60_000.0;
const MISSED_TTL_MS: f64 = 30.0 * 60_000.0;
const RETRY_MS: f64 = 60_000.0;

const WEB_PLAYER_KEY: &str = "spotify.webPlayer";
const PREFS_KEY: &str = "spotify.prefs";
const DEVICE_KEY: &str = "spotify.deviceId";

#[derive(Debug, Clone, Serialize, Deserialize)]
struct Secret {
    version: u32,
    codes: Vec<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WebPlayer {
    client_version: String,
    secret: Secret,
    hashes: HashMap<String, String>,
    complete: bool,
    at: f64,
}

#[derive(Debug, Clone)]
struct AccessToken {
    token: String,
    expires_at: f64,
    client_id: Option<String>,
    /// The `sp_dc` it was minted from: another one means another sign-in.
    cookie: String,
}

#[derive(Debug, Clone)]
struct ClientToken {
    token: String,
    expires_at: f64,
}

#[derive(Debug, Default)]
struct Inner {
    access: Option<AccessToken>,
    client: Option<ClientToken>,
    retry_after: f64,
    device_id: Option<String>,
    profile: Option<Value>,
    web_player: Option<WebPlayer>,
}

#[derive(Debug, Default)]
pub struct SpotifyState {
    inner: tokio::sync::Mutex<Inner>,
}

fn now_ms() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64() * 1000.0)
        .unwrap_or(0.0)
}

// ---- Preferences ----------------------------------------------------------------

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
struct Prefs {
    #[serde(default = "default_true")]
    connected: bool,
}

fn default_true() -> bool {
    true
}

fn prefs(app: &AppHandle) -> Prefs {
    app.state::<AppState>()
        .storage
        .get_one(PREFS_KEY)
        .and_then(|value| serde_json::from_value(value).ok())
        .unwrap_or(Prefs { connected: true })
}

fn set_connected_pref(app: &AppHandle, connected: bool) {
    app.state::<AppState>()
        .storage
        .set_one(PREFS_KEY, json!({ "connected": connected }));
}

// ---- Reading the web player's own values ----------------------------------------

/// A JavaScript string literal's body, unescaped.
pub fn unescape_js(body: &str) -> String {
    let mut out = String::with_capacity(body.len());
    let mut chars = body.chars().peekable();
    while let Some(ch) = chars.next() {
        if ch != '\\' {
            out.push(ch);
            continue;
        }
        match chars.next() {
            Some('u') => {
                let mut hex = String::new();
                if chars.peek() == Some(&'{') {
                    chars.next();
                    while let Some(next) = chars.next() {
                        if next == '}' {
                            break;
                        }
                        hex.push(next);
                    }
                } else {
                    for _ in 0..4 {
                        if let Some(next) = chars.next() {
                            hex.push(next);
                        }
                    }
                }
                if let Ok(code) = u32::from_str_radix(&hex, 16) {
                    if let Some(character) = char::from_u32(code) {
                        out.push(character);
                    }
                }
            }
            Some('x') => {
                let mut hex = String::new();
                for _ in 0..2 {
                    if let Some(next) = chars.next() {
                        hex.push(next);
                    }
                }
                if let Ok(code) = u32::from_str_radix(&hex, 16) {
                    if let Some(character) = char::from_u32(code) {
                        out.push(character);
                    }
                }
            }
            Some(escape) => out.push(match escape {
                'n' => '\n',
                'r' => '\r',
                't' => '\t',
                'b' => '\u{8}',
                'f' => '\u{c}',
                'v' => '\u{b}',
                '0' => '\0',
                other => other,
            }),
            None => {}
        }
    }
    out
}

/// `{secret:'…',version:61}` as the bundle declares them, newest first.
fn secrets_in(script: &str) -> Vec<Secret> {
    static SINGLE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    static DOUBLE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let single = SINGLE.get_or_init(|| {
        regex::Regex::new(r"\{secret:'((?:\\.|[^'])*)',version:(\d+)\}").expect("secret regex")
    });
    let double = DOUBLE.get_or_init(|| {
        regex::Regex::new(r#"\{secret:"((?:\\.|[^"])*)",version:(\d+)\}"#).expect("secret regex")
    });
    let mut found = Vec::new();
    for regex in [single, double] {
        for captures in regex.captures_iter(script) {
            let secret = captures.get(1).map(|m| unescape_js(m.as_str())).unwrap_or_default();
            let version = captures
                .get(2)
                .and_then(|m| m.as_str().parse().ok())
                .unwrap_or(0);
            found.push(Secret {
                version,
                codes: secret.chars().map(|c| c as u32).collect(),
            });
        }
    }
    found.sort_by(|a, b| b.version.cmp(&a.version));
    found
}

/// `"canvas","query","<64 hex>"`: SpotifyCanvasQuery.findQueryHash.
fn query_hash_in(script: &str, operation: &str) -> Option<String> {
    let pattern = format!(
        "[\"']{operation}[\"']\\s*,\\s*[\"']query[\"']\\s*,\\s*[\"']([0-9a-f]{{64}})[\"']"
    );
    let regex = regex::Regex::new(&pattern).ok()?;
    regex
        .captures(script)
        .and_then(|captures| captures.get(1))
        .map(|m| m.as_str().to_string())
}

async fn text(app: &AppHandle, url: &str) -> Option<String> {
    let http = app.state::<AppState>().http.clone();
    let request = http.request(reqwest::Method::GET, url, &HeaderMap::new(), None);
    let response = crate::services::http::send_with_timeout(request, Duration::from_secs(30))
        .await
        .ok()?;
    if !response.status().is_success() {
        return None;
    }
    response.text().await.ok()
}

async fn read_web_player(app: &AppHandle) -> WebPlayer {
    let html = text(app, &format!("{WEB_PLAYER}/")).await.unwrap_or_default();
    let client_version = {
        static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
        let re = RE.get_or_init(|| {
            regex::Regex::new(r#"<script id="appServerConfig" type="text/plain">([^<]+)</script>"#)
                .expect("config regex")
        });
        re.captures(&html)
            .and_then(|captures| captures.get(1))
            .and_then(|m| {
                use base64::Engine;
                base64::engine::general_purpose::STANDARD
                    .decode(m.as_str())
                    .ok()
            })
            .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
            .and_then(|value| {
                value
                    .get("clientVersion")
                    .and_then(Value::as_str)
                    .map(str::to_string)
            })
            .unwrap_or_default()
    };
    static BUNDLE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let bundle_url = BUNDLE
        .get_or_init(|| {
            regex::Regex::new(r"https://open\.spotifycdn\.com/cdn/build/web-player/web-player\.[0-9a-f]+\.js")
                .expect("bundle regex")
        })
        .captures(&html)
        .and_then(|captures| captures.get(0))
        .map(|m| m.as_str().to_string());
    let bundle = match bundle_url {
        Some(url) => text(app, &url).await.unwrap_or_default(),
        None => String::new(),
    };

    // searchTracks is declared in the search route's chunk, which the player
    // loads on demand; its file name comes from the bundle's chunk table.
    let mut search_chunk = String::new();
    static SEARCH_ID: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    if let Some(id) = SEARCH_ID
        .get_or_init(|| regex::Regex::new(r#"(\d+):"xpui-routes-search""#).expect("search id"))
        .captures(&bundle)
        .and_then(|captures| captures.get(1))
        .map(|m| m.as_str().to_string())
    {
        let pattern = format!(r#"\b{id}:"([0-9a-f]{{8}})""#);
        if let Ok(regex) = regex::Regex::new(&pattern) {
            for captures in regex.captures_iter(&bundle) {
                if let Some(part) = captures.get(1) {
                    search_chunk = text(app, &format!("{CDN}xpui-routes-search.{}.js", part.as_str()))
                        .await
                        .unwrap_or_default();
                    if !search_chunk.is_empty() {
                        break;
                    }
                }
            }
        }
    }

    let secret = secrets_in(&bundle).into_iter().next();
    let mut hashes = HashMap::new();
    for operation in OPERATIONS {
        let found = query_hash_in(&bundle, operation)
            .or_else(|| query_hash_in(&search_chunk, operation));
        hashes.insert(
            operation.to_string(),
            found.unwrap_or_else(|| known_hash(operation).to_string()),
        );
    }
    let complete = secret.is_some()
        && !client_version.is_empty()
        && OPERATIONS.iter().all(|op| {
            hashes
                .get(*op)
                .map(|hash| hash.len() == 64 && *hash != known_hash(op))
                .unwrap_or(false)
        });
    if !complete {
        log::warn!("BitChord: Spotify web player read partially");
    }
    WebPlayer {
        client_version: if client_version.is_empty() {
            "1.2.77.0".into()
        } else {
            client_version
        },
        secret: secret.unwrap_or(Secret {
            version: 12,
            codes: vec![107, 81, 49, 57, 67, 93, 87, 81, 69, 67, 40, 93, 48, 50, 46, 91, 94, 113, 41, 47],
        }),
        hashes,
        complete,
        at: now_ms(),
    }
}

async fn web_player(app: &AppHandle, force: bool) -> WebPlayer {
    let state = app.state::<AppState>();
    if !force {
        if let Some(cached) = state.spotify.inner.lock().await.web_player.clone() {
            let ttl = if cached.complete {
                FOUND_TTL_MS
            } else {
                MISSED_TTL_MS
            };
            if now_ms() - cached.at < ttl {
                return cached;
            }
        }
        if let Some(stored) = state
            .storage
            .get_one(WEB_PLAYER_KEY)
            .and_then(|value| serde_json::from_value::<WebPlayer>(value).ok())
        {
            let ttl = if stored.complete {
                FOUND_TTL_MS
            } else {
                MISSED_TTL_MS
            };
            if now_ms() - stored.at < ttl {
                state.spotify.inner.lock().await.web_player = Some(stored.clone());
                return stored;
            }
        }
    }
    let player = read_web_player(app).await;
    state.spotify.inner.lock().await.web_player = Some(player.clone());
    state
        .storage
        .set_one(WEB_PLAYER_KEY, serde_json::to_value(&player).unwrap_or(Value::Null));
    player
}

// ---- TOTP ------------------------------------------------------------------------

/// Six digits over SHA-1, thirty-second steps, from the secret's codes XORed
/// with their index.
pub fn totp(codes: &[u32], epoch_ms: f64) -> String {
    let key: String = codes
        .iter()
        .enumerate()
        .filter_map(|(index, code)| {
            char::from_u32(code ^ ((index % 33 + 9) as u32))
        })
        .collect();
    let counter = (epoch_ms / 1000.0 / 30.0).floor() as u64;
    let mut mac = Hmac::<Sha1>::new_from_slice(key.as_bytes()).expect("an hmac key");
    mac.update(&counter.to_be_bytes());
    let hash = mac.finalize().into_bytes();
    let offset = (hash[hash.len() - 1] & 0x0f) as usize;
    let binary = ((hash[offset] as u32 & 0x7f) << 24)
        | ((hash[offset + 1] as u32) << 16)
        | ((hash[offset + 2] as u32) << 8)
        | hash[offset + 3] as u32;
    format!("{:06}", binary % 1_000_000)
}

// ---- Tokens ----------------------------------------------------------------------

async fn access_token(app: &AppHandle) -> BridgeResult<AccessToken> {
    let cookie = cookie(app, &format!("{WEB_PLAYER}/"), "sp_dc").await;
    let state = app.state::<AppState>();
    {
        let mut inner = state.spotify.inner.lock().await;
        if let Some(access) = &inner.access {
            if access.cookie != cookie.clone().unwrap_or_default() {
                inner.access = None;
                inner.client = None;
                inner.retry_after = 0.0;
                inner.profile = None;
            } else if now_ms() < access.expires_at - 30_000.0 {
                return Ok(access.clone());
            }
        }
    }
    mint(app).await
}

async fn mint(app: &AppHandle) -> BridgeResult<AccessToken> {
    let state = app.state::<AppState>();
    if !prefs(app).connected {
        return Err(BridgeError::unauthenticated("Spotify is disconnected"));
    }
    let Some(cookie_value) = cookie(app, &format!("{WEB_PLAYER}/"), "sp_dc").await else {
        return Err(BridgeError::unauthenticated(
            "Not signed in to Spotify in this browser",
        ));
    };
    if now_ms() < state.spotify.inner.lock().await.retry_after {
        return Err(BridgeError::unauthenticated(
            "Spotify would not mint a token; trying again shortly",
        ));
    }

    let http = state.http.clone();
    for force in [false, true] {
        let player = web_player(app, force).await;
        let code = totp(&player.secret.codes, now_ms());
        let query = format!(
            "reason=init&productType=web-player&totp={code}&totpServer={code}&totpVer={}",
            player.secret.version
        );
        let mut headers = HeaderMap::new();
        headers.insert("accept", HeaderValue::from_static("application/json"));
        if let Ok(value) = HeaderValue::from_str(&format!("sp_dc={cookie_value}")) {
            headers.insert("cookie", value);
        }
        let url = format!("{WEB_PLAYER}/api/token?{query}");
        let request = http.request(reqwest::Method::GET, &url, &headers, None);
        let response = crate::services::http::send_with_timeout(request, Duration::from_secs(30)).await?;
        let status = response.status().as_u16();
        let text = response.text().await.map_err(BridgeError::from)?;
        let body: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
        if body
            .get("totpVerExpired")
            .and_then(Value::as_bool)
            .unwrap_or(false)
            && !force
        {
            continue;
        }
        if status == 401 {
            return Err(BridgeError::unauthenticated(
                "Your Spotify session has expired. Sign in again at open.spotify.com.",
            ));
        }
        if body
            .get("isAnonymous")
            .and_then(Value::as_bool)
            .unwrap_or(false)
        {
            return Err(BridgeError::unauthenticated(
                "Not signed in to Spotify in this browser",
            ));
        }
        if let Some(token) = body.get("accessToken").and_then(Value::as_str) {
            let access = AccessToken {
                token: token.to_string(),
                expires_at: body
                    .get("accessTokenExpirationTimestampMs")
                    .and_then(Value::as_f64)
                    .unwrap_or_else(|| now_ms() + 3_600_000.0),
                client_id: body
                    .get("clientId")
                    .and_then(Value::as_str)
                    .map(str::to_string),
                cookie: cookie_value.clone(),
            };
            state.spotify.inner.lock().await.access = Some(access.clone());
            return Ok(access);
        }
    }
    state.spotify.inner.lock().await.retry_after = now_ms() + RETRY_MS;
    Err(BridgeError::unauthenticated(
        "Spotify would not mint a token",
    ))
}

async fn device_id(app: &AppHandle) -> String {
    let state = app.state::<AppState>();
    if let Some(id) = state.spotify.inner.lock().await.device_id.clone() {
        return id;
    }
    let stored = state
        .storage
        .get_one(DEVICE_KEY)
        .and_then(|value| value.as_str().map(str::to_string));
    let id = stored.unwrap_or_else(|| uuid::Uuid::new_v4().simple().to_string());
    state.spotify.inner.lock().await.device_id = Some(id.clone());
    if state.storage.get_one(DEVICE_KEY).is_none() {
        state.storage.set_one(DEVICE_KEY, json!(id));
    }
    id
}

fn platform_os() -> &'static str {
    if cfg!(target_os = "windows") {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else {
        "linux"
    }
}

async fn client_token(app: &AppHandle) -> Option<String> {
    let state = app.state::<AppState>();
    if let Some(client) = state.spotify.inner.lock().await.client.clone() {
        if now_ms() < client.expires_at - 30_000.0 {
            return Some(client.token);
        }
    }
    let bearer = access_token(app).await.ok()?;
    let Some(client_id) = bearer.client_id.clone() else {
        return None;
    };
    let player = web_player(app, false).await;
    let http = state.http.clone();
    let mut headers = HeaderMap::new();
    headers.insert("accept", HeaderValue::from_static("application/json"));
    headers.insert("content-type", HeaderValue::from_static("application/json"));
    let body = json!({
        "client_data": {
            "client_version": player.client_version,
            "client_id": client_id,
            "js_sdk_data": {
                "device_brand": "unknown",
                "device_model": "unknown",
                "os": platform_os(),
                "os_version": "unknown",
                "device_id": device_id(app).await,
                "device_type": "computer"
            }
        }
    });
    let request = http.request(
        reqwest::Method::POST,
        CLIENT_TOKEN,
        &headers,
        Some(body.to_string().into_bytes()),
    );
    let response = crate::services::http::send_with_timeout(request, Duration::from_secs(30))
        .await
        .ok()?;
    let value: Value = response.json().await.ok()?;
    if value.get("response_type").and_then(Value::as_str) != Some("RESPONSE_GRANTED_TOKEN_RESPONSE") {
        return None;
    }
    let token = value
        .pointer("/granted_token/token")
        .and_then(Value::as_str)?
        .to_string();
    let expires = value
        .pointer("/granted_token/expires_after_seconds")
        .and_then(Value::as_f64)
        .unwrap_or(3600.0);
    let client = ClientToken {
        token: token.clone(),
        expires_at: now_ms() + expires * 1000.0,
    };
    state.spotify.inner.lock().await.client = Some(client);
    Some(token)
}

// ---- Pathfinder -----------------------------------------------------------------

async fn gql(
    app: &AppHandle,
    operation: &str,
    variables: Value,
    retried: bool,
) -> BridgeResult<Value> {
    let bearer = access_token(app).await?;
    let player = web_player(app, false).await;
    let client_tok = client_token(app).await;
    let state = app.state::<AppState>();
    let http = state.http.clone();

    let mut headers = HeaderMap::new();
    if let Ok(value) = HeaderValue::from_str(&format!("Bearer {}", bearer.token)) {
        headers.insert("authorization", value);
    }
    headers.insert("accept", HeaderValue::from_static("application/json"));
    headers.insert("content-type", HeaderValue::from_static("application/json;charset=UTF-8"));
    headers.insert("app-platform", HeaderValue::from_static("WebPlayer"));
    if let Some(token) = client_tok {
        if let Ok(value) = HeaderValue::from_str(&token) {
            headers.insert("client-token", value);
        }
    }
    let body = json!({
        "variables": variables,
        "operationName": operation,
        "extensions": {
            "persistedQuery": {
                "version": 1,
                "sha256Hash": player.hashes.get(operation).cloned().unwrap_or_default()
            }
        }
    });
    let request = http.request(
        reqwest::Method::POST,
        PATHFINDER,
        &headers,
        Some(body.to_string().into_bytes()),
    );
    let response =
        crate::services::http::send_with_timeout(request, Duration::from_secs(30)).await?;
    let status = response.status().as_u16();
    let text = response.text().await.map_err(BridgeError::from)?;
    let value: Value = serde_json::from_str(&text).unwrap_or(Value::Null);

    if status == 401 && !retried {
        invalidate_session(app);
        return Box::pin(gql(app, operation, variables, true)).await;
    }
    let errors = value
        .get("errors")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    if errors
        .iter()
        .any(|error| {
            error
                .get("message")
                .and_then(Value::as_str)
                .map(|message| message.contains("PersistedQueryNotFound"))
                .unwrap_or(false)
        })
        && !retried
    {
        web_player(app, true).await;
        return Box::pin(gql(app, operation, variables, true)).await;
    }
    if status >= 400 {
        return Err(BridgeError::internal(format!(
            "Spotify {operation} failed ({status})"
        )));
    }
    if value.is_null() {
        return Err(BridgeError::internal(format!(
            "Spotify {operation} answered with something other than JSON"
        )));
    }
    if !errors.is_empty() && value.get("data").map(Value::is_null).unwrap_or(true) {
        let messages = errors
            .iter()
            .filter_map(|error| error.get("message").and_then(Value::as_str))
            .collect::<Vec<_>>()
            .join("; ");
        return Err(BridgeError::internal(messages));
    }
    Ok(value)
}

// ---- Parsing --------------------------------------------------------------------

fn obj(value: &Value) -> Option<&serde_json::Map<String, Value>> {
    value.as_object()
}

fn arr(value: &Value) -> &[Value] {
    value.as_array().map(Vec::as_slice).unwrap_or(&[])
}

fn str(value: &Value) -> Option<&str> {
    value.as_str()
}

fn num(value: &Value) -> Option<f64> {
    value.as_f64()
}

fn path<'a>(value: &'a Value, keys: &[&str]) -> &'a Value {
    let mut at = value;
    for key in keys {
        at = at.get(key).unwrap_or(&Value::Null);
    }
    at
}

fn largest(sources: &Value) -> Option<String> {
    let mut best: Option<(String, f64)> = None;
    for source in arr(sources) {
        let Some(url) = str(path(source, &["url"])) else {
            continue;
        };
        let width = num(path(source, &["width"])).unwrap_or(0.0);
        if best.as_ref().map(|(_, w)| width > *w).unwrap_or(true) {
            best = Some((url.to_string(), width));
        }
    }
    best.map(|(url, _)| url)
}

fn sized(sources: &Value, min: f64) -> Option<String> {
    let mut list: Vec<(String, f64)> = Vec::new();
    for source in arr(sources) {
        if let Some(url) = str(path(source, &["url"])) {
            list.push((url.to_string(), num(path(source, &["width"])).unwrap_or(0.0)));
        }
    }
    list.sort_by(|a, b| a.1.total_cmp(&b.1));
    list.iter()
        .find(|(_, width)| *width >= min)
        .or_else(|| list.last())
        .map(|(url, _)| url.clone())
}

fn artists_of(data: &Value) -> String {
    arr(path(data, &["artists", "items"]))
        .iter()
        .filter_map(|artist| str(path(artist, &["profile", "name"])))
        .filter(|name| !name.trim().is_empty())
        .collect::<Vec<_>>()
        .join(", ")
}

fn track_of(data: &Value, uri: Option<&str>) -> Option<Value> {
    let title = str(path(data, &["name"])).map(str::trim).filter(|t| !t.is_empty())?;
    let uri = uri?;
    let album = obj(path(data, &["albumOfTrack"]));
    Some(json!({
        "id": uri.split(':').next_back().unwrap_or(uri),
        "title": title,
        "artist": artists_of(data),
        "album": album.and_then(|album| str(album.get("name").unwrap_or(&Value::Null))),
        "durationMs": num(path(data, &["trackDuration", "totalMilliseconds"]))
            .or_else(|| num(path(data, &["duration", "totalMilliseconds"])))
            .unwrap_or(0.0),
        "imageUrl": sized(path(data, &["albumOfTrack", "coverArt", "sources"]), 300.0),
    }))
}

fn parse_playlist_page(root: &Value) -> BridgeResult<Value> {
    let library = obj(path(root, &["data", "me", "libraryV3"]))
        .ok_or_else(|| BridgeError::internal("Spotify library response was empty"))?;
    let raw = library.get("items").map(arr).unwrap_or(&[]);
    let mut items = Vec::new();
    for entry in raw {
        let Some(wrapper) = obj(path(entry, &["item"])) else {
            continue;
        };
        let Some(kind) = str(wrapper.get("__typename").unwrap_or(&Value::Null)) else {
            continue;
        };
        if !kind.to_ascii_lowercase().contains("playlist") {
            continue;
        }
        let Some(data) = obj(wrapper.get("data").unwrap_or(&Value::Null)) else {
            continue;
        };
        if str(data.get("__typename").unwrap_or(&Value::Null)) != Some("Playlist") {
            continue;
        }
        let Some(uri) = str(wrapper.get("_uri").unwrap_or(&Value::Null)) else {
            continue;
        };
        let Some(name) = str(data.get("name").unwrap_or(&Value::Null)).filter(|n| !n.trim().is_empty())
        else {
            continue;
        };
        items.push(json!({
            "id": uri.split(':').next_back().unwrap_or(uri),
            "name": name,
            "owner": data.get("ownerV2").and_then(|v| v.get("data")).and_then(|v| v.get("name")).and_then(Value::as_str),
            "imageUrl": largest(data.get("images").and_then(|v| v.get("items")).and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]).first().unwrap_or(&Value::Null)),
        }));
    }
    let total = num(library.get("totalCount").unwrap_or(&Value::Null)).unwrap_or(raw.len() as f64);
    Ok(json!({ "items": items, "total": total, "raw": raw.len() }))
}

fn parse_track_page(root: &Value) -> BridgeResult<Value> {
    let content = obj(path(root, &["data", "playlistV2", "content"]))
        .ok_or_else(|| BridgeError::internal("Spotify playlist response was empty"))?;
    let raw = content.get("items").map(arr).unwrap_or(&[]);
    let items: Vec<Value> = raw
        .iter()
        .filter_map(|entry| {
            let data = path(entry, &["itemV2", "data"]);
            let uri = str(path(data, &["uri"])).or_else(|| str(path(data, &["_uri"])));
            track_of(data, uri)
        })
        .collect();
    let total = num(content.get("totalCount").unwrap_or(&Value::Null)).unwrap_or(raw.len() as f64);
    Ok(json!({ "items": items, "total": total, "raw": raw.len() }))
}

fn parse_liked_page(root: &Value) -> BridgeResult<Value> {
    let tracks = obj(path(root, &["data", "me", "library", "tracks"]))
        .ok_or_else(|| BridgeError::internal("Spotify liked songs response was empty"))?;
    let raw = tracks.get("items").map(arr).unwrap_or(&[]);
    let items: Vec<Value> = raw
        .iter()
        .filter_map(|entry| {
            let wrapper = path(entry, &["track"]);
            let data = path(wrapper, &["data"]);
            let uri = str(path(wrapper, &["_uri"])).or_else(|| str(path(data, &["uri"])));
            track_of(data, uri)
        })
        .collect();
    let total = num(tracks.get("totalCount").unwrap_or(&Value::Null)).unwrap_or(raw.len() as f64);
    Ok(json!({ "items": items, "total": total, "raw": raw.len() }))
}

fn parse_search_tracks(root: &Value) -> Vec<Value> {
    arr(path(root, &["data", "searchV2", "tracksV2", "items"]))
        .iter()
        .filter_map(|entry| {
            let data = path(entry, &["item", "data"]);
            track_of(data, str(path(data, &["uri"])))
        })
        .collect()
}

fn parse_canvas(root: &Value) -> Option<String> {
    let url = str(path(root, &["data", "trackUnion", "canvas", "url"]))?;
    static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let re = RE.get_or_init(|| regex::Regex::new(r"\.mp4(?:[?#]|$)").expect("canvas regex"));
    (url.starts_with("https://") && re.is_match(url)).then(|| url.to_string())
}

// ---- What the bridge serves -------------------------------------------------------

pub async fn playlists(app: &AppHandle, offset: i64) -> BridgeResult<Value> {
    let root = gql(
        app,
        "libraryV3",
        json!({
            "filters": ["Playlists"],
            "order": Value::Null,
            "textFilter": "",
            "features": ["LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "EVENTS"],
            "limit": 50,
            "offset": offset,
            "flatten": true,
            "expandedFolders": [],
            "folderUri": Value::Null,
            "includeFoldersWhenFlattening": false
        }),
        false,
    )
    .await?;
    let mut page = parse_playlist_page(&root)?;
    if offset == 0 {
        if let Some(items) = page.get_mut("items").and_then(Value::as_array_mut) {
            items.insert(
                0,
                json!({ "id": LIKED_ID, "name": "Liked Songs", "owner": Value::Null, "imageUrl": LIKED_COVER }),
            );
        }
    }
    Ok(page)
}

pub async fn tracks(app: &AppHandle, playlist_id: &str, offset: i64) -> BridgeResult<Value> {
    if playlist_id == LIKED_ID {
        return parse_liked_page(&gql(
            app,
            "fetchLibraryTracks",
            json!({ "offset": offset, "limit": 100 }),
            false,
        )
        .await?);
    }
    parse_track_page(&gql(
        app,
        "fetchPlaylist",
        json!({
            "uri": format!("spotify:playlist:{playlist_id}"),
            "offset": offset,
            "limit": 100,
            "enableWatchFeedEntrypoint": false
        }),
        false,
    )
    .await?)
}

pub async fn playlist_info(app: &AppHandle, playlist_id: &str) -> BridgeResult<Value> {
    if playlist_id == LIKED_ID {
        let page = parse_liked_page(
            &gql(
                app,
                "fetchLibraryTracks",
                json!({ "offset": 0, "limit": 1 }),
                false,
            )
            .await?,
        )?;
        return Ok(json!({
            "name": "Liked Songs",
            "owner": Value::Null,
            "imageUrl": LIKED_COVER,
            "total": page.get("total").cloned().unwrap_or(json!(0))
        }));
    }
    let root = gql(
        app,
        "fetchPlaylist",
        json!({
            "uri": format!("spotify:playlist:{playlist_id}"),
            "offset": 0,
            "limit": 1,
            "enableWatchFeedEntrypoint": false
        }),
        false,
    )
    .await?;
    let playlist = path(&root, &["data", "playlistV2"]);
    Ok(json!({
        "name": str(playlist.get("name").unwrap_or(&Value::Null)).unwrap_or("Playlist"),
        "owner": str(path(playlist, &["ownerV2", "data", "name"])),
        "imageUrl": largest(path(arr(path(playlist, &["images", "items"])).first().unwrap_or(&Value::Null), &["sources"])),
        "total": num(path(playlist, &["content", "totalCount"])).unwrap_or(0.0)
    }))
}

pub async fn search_tracks(app: &AppHandle, query: &str) -> BridgeResult<Vec<Value>> {
    let root = gql(
        app,
        "searchTracks",
        json!({
            "searchTerm": query,
            "offset": 0,
            "limit": 10,
            "numberOfTopResults": 5,
            "includeAudiobooks": false,
            "includePreReleases": false,
            "includeAuthors": false
        }),
        false,
    )
    .await?;
    Ok(parse_search_tracks(&root))
}

pub async fn canvas(app: &AppHandle, track_id: &str) -> BridgeResult<Option<String>> {
    let root = gql(
        app,
        "canvas",
        json!({ "trackUri": format!("spotify:track:{track_id}") }),
        false,
    )
    .await?;
    Ok(parse_canvas(&root))
}

// ---- Sign-in state ---------------------------------------------------------------

pub fn invalidate_session(app: &AppHandle) {
    let state = app.state::<AppState>();
    state.spotify.inner.try_lock().map(|mut inner| {
        inner.access = None;
        inner.client = None;
        inner.retry_after = 0.0;
        inner.profile = None;
    }).ok();
}

pub async fn set_connected(app: &AppHandle, connected: bool) -> BridgeResult<Value> {
    set_connected_pref(app, connected);
    invalidate_session(app);
    auth_state(app).await
}

/// `sp_dc` arriving or leaving is a Spotify sign-in or sign-out.
pub fn is_session_cookie(name: &str, domain: &str) -> bool {
    name == "sp_dc" && domain.trim_start_matches('.').ends_with("spotify.com")
}

pub async fn auth_state(app: &AppHandle) -> BridgeResult<Value> {
    let cookie = cookie(app, &format!("{WEB_PLAYER}/"), "sp_dc").await;
    let browser_signed_in = cookie.as_deref().map(|c| !c.is_empty()).unwrap_or(false);
    let connected = prefs(app).connected;
    let base = json!({
        "browserSignedIn": browser_signed_in,
        "connected": connected,
        "signedIn": false,
        "user": Value::Null,
        "problem": Value::Null
    });
    if !browser_signed_in || !connected {
        return Ok(base);
    }
    let state = app.state::<AppState>();
    if let Some(profile) = state.spotify.inner.lock().await.profile.clone() {
        let mut value = base.clone();
        value["signedIn"] = json!(true);
        value["user"] = profile;
        return Ok(value);
    }
    match gql(app, "profileAttributes", json!({}), false).await {
        Ok(root) => {
            let profile = path(&root, &["data", "me", "profile"]);
            let value = json!({
                "name": str(profile.get("name").unwrap_or(&Value::Null))
                    .or_else(|| str(profile.get("username").unwrap_or(&Value::Null)))
                    .unwrap_or("Spotify"),
                "avatarUrl": sized(path(profile, &["avatar", "sources"]), 64.0)
            });
            state.spotify.inner.lock().await.profile = Some(value.clone());
            let mut state_value = base;
            state_value["signedIn"] = json!(true);
            state_value["user"] = value;
            Ok(state_value)
        }
        Err(error) => {
            let mut value = base;
            value["problem"] = json!(error.message);
            Ok(value)
        }
    }
}

/// Re-reads the Spotify session and tells the page, after a cookie change.
pub async fn refresh_and_broadcast(app: &AppHandle) {
    invalidate_session(app);
    match auth_state(app).await {
        Ok(state) => {
            let _ = app.emit(
                "bitchord-bridge:event",
                json!({ "event": "spotify.authState", "data": state }),
            );
        }
        Err(error) => log::warn!("BitChord: reading the Spotify session failed: {error}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unescapes_a_javascript_literal() {
        assert_eq!(unescape_js(r"a\nb\u0041"), "a\nbA");
        assert_eq!(unescape_js(r"\u{1F3B6}"), "🎶");
    }

    #[test]
    fn finds_the_newest_secret() {
        let script = r#"var a={secret:"\\u0061\\u0062",version:12};var b={secret:'cd',version:61};"#;
        let secrets = secrets_in(script);
        assert_eq!(secrets.first().map(|s| s.version), Some(61));
        assert_eq!(secrets.first().map(|s| s.codes.clone()), Some(vec![99, 100]));
    }

    #[test]
    fn totp_is_six_digits_and_repeatable() {
        let codes = [107, 81, 49, 57, 67, 93, 87, 81, 69, 67, 40, 93, 48, 50, 46, 91, 94, 113, 41, 47];
        let a = totp(&codes, 1_700_000_000_000.0);
        let b = totp(&codes, 1_700_000_000_000.0);
        assert_eq!(a, b);
        assert_eq!(a.len(), 6);
        assert!(a.chars().all(|c| c.is_ascii_digit()));
    }

    #[test]
    fn parses_a_playlist_page() {
        let root = serde_json::json!({
            "data": { "me": { "libraryV3": {
                "totalCount": 2,
                "items": [
                    { "item": { "__typename": "PlaylistResponseWrapper", "data": {
                        "__typename": "Playlist", "name": "Late Night", "ownerV2": { "data": { "name": "Alice" } },
                        "images": { "items": [ { "sources": [ { "url": "https://i.test/640", "width": 640 } ] } ] }
                    }, "_uri": "spotify:playlist:abc" } },
                    { "item": { "__typename": "AlbumResponseWrapper", "data": { "__typename": "Album" } } }
                ]
            } } }
        });
        let page = parse_playlist_page(&root).unwrap();
        assert_eq!(page["items"].as_array().unwrap().len(), 1);
        assert_eq!(page["items"][0]["id"], "abc");
        assert_eq!(page["total"].as_f64(), Some(2.0));
    }

    #[test]
    fn accepts_only_an_mp4_canvas() {
        let good = serde_json::json!({ "data": { "trackUnion": { "canvas": { "url": "https://s.test/a.mp4?x=1" } } } });
        let bad = serde_json::json!({ "data": { "trackUnion": { "canvas": { "url": "https://s.test/a.webm" } } } });
        assert_eq!(parse_canvas(&good).as_deref(), Some("https://s.test/a.mp4?x=1"));
        assert_eq!(parse_canvas(&bad), None);
    }
}
