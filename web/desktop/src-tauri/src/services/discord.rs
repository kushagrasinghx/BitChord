//! Discord rich presence, as on the phone and the desktop: the gateway is
//! opened with the account's own token, read from a discord.com window only
//! when the user clicks "Connect Discord". The token is kept in the bridge's
//! storage and never sent to the page.
//!
//! Ported from `web/extension/lib/discord.ts` (KizzyRPC and DiscordWebSocket).

use std::collections::HashMap;
use std::time::Duration;

use base64::Engine;
use futures_util::{SinkExt, StreamExt};
use http::header::{HeaderMap, HeaderValue};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager};
use tokio::sync::mpsc;
use tokio_tungstenite::tungstenite::Message;

use crate::error::{BridgeError, BridgeResult};
use crate::state::AppState;

/// BitChord's own Discord application (DiscordApplication.kt).
pub const APPLICATION_ID: &str = "1543679166967193620";
const GATEWAY: &str = "wss://gateway.discord.gg/?v=9&encoding=json";
const API: &str = "https://discord.com/api/v9";
const PROJECT_URL: &str = "https://github.com/kushagrasinghx/BitChord";
const DEFAULT_BUTTON_1: &str = "Listen on YouTube Music";
const DEFAULT_BUTTON_2: &str = "Visit BitChord";
const APP_NAME: &str = "BitChord";

const INITIAL_RECONNECT_MS: u64 = 1_000;
const MAX_RECONNECT_MS: u64 = 60_000;
const STALE_GRACE_MS: u64 = 15_000;
const IDLE_CLOSE_MS: u64 = 5 * 60_000;

const ACCOUNT_KEY: &str = "discord.account";
const ENABLED_KEY: &str = "discord.enabled";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct AccountUser {
    id: String,
    name: String,
    username: String,
    avatar_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Account {
    token: String,
    user: AccountUser,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscordState {
    pub available: bool,
    pub connected: bool,
    pub enabled: bool,
    pub user: Option<AccountUser>,
    pub gateway: &'static str,
    pub problem: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscordPresenceOptions {
    #[serde(rename = "activityType")]
    pub activity_type: String,
    pub status: String,
    #[serde(rename = "useDetails")]
    pub use_details: bool,
    #[serde(rename = "activityName")]
    pub activity_name: String,
    #[serde(rename = "button1Text")]
    pub button1_text: String,
    #[serde(rename = "button1Visible")]
    pub button1_visible: bool,
    #[serde(rename = "button2Text")]
    pub button2_text: String,
    #[serde(rename = "button2Visible")]
    pub button2_visible: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscordNowPlaying {
    pub video_id: String,
    pub title: String,
    pub artist: String,
    pub album: Option<String>,
    pub artwork_url: Option<String>,
    pub position_ms: f64,
    pub duration_ms: f64,
    pub playback_rate: f64,
}

struct Inner {
    status: &'static str,
    problem: Option<String>,
    last_presence: Option<Value>,
    supervisor: Option<mpsc::UnboundedSender<Command>>,
    /// Bumped by every presence push, so a pending idle close can tell whether
    /// the player has moved on.
    generation: u64,
}

impl Default for Inner {
    fn default() -> Self {
        Self {
            status: "off",
            problem: None,
            last_presence: None,
            supervisor: None,
            generation: 0,
        }
    }
}

#[derive(Default)]
pub struct DiscordService {
    inner: tokio::sync::Mutex<Inner>,
    artwork: std::sync::Mutex<HashMap<String, Option<String>>>,
}

enum Command {
    Presence(Value),
    Clear,
    Close,
}

fn account(app: &AppHandle) -> Option<Account> {
    app.state::<AppState>()
        .storage
        .get_one(ACCOUNT_KEY)
        .and_then(|value| serde_json::from_value(value).ok())
}

fn enabled(app: &AppHandle) -> bool {
    app.state::<AppState>()
        .storage
        .get_one(ENABLED_KEY)
        .and_then(|value| value.as_bool())
        .unwrap_or(false)
}

fn os_name() -> &'static str {
    if cfg!(target_os = "windows") {
        "Windows"
    } else if cfg!(target_os = "macos") {
        "Mac OS X"
    } else {
        "Linux"
    }
}

fn user_agent() -> String {
    // The same Chromium the site's requests presented (http.rs), as the
    // extension's shim did with the real navigator agent.
    crate::services::http::chrome_user_agent()
}

fn browser_version() -> String {
    let agent = user_agent();
    agent
        .split_whitespace()
        .find(|part| part.starts_with("Chrome/"))
        .and_then(|part| part.strip_prefix("Chrome/"))
        .unwrap_or("142.0.0.0")
        .to_string()
}

fn super_properties() -> String {
    let properties = json!({
        "os": os_name(),
        "browser": "Chrome",
        "device": "",
        "system_locale": "en-US",
        "browser_user_agent": user_agent(),
        "browser_version": browser_version(),
        "os_version": "",
        "referrer": "",
        "referring_domain": "",
        "release_channel": "stable",
        "client_build_number": 352675,
        "client_event_source": Value::Null
    });
    base64::engine::general_purpose::STANDARD.encode(properties.to_string())
}

async fn api(
    app: &AppHandle,
    token: &str,
    path: &str,
    body: Option<Value>,
) -> BridgeResult<Value> {
    let state = app.state::<AppState>();
    let http = state.http.clone();
    let mut headers = HeaderMap::new();
    if let Ok(value) = HeaderValue::from_str(token) {
        headers.insert("authorization", value);
    }
    if let Ok(value) = HeaderValue::from_str(&super_properties()) {
        headers.insert("x-super-properties", value);
    }
    if body.is_some() {
        headers.insert("content-type", HeaderValue::from_static("application/json"));
    }
    let method = if body.is_some() {
        reqwest::Method::POST
    } else {
        reqwest::Method::GET
    };
    let bytes = body.map(|value| value.to_string().into_bytes());
    let request = http.request(method, &format!("{API}{path}"), &headers, bytes);
    let response = crate::services::http::send_with_timeout(request, Duration::from_secs(30))
        .await?;
    let status = response.status().as_u16();
    let text = response.text().await.map_err(BridgeError::from)?;
    if status == 401 {
        return Err(BridgeError::unauthenticated("Discord refused the token"));
    }
    if status >= 400 {
        return Err(BridgeError::internal(format!(
            "Discord {path} failed ({status})"
        )));
    }
    serde_json::from_str(&text).map_err(|error| {
        BridgeError::internal(format!("Discord answered with something other than JSON: {error}"))
    })
}

async fn user_info(app: &AppHandle, token: &str) -> BridgeResult<AccountUser> {
    let me = api(app, token, "/users/@me", None).await?;
    let id = me
        .get("id")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    let username = me
        .get("username")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    let name = me
        .get("global_name")
        .and_then(Value::as_str)
        .filter(|name| !name.is_empty())
        .unwrap_or(&username)
        .to_string();
    let avatar_url = me
        .get("avatar")
        .and_then(Value::as_str)
        .map(|avatar| format!("https://cdn.discordapp.com/avatars/{id}/{avatar}.png"));
    Ok(AccountUser {
        id,
        name,
        username,
        avatar_url,
    })
}

/// ExternalAssets.kt: Discord's CDN mirror of an http image, as an `mp:` asset.
async fn external_asset(app: &AppHandle, token: &str, image_url: &str) -> Option<String> {
    if let Some(cached) = app
        .state::<AppState>()
        .discord
        .artwork
        .lock()
        .ok()
        .and_then(|cache| cache.get(image_url).cloned())
    {
        return cached;
    }
    let Ok(list) = api(
        app,
        token,
        &format!("/applications/{APPLICATION_ID}/external-assets"),
        Some(json!({ "urls": [image_url] })),
    )
    .await
    else {
        return None;
    };
    let asset = list
        .as_array()
        .and_then(|items| items.first())
        .and_then(|item| item.get("external_asset_path"))
        .and_then(Value::as_str)
        .map(|path| format!("mp:{path}"));
    if let Ok(mut cache) = app.state::<AppState>().discord.artwork.lock() {
        if cache.len() > 50 {
            cache.clear();
        }
        cache.insert(image_url.to_string(), asset.clone());
    }
    asset
}

fn resolve_variables(text: &str, track: &DiscordNowPlaying) -> String {
    text.replace("{song_name}", &track.title)
        .replace("{artist_name}", &track.artist)
        .replace("{album_name}", track.album.as_deref().unwrap_or(""))
}

async fn build_presence(
    app: &AppHandle,
    token: &str,
    track: &DiscordNowPlaying,
    options: &DiscordPresenceOptions,
) -> Value {
    let now = crate::services::now_ms();
    let rate = if track.playback_rate > 0.0 {
        track.playback_rate
    } else {
        1.0
    };
    let watch_url = format!("https://music.youtube.com/watch?v={}", track.video_id);
    let mut buttons: Vec<(String, String)> = Vec::new();
    if options.button1_visible {
        buttons.push((
            resolve_variables(
                if options.button1_text.is_empty() {
                    DEFAULT_BUTTON_1
                } else {
                    &options.button1_text
                },
                track,
            ),
            watch_url.clone(),
        ));
    }
    if options.button2_visible {
        buttons.push((
            resolve_variables(
                if options.button2_text.is_empty() {
                    DEFAULT_BUTTON_2
                } else {
                    &options.button2_text
                },
                track,
            ),
            PROJECT_URL.to_string(),
        ));
    }
    let art = track
        .artwork_url
        .as_deref()
        .filter(|url| url.starts_with("http"));
    let large_image = match art {
        Some(url) => external_asset(app, token, url).await.or_else(|| Some(url.to_string())),
        None => None,
    };
    let activity_type = match options.activity_type.as_str() {
        "playing" => 0,
        "watching" => 3,
        "competing" => 5,
        _ => 2,
    };
    let mut activity = json!({
        "name": if options.activity_name.trim().is_empty() { APP_NAME.to_string() } else { options.activity_name.trim().to_string() },
        "details": if rate != 1.0 { format!("{} [{:.2}x]", track.title, rate) } else { track.title.clone() },
        "details_url": watch_url,
        "state": track.artist,
        "state_url": Value::Null,
        "type": activity_type,
        "status_display_type": if options.use_details { 2 } else { 1 },
        "timestamps": {
            "start": (now - track.position_ms / rate).round() as i64,
            "end": (now + (track.duration_ms - track.position_ms).max(0.0) / rate).round() as i64
        },
        "assets": {
            "large_image": large_image,
            "small_image": Value::Null,
            "large_text": Value::Null,
            "small_text": Value::Null
        },
        "url": Value::Null
    });
    if !buttons.is_empty() {
        activity["buttons"] = json!(buttons.iter().map(|(label, _)| label).collect::<Vec<_>>());
        activity["metadata"] = json!({ "button_urls": buttons.iter().map(|(_, url)| url).collect::<Vec<_>>() });
        activity["application_id"] = json!(APPLICATION_ID);
    }
    json!({
        "activities": [activity],
        "afk": true,
        "since": now,
        "status": options.status
    })
}

/// The state as the page sees it. Callers holding the service lock use
/// `announce_with`; `announce` is for the rest.
fn announce_with(app: &AppHandle, gateway: &str, problem: &Option<String>) {
    let held = account(app);
    let value = json!({
        "available": true,
        "connected": held.is_some(),
        "enabled": enabled(app),
        "user": held.as_ref().map(|account| json!({
            "name": account.user.name,
            "username": account.user.username,
            "avatarUrl": account.user.avatar_url,
        })),
        "gateway": gateway,
        "problem": problem
    });
    let _ = app.emit("bitchord-bridge:event", json!({ "event": "discord.state", "data": value }));
}

async fn announce(app: &AppHandle) {
    let state = app.state::<AppState>();
    let (gateway, problem) = state.discord.inner.lock().await.clone_inner();
    announce_with(app, gateway, &problem);
}

async fn set_status(app: &AppHandle, status: &'static str, problem: Option<String>) {
    let state = app.state::<AppState>();
    let (gateway, problem) = {
        let mut inner = state.discord.inner.lock().await;
        inner.status = status;
        if status != "error" {
            inner.problem = problem;
        } else {
            inner.problem = problem.or_else(|| inner.problem.clone());
        }
        (inner.status, inner.problem.clone())
    };
    announce_with(app, gateway, &problem);
}

async fn ensure_supervisor(app: &AppHandle, token: &str) {
    let state = app.state::<AppState>();
    let mut guard = state.discord.inner.lock().await;
    if let Some(supervisor) = &guard.supervisor {
        if !supervisor.is_closed() {
            return;
        }
    }
    let (tx, rx) = mpsc::unbounded_channel();
    guard.supervisor = Some(tx);
    drop(guard);
    let app = app.clone();
    let token = token.to_string();
    tauri::async_runtime::spawn(async move {
        supervise(app, token, rx).await;
    });
}

async fn send_command(app: &AppHandle, command: Command) -> bool {
    let state = app.state::<AppState>();
    let sender = state.discord.inner.lock().await.supervisor.clone();
    match sender {
        Some(sender) => sender.send(command).is_ok(),
        None => false,
    }
}

async fn supervise(app: AppHandle, token: String, mut rx: mpsc::UnboundedReceiver<Command>) {
    let mut backoff = Duration::from_millis(INITIAL_RECONNECT_MS);
    let mut last_presence: Option<Value> = None;
    let mut closing = false;
    let mut resume_gateway: Option<String> = None;
    'outer: loop {
        if closing {
            break;
        }
        set_status(&app, "connecting", None).await;
        let gateway = resume_gateway.clone().unwrap_or_else(|| GATEWAY.to_string());
        let (socket, _) = match tokio_tungstenite::connect_async(gateway).await {
            Ok(pair) => pair,
            Err(error) => {
                log::info!("BitChord: Discord gateway connect failed: {error}");
                tokio::time::sleep(backoff).await;
                backoff = Duration::from_millis((backoff.as_millis() as u64 * 2).min(MAX_RECONNECT_MS));
                continue;
            }
        };
        backoff = Duration::from_millis(INITIAL_RECONNECT_MS);
        let (mut sink, mut stream) = socket.split();
        let mut heartbeat_interval = Duration::from_secs(45);
        let mut next_beat = tokio::time::Instant::now() + Duration::from_secs(365 * 24 * 3600);
        let mut awaiting_ack = false;
        let mut last_ack = tokio::time::Instant::now();
        let mut ready = false;
        let mut sequence: Option<u64> = None;
        let mut session_id: Option<String> = None;
        let mut delivered: Option<String> = None;

        loop {
            tokio::select! {
                message = stream.next() => {
                    let Some(Ok(message)) = message else { break };
                    match message {
                        Message::Text(text) => {
                            let Ok(payload) = serde_json::from_str::<Value>(&text) else { continue };
                            if let Some(seq) = payload.get("s").and_then(Value::as_u64) {
                                sequence = Some(seq);
                            }
                            let op = payload.get("op").and_then(Value::as_u64).unwrap_or(99);
                            match op {
                                0 => {
                                    let event = payload.get("t").and_then(Value::as_str).unwrap_or("");
                                    if event == "READY" {
                                        if let Some(data) = payload.get("d") {
                                            session_id = data.get("session_id").and_then(Value::as_str).map(str::to_string);
                                            resume_gateway = data.get("resume_gateway_url").and_then(Value::as_str).map(|url| format!("{url}/?v=9&encoding=json"));
                                        }
                                        ready = true;
                                        last_ack = tokio::time::Instant::now();
                                        set_status(&app, "ready", None).await;
                                        if let Some(presence) = &last_presence {
                                            delivered = deliver(&mut sink, presence, delivered.clone()).await;
                                        }
                                    } else if event == "RESUMED" {
                                        ready = true;
                                        last_ack = tokio::time::Instant::now();
                                        set_status(&app, "ready", None).await;
                                        if let Some(presence) = &last_presence {
                                            delivered = deliver(&mut sink, presence, delivered.clone()).await;
                                        }
                                    }
                                }
                                1 => {
                                    let _ = sink.send(Message::Text(sequence.map(|s| json!({"op": 1, "d": s})).unwrap_or(json!({"op": 1, "d": Value::Null})).to_string().into())).await;
                                }
                                10 => {
                                    if let Some(interval) = payload.pointer("/d/heartbeat_interval").and_then(Value::as_u64) {
                                        heartbeat_interval = Duration::from_millis(interval);
                                    }
                                    if sequence.is_some() && session_id.is_some() {
                                        let payload = json!({"op": 6, "d": {"token": token, "session_id": session_id, "seq": sequence}});
                                        let _ = sink.send(Message::Text(payload.to_string().into())).await;
                                    } else {
                                        identify(&mut sink, &token).await;
                                    }
                                    next_beat = tokio::time::Instant::now() + heartbeat_interval.mul_f64(0.75);
                                }
                                11 => {
                                    awaiting_ack = false;
                                    last_ack = tokio::time::Instant::now();
                                }
                                7 => break,
                                9 => {
                                    session_id = None;
                                    sequence = None;
                                    tokio::time::sleep(Duration::from_millis(150)).await;
                                    identify(&mut sink, &token).await;
                                }
                                _ => {}
                            }
                        }
                        Message::Close(frame) => {
                            // 4004: authentication failed. Retrying with the same
                            // token never helps.
                            if frame
                                .as_ref()
                                .map(|frame| u16::from(frame.code) == 4004)
                                .unwrap_or(false)
                            {
                                closing = true;
                                set_status(
                                    &app,
                                    "error",
                                    Some("Discord refused the token. Connect the account again.".into()),
                                )
                                .await;
                            }
                            break;
                        }
                        Message::Ping(bytes) => { let _ = sink.send(Message::Pong(bytes)).await; }
                        _ => {}
                    }
                }
                _ = tokio::time::sleep_until(next_beat) => {
                    if !ready {
                        next_beat = tokio::time::Instant::now() + Duration::from_secs(3600 * 24);
                        continue;
                    }
                    if awaiting_ack || last_ack.elapsed() > heartbeat_interval + Duration::from_millis(STALE_GRACE_MS) {
                        log::info!("BitChord: Discord gateway dropped (heartbeat went unacknowledged)");
                        break;
                    }
                    awaiting_ack = true;
                    let payload = json!({"op": 1, "d": sequence});
                    let _ = sink.send(Message::Text(payload.to_string().into())).await;
                    next_beat = tokio::time::Instant::now() + heartbeat_interval;
                }
                command = rx.recv() => {
                    match command {
                        Some(Command::Presence(presence)) => {
                            last_presence = Some(presence.clone());
                            if ready {
                                delivered = deliver(&mut sink, &presence, delivered.clone()).await;
                            }
                        }
                        Some(Command::Clear) => {
                            let presence = json!({"activities": [], "afk": true, "since": 0, "status": "online"});
                            last_presence = Some(presence.clone());
                            if ready {
                                delivered = deliver(&mut sink, &presence, delivered.clone()).await;
                            }
                        }
                        Some(Command::Close) | None => {
                            closing = true;
                            break;
                        }
                    }
                }
            }
        }
        let _ = sink.close().await;
        if !ready {
            resume_gateway = None;
        }
        if closing {
            break 'outer;
        }
        set_status(&app, "connecting", None).await;
        tokio::time::sleep(backoff).await;
        backoff = Duration::from_millis((backoff.as_millis() as u64 * 2).min(MAX_RECONNECT_MS));
    }
    let keep_error = app
        .state::<AppState>()
        .discord
        .inner
        .lock()
        .await
        .status
        == "error";
    if !keep_error {
        set_status(&app, "off", None).await;
    }
    let state = app.state::<AppState>();
    let mut inner = state.discord.inner.lock().await;
    inner.supervisor = None;
    inner.last_presence = None;
}

async fn identify(sink: &mut futures_util::stream::SplitSink<tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>, Message>, token: &str) {
    let payload = json!({
        "op": 2,
        "d": {
            "token": token,
            "capabilities": 16381,
            "properties": { "os": os_name(), "browser": "Chrome", "device": "" },
            "presence": { "status": "online", "since": 0, "activities": [], "afk": false },
            "compress": false,
            "client_state": {
                "guild_versions": {},
                "highest_last_message_id": "0",
                "read_state_version": 0,
                "user_guild_settings_version": -1,
                "user_settings_version": -1,
                "private_channels_version": "0",
                "api_code_version": 0
            }
        }
    });
    let _ = sink.send(Message::Text(payload.to_string().into())).await;
}

type SplitSink = futures_util::stream::SplitSink<
    tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>,
    Message,
>;

async fn deliver(sink: &mut SplitSink, presence: &Value, delivered: Option<String>) -> Option<String> {
    let json = presence.to_string();
    if delivered.as_deref() == Some(json.as_str()) {
        return delivered;
    }
    let payload = json!({ "op": 3, "d": presence });
    if sink.send(Message::Text(payload.to_string().into())).await.is_ok() {
        Some(json)
    } else {
        None
    }
}

// ---- What the bridge serves -------------------------------------------------------

pub async fn state(app: &AppHandle) -> Value {
    let held = account(app);
    let (gateway, problem) = app
        .state::<AppState>()
        .discord
        .inner
        .lock()
        .await
        .clone_inner();
    json!({
        "available": true,
        "connected": held.is_some(),
        "enabled": enabled(app),
        "user": held.as_ref().map(|account| account.user.clone()),
        "gateway": gateway,
        "problem": problem
    })
}

impl Inner {
    fn clone_inner(&self) -> (&'static str, Option<String>) {
        (self.status, self.problem.clone())
    }
}

/// Opens discord.com in a window and waits for the token it reads there.
pub async fn connect(app: &AppHandle) -> BridgeResult<Value> {
    open_discord_window(app).await?;
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        match crate::proxy::wait_for_callback(&app, "discord", Duration::from_secs(120)).await {
            Some(value) => {
                let Some(token) = value.get("token").and_then(Value::as_str) else {
                    return;
                };
                let token = token.to_string();
                // The extension kept asking within its window; a single network
                // hiccup shouldn't lose the sign-in.
                let mut user = None;
                for attempt in 0..3 {
                    match user_info(&app, &token).await {
                        Ok(found) => {
                            user = Some(found);
                            break;
                        }
                        Err(error) => {
                            if attempt == 2 {
                                log::warn!("BitChord: Discord account check failed: {error}");
                            } else {
                                tokio::time::sleep(Duration::from_secs(2)).await;
                            }
                        }
                    }
                }
                let Some(user) = user else {
                    return;
                };
                let state = app.state::<AppState>();
                state.storage.set_one(
                    ACCOUNT_KEY,
                    json!({ "token": token, "user": user }),
                );
                state.storage.set_one(ENABLED_KEY, json!(true));
                {
                    let mut inner = state.discord.inner.lock().await;
                    inner.problem = None;
                }
                close_discord_window(&app);
                announce(&app).await;
            }
            None => log::warn!("BitChord: no Discord session turned up"),
        }
    });
    Ok(json!({}))
}

pub async fn disconnect(app: &AppHandle) -> BridgeResult<Value> {
    let _ = send_command(app, Command::Close).await;
    {
        let state = app.state::<AppState>();
        state.storage.remove(&[ACCOUNT_KEY]);
        state.discord.artwork.lock().ok().map(|mut cache| cache.clear());
        let mut inner = state.discord.inner.lock().await;
        inner.status = "off";
        inner.problem = None;
        inner.last_presence = None;
        inner.supervisor = None;
    }
    announce(app).await;
    Ok(state(app).await)
}

pub async fn set_enabled(app: &AppHandle, on: bool) -> BridgeResult<Value> {
    app.state::<AppState>()
        .storage
        .set_one(ENABLED_KEY, json!(on));
    if !on {
        let _ = send_command(app, Command::Close).await;
        let state = app.state::<AppState>();
        let mut inner = state.discord.inner.lock().await;
        inner.supervisor = None;
        inner.last_presence = None;
    }
    announce(app).await;
    Ok(state(app).await)
}

/// The page reports what's playing; `None` takes the card down but leaves the
/// socket up for a while.
pub async fn set_presence(
    app: &AppHandle,
    track: Option<DiscordNowPlaying>,
    options: DiscordPresenceOptions,
) -> BridgeResult<Value> {
    let Some(account) = account(app) else {
        return Ok(json!({}));
    };
    if !enabled(app) {
        return Ok(json!({}));
    }
    let Some(track) = track else {
        let _ = send_command(app, Command::Clear).await;
        let generation = app
            .state::<AppState>()
            .discord
            .inner
            .lock()
            .await
            .generation;
        let app = app.clone();
        tauri::async_runtime::spawn(async move {
            tokio::time::sleep(Duration::from_millis(IDLE_CLOSE_MS)).await;
            let state = app.state::<AppState>();
            let still = state
                .discord
                .inner
                .try_lock()
                .map(|inner| inner.generation == generation)
                .unwrap_or(false);
            if still {
                let _ = send_command(&app, Command::Close).await;
            }
        });
        return Ok(json!({}));
    };
    ensure_supervisor(app, &account.token).await;
    app.state::<AppState>()
        .discord
        .inner
        .lock()
        .await
        .generation += 1;
    let presence = build_presence(app, &account.token, &track, &options).await;
    let _ = send_command(app, Command::Presence(presence)).await;
    Ok(json!({}))
}

/// Every BitChord page has gone: nobody is playing, so the card comes down.
pub async fn all_pages_closed(app: &AppHandle) {
    let _ = send_command(app, Command::Clear).await;
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(Duration::from_secs(2)).await;
        let _ = send_command(&app, Command::Close).await;
    });
}

// ---- The discord.com window -------------------------------------------------------

fn discord_window_label() -> &'static str {
    "discord-sign-in"
}

async fn open_discord_window(app: &AppHandle) -> BridgeResult<()> {
    let callback = app.state::<AppState>().proxy.callback_url();
    let script = format!(
        r#"(function() {{
  var CALLBACK = {callback:?};
  function readToken() {{
    try {{
      var frame = document.createElement('iframe');
      frame.style.display = 'none';
      document.body.appendChild(frame);
      var raw = frame.contentWindow.localStorage.getItem('token');
      frame.remove();
      return raw ? raw.slice(1, -1) : '';
    }} catch (e) {{ return ''; }}
  }}
  function deliver(token) {{
    // Two channels, because a page on https://discord.com can't always POST
    // to the loopback server: the title is read by the window's own
    // on_document_title_changed handler, and the fetch is sent no-cors with
    // a simple content type, so no CORS preflight can refuse it.
    try {{ document.title = 'BC:' + token; }} catch (e) {{}}
    try {{
      fetch(CALLBACK, {{
        method: 'POST',
        mode: 'no-cors',
        headers: {{ 'Content-Type': 'text/plain' }},
        body: JSON.stringify({{ kind: 'discord', value: {{ token: token }} }})
      }}).catch(function () {{}});
    }} catch (e) {{}}
  }}
  function poll() {{
    var token = readToken();
    if (token) {{
      deliver(token);
      return;
    }}
    setTimeout(poll, 1000);
  }}
  if (document.readyState === 'loading') {{
    document.addEventListener('DOMContentLoaded', function() {{ setTimeout(poll, 500); }});
  }} else {{
    setTimeout(poll, 500);
  }}
}})();"#
    );

    if let Some(window) = app.get_webview_window(discord_window_label()) {
        let _ = window.set_focus();
        let _ = window.eval(&script);
        return Ok(());
    }
    let app_for_title = app.clone();
    let window = tauri::WebviewWindowBuilder::new(
        app,
        discord_window_label(),
        tauri::WebviewUrl::External("https://discord.com/app".parse().map_err(|_| {
            BridgeError::internal("discord.com is not a valid URL")
        })?),
    )
    .title("BitChord")
    .inner_size(1100.0, 760.0)
    .initialization_script(&script)
    .on_document_title_changed(move |window, title| {
        if let Some(token) = title.strip_prefix("BC:") {
            let state = app_for_title.state::<AppState>();
            let _ = state.proxy_callbacks.send(crate::proxy::Callback {
                kind: "discord".into(),
                value: json!({ "token": token }),
            });
            let _ = window.set_title("BitChord");
        }
    })
    .build()
    .map_err(|error| BridgeError::internal(format!("couldn't open Discord: {error}")))?;
    let _ = window.show();
    Ok(())
}

pub fn close_discord_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window(discord_window_label()) {
        let _ = window.close();
    }
}
