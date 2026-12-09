//! The bridge's method table, apart from how messages arrive. The extension's
//! background serves it over runtime messaging; the desktop app serves the same
//! table over Tauri commands, with its own services underneath.
//!
//! Ported from `web/extension/lib/dispatch.ts`.

use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager};

use crate::error::BridgeError;
use crate::services::{addons, discord, lyrics, spotify, yt_auth, yt_fetch};
use crate::state::AppState;

pub const BRIDGE_PROTOCOL: u8 = 1;
pub const BRIDGE_CHANNEL: &str = "bitchord-bridge";
/// The extension's version, as `ping` reports it.
pub const BRIDGE_VERSION: &str = "0.4.4";

pub fn ok_response(id: &str, result: Value) -> Value {
    json!({
        "channel": BRIDGE_CHANNEL,
        "protocol": BRIDGE_PROTOCOL,
        "direction": "to-page",
        "id": id,
        "ok": true,
        "result": result
    })
}

pub fn error_response(id: &str, code: &str, message: &str) -> Value {
    json!({
        "channel": BRIDGE_CHANNEL,
        "protocol": BRIDGE_PROTOCOL,
        "direction": "to-page",
        "id": id,
        "ok": false,
        "error": { "code": code, "message": message }
    })
}

fn string(params: &Value, key: &str) -> Option<String> {
    params
        .get(key)
        .and_then(Value::as_str)
        .map(str::to_string)
}

fn bool(params: &Value, key: &str) -> bool {
    params.get(key).and_then(Value::as_bool).unwrap_or(false)
}

fn number(params: &Value, key: &str) -> i64 {
    params
        .get(key)
        .and_then(Value::as_i64)
        .unwrap_or_else(|| params.get(key).and_then(Value::as_f64).map(|n| n as i64).unwrap_or(0))
}

/// Validates the envelope and dispatches the method.
pub async fn dispatch(app: &AppHandle, request: Value) -> Value {
    let Some(id) = string(&request, "id") else {
        return Value::Null;
    };
    if request.get("channel").and_then(Value::as_str) != Some(BRIDGE_CHANNEL)
        || request.get("direction").and_then(Value::as_str) != Some("to-extension")
    {
        return Value::Null;
    }
    let Some(method) = string(&request, "method") else {
        return Value::Null;
    };
    let protocol = request
        .get("protocol")
        .and_then(Value::as_u64)
        .unwrap_or(0);
    if protocol != BRIDGE_PROTOCOL as u64 {
        return error_response(
            &id,
            "protocol",
            &format!(
                "The page speaks bridge protocol {protocol}; this app speaks {BRIDGE_PROTOCOL}. Update whichever is older."
            ),
        );
    }
    let params = request.get("params").cloned().unwrap_or(Value::Null);
    log::debug!("BitChord: bridge {method}");
    let result = handle(app, &method, &params).await;
    match result {
        Ok(value) => ok_response(&id, value),
        Err(error) => error_response(&id, error.code, &error.message),
    }
}

async fn handle(app: &AppHandle, method: &str, params: &Value) -> Result<Value, BridgeError> {
    match method {
        "ping" => Ok(json!({
            "version": BRIDGE_VERSION,
            "protocol": BRIDGE_PROTOCOL,
            "browser": "chromium",
            "capabilities": ["yt", "yt.auth", "yt.stats", "addon", "lyrics", "spotify", "discord"]
        })),
        "yt.fetch" => {
            let params: yt_fetch::YtFetchParams = serde_json::from_value(params.clone())
                .map_err(|error| BridgeError::internal(format!("yt.fetch params: {error}")))?;
            let response = yt_fetch::fetch(app, params).await?;
            serde_json::to_value(response).map_err(|error| BridgeError::internal(error.to_string()))
        }
        "yt.authState" => {
            let http = app.state::<AppState>().http.clone();
            let state = yt_auth::auth_state(app, &http, bool(params, "refresh")).await?;
            serde_json::to_value(state).map_err(|error| BridgeError::internal(error.to_string()))
        }
        "yt.selectChannel" => {
            let channel = string(params, "channelId")
                .ok_or_else(|| BridgeError::internal("yt.selectChannel needs a channelId"))?;
            let http = app.state::<AppState>().http.clone();
            let state = yt_auth::select_channel(app, &http, &channel).await?;
            let _ = app.emit(
                "bitchord-bridge:event",
                json!({ "event": "yt.authState", "data": state }),
            );
            serde_json::to_value(state).map_err(|error| BridgeError::internal(error.to_string()))
        }
        "yt.setConnected" => {
            let http = app.state::<AppState>().http.clone();
            let state = yt_auth::set_connected(app, &http, bool(params, "connected")).await?;
            let _ = app.emit(
                "bitchord-bridge:event",
                json!({ "event": "yt.authState", "data": state }),
            );
            serde_json::to_value(state).map_err(|error| BridgeError::internal(error.to_string()))
        }
        "lyrics.fetch" => {
            let url = string(params, "url")
                .ok_or_else(|| BridgeError::forbidden("lyrics.fetch needs a url"))?;
            let headers = params
                .get("headers")
                .and_then(Value::as_object)
                .map(|map| {
                    map.iter()
                        .filter_map(|(k, v)| v.as_str().map(|v| (k.clone(), v.to_string())))
                        .collect::<std::collections::HashMap<_, _>>()
                });
            let response = lyrics::fetch(
                app,
                &url,
                string(params, "method").as_deref(),
                headers.as_ref(),
                string(params, "body").as_deref(),
                string(params, "bodyEncoding").as_deref(),
            )
            .await?;
            serde_json::to_value(response).map_err(|error| BridgeError::internal(error.to_string()))
        }
        "lyrics.permissions" => {
            let origins: Vec<String> = params
                .get("origins")
                .and_then(Value::as_array)
                .map(|list| {
                    list.iter()
                        .filter_map(Value::as_str)
                        .map(str::to_string)
                        .collect()
                })
                .unwrap_or_default();
            Ok(lyrics::permissions(&origins))
        }
        "lyrics.requestPermissions" => Ok(json!({})),
        "spotify.authState" => {
            if bool(params, "refresh") {
                spotify::invalidate_session(app);
            }
            spotify::auth_state(app).await
        }
        // The page's Spotify connect toggle: the state it returns is also
        // pushed, as the extension's dispatcher did, so every listener hears it.
        "spotify.setConnected" => {
            let state = spotify::set_connected(app, bool(params, "connected")).await?;
            let _ = app.emit(
                "bitchord-bridge:event",
                json!({ "event": "spotify.authState", "data": state }),
            );
            Ok(state)
        }
        "spotify.signIn" => {
            // The agent window on accounts.spotify.com holds the session the
            // app reads from the shared webview store (bridge_call is async,
            // so the window is built off the main thread, as WebView2
            // requires).
            crate::platform::agent::open_signin(&app, crate::platform::agent::AgentKind::Spotify, None);
            Ok(json!({}))
        }
        "spotify.playlists" => spotify::playlists(app, number(params, "offset")).await,
        "spotify.tracks" => {
            let playlist = string(params, "playlistId")
                .ok_or_else(|| BridgeError::internal("spotify.tracks needs a playlistId"))?;
            spotify::tracks(app, &playlist, number(params, "offset")).await
        }
        "spotify.playlist" => {
            let playlist = string(params, "playlistId")
                .ok_or_else(|| BridgeError::internal("spotify.playlist needs a playlistId"))?;
            spotify::playlist_info(app, &playlist).await
        }
        "spotify.searchTracks" => {
            let query = string(params, "query")
                .ok_or_else(|| BridgeError::internal("spotify.searchTracks needs a query"))?;
            Ok(Value::Array(spotify::search_tracks(app, &query).await?))
        }
        "spotify.canvas" => {
            let track = string(params, "trackId")
                .ok_or_else(|| BridgeError::internal("spotify.canvas needs a trackId"))?;
            Ok(json!({ "url": spotify::canvas(app, &track).await? }))
        }
        "discord.state" => Ok(discord::state(app).await),
        "discord.connect" => discord::connect(app).await,
        "discord.disconnect" => discord::disconnect(app).await,
        "discord.setEnabled" => discord::set_enabled(app, bool(params, "enabled")).await,
        "discord.presence" => {
            let track: Option<discord::DiscordNowPlaying> = params
                .get("track")
                .filter(|value| !value.is_null())
                .map(|value| serde_json::from_value(value.clone()))
                .transpose()
                .map_err(|error| BridgeError::internal(format!("discord.presence track: {error}")))?;
            let options: discord::DiscordPresenceOptions = params
                .get("options")
                .map(|value| serde_json::from_value(value.clone()))
                .transpose()?
                .unwrap_or(discord::DiscordPresenceOptions {
                    activity_type: "listening".into(),
                    status: "online".into(),
                    use_details: false,
                    activity_name: String::new(),
                    button1_text: String::new(),
                    button1_visible: true,
                    button2_text: String::new(),
                    button2_visible: true,
                });
            discord::set_presence(app, track, options).await
        }
        "addon.fetch" | "addon.checkAuth" | "addon.loadSources" | "addon.saveSources" => {
            addons::handle(app, method, params.clone()).await
        }
        other => Err(BridgeError::unsupported(format!(
            "{other} isn't available in this version of the app."
        ))),
    }
}
