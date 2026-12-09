//! Addons on the desktop app (AddonClient.kt and AddonAuth.kt on Android).
//!
//! The page decides what to ask an addon; the requests themselves are made here,
//! because addons answer the Android app without CORS, credentials stay here,
//! and media hosts refuse an Origin (that part goes through the proxy).

use std::collections::HashMap;
use std::path::PathBuf;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use base64::Engine;
use http::header::{HeaderMap, HeaderValue};
use p256::ecdsa::{signature::Signer, Signature, SigningKey};
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tauri::{AppHandle, Manager};

use crate::error::{BridgeError, BridgeResult};
use crate::services::http::decode_body;
use crate::state::AppState;

const TOKEN_HEADER: &str = "X-BitChord-Token";
const PROOF_HEADER: &str = "X-BitChord-Proof";
const PROOF_CONTEXT: &str = "bitchord-addon-proof/v1";
const DESKTOP_CONTEXT: &str = "bitchord-desktop-attest/v1";

/// Refreshed this long before expiry, so a request never carries a token about
/// to lapse.
const REFRESH_BEFORE_MS: f64 = 5.0 * 60_000.0;
/// One proof covers a burst of requests to the same host; addons accept one for
/// 120 s.
const PROOF_REUSE_MS: f64 = 30_000.0;
/// After the service says no. Asking sooner gets the same answer.
const REFUSED_BACKOFF_MS: f64 = 15.0 * 60_000.0;
/// After a network failure or a busy service.
const TRANSIENT_BACKOFF_MS: f64 = 30_000.0;

const STORE_FILE: &str = "bitchord-addons.json";
const KEYCHAIN_SERVICE: &str = "BitChord";

fn auth_url() -> String {
    std::env::var("BITCHORD_ADDON_AUTH_URL")
        .ok()
        .or_else(|| option_env!("BITCHORD_ADDON_AUTH_URL").map(str::to_string))
        .unwrap_or_default()
        .trim()
        .trim_end_matches('/')
        .to_string()
}

fn now_ms() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64() * 1000.0)
        .unwrap_or(0.0)
}

fn b64url(bytes: &[u8]) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes)
}

fn sha256(text: &str) -> Vec<u8> {
    Sha256::digest(text.as_bytes()).to_vec()
}

// ---- What's kept on disk ------------------------------------------------------------

/// A string encrypted with the OS keychain when it has one (DPAPI, Keychain,
/// libsecret), else as is.
#[derive(Debug, Clone, Serialize, Deserialize)]
struct Sealed {
    sealed: bool,
    data: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct StoredSession {
    token: String,
    #[serde(default)]
    expires_at: f64,
    key: Sealed,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Stored {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    sources: Option<Sealed>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session: Option<StoredSession>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    clock_offset: Option<f64>,
}

fn keychain_entry(name: &str) -> Option<keyring::Entry> {
    keyring::Entry::new(KEYCHAIN_SERVICE, name).ok()
}

fn seal(text: &str, name: &str) -> Sealed {
    if let Some(entry) = keychain_entry(name) {
        if entry.set_password(text).is_ok() {
            return Sealed {
                sealed: true,
                data: "keyring".into(),
            };
        }
    }
    Sealed {
        sealed: false,
        data: text.to_string(),
    }
}

fn unseal(value: &Option<Sealed>, name: &str) -> Option<String> {
    let value = value.as_ref()?;
    if value.sealed {
        if value.data != "keyring" {
            // Encrypted by the Electron build with a different key: unreadable.
            return None;
        }
        return keychain_entry(name).and_then(|entry| entry.get_password().ok());
    }
    Some(value.data.clone())
}

fn store_path() -> PathBuf {
    crate::paths::user_data_file(STORE_FILE)
}

fn read_store() -> Stored {
    crate::storage::read_json(&store_path())
        .and_then(|value| serde_json::from_value(value).ok())
        .unwrap_or_default()
}

fn write_store(stored: &Stored) {
    crate::storage::write_json(&store_path(), &serde_json::to_value(stored).unwrap_or(Value::Null));
}

// ---- Addon auth --------------------------------------------------------------------

#[derive(Clone)]
struct Session {
    token: String,
    expires_at_ms: f64,
    key: SigningKey,
    token_hash: String,
}

#[derive(Debug, Clone)]
struct Refusal {
    message: String,
    until_ms: f64,
    transient: bool,
}

#[derive(Default)]
pub struct AddonState {
    session: std::sync::Mutex<Option<Session>>,
    refusal: std::sync::Mutex<Option<Refusal>>,
    clock_offset_ms: std::sync::Mutex<f64>,
    attesting: tokio::sync::Mutex<()>,
    proofs: std::sync::Mutex<HashMap<String, (f64, String)>>,
}

impl AddonState {
    pub fn restore(&self) {
        let stored = read_store();
        *self.clock_offset_ms.lock().expect("addon clock") = stored.clock_offset.unwrap_or(0.0);
        let Some(saved) = stored.session else {
            return;
        };
        if saved.expires_at <= now_ms() {
            return;
        }
        let Some(key_text) = unseal(&Some(saved.key), "addon-session-key") else {
            return;
        };
        let Some(key_bytes) = base64::engine::general_purpose::URL_SAFE_NO_PAD
            .decode(key_text.as_bytes())
            .ok()
        else {
            return;
        };
        let Ok(key) = SigningKey::from_slice(&key_bytes) else {
            return;
        };
        *self.session.lock().expect("addon session") = Some(Session {
            token: saved.token.clone(),
            expires_at_ms: saved.expires_at,
            key,
            token_hash: b64url(&sha256(&saved.token)),
        });
    }

    fn usable(&self, rejected: Option<&str>) -> Option<Session> {
        let session = self.session.lock().expect("addon session").clone()?;
        if Some(session.token.as_str()) == rejected {
            return None;
        }
        (session.expires_at_ms - REFRESH_BEFORE_MS > now_ms()).then_some(session)
    }

    fn standing_refusal(&self) -> Option<Refusal> {
        let refusal = self.refusal.lock().expect("addon refusal").clone()?;
        (refusal.until_ms > now_ms()).then_some(refusal)
    }

    fn raise(&self, refusal: Refusal) -> BridgeError {
        BridgeError::new(
            if refusal.transient {
                "network"
            } else {
                "unauthenticated"
            },
            refusal.message,
        )
    }
}

fn usable_session(state: &AddonState, rejected: Option<&str>) -> Option<Session> {
    state.usable(rejected)
}

async fn service(app: &AppHandle, path: &str, body: Option<Value>) -> BridgeResult<Value> {
    let url = auth_url();
    if url.is_empty() {
        return Err(BridgeError::new(
            "unauthenticated",
            "This build of BitChord has no addon verification service configured",
        ));
    }
    let http = app.state::<AppState>().http.clone();
    let mut headers = HeaderMap::new();
    headers.insert("accept", HeaderValue::from_static("application/json"));
    if body.is_some() {
        headers.insert("content-type", HeaderValue::from_static("application/json"));
    }
    let method = if body.is_some() {
        reqwest::Method::POST
    } else {
        reqwest::Method::GET
    };
    let bytes = body.map(|value| value.to_string().into_bytes());
    let url = format!("{url}{path}");
    let request = http.request(method, &url, &headers, bytes);
    let response = crate::services::http::send_with_timeout(request, Duration::from_secs(20)).await?;
    let status = response.status().as_u16();
    let text = response
        .text()
        .await
        .map_err(BridgeError::from)?;
    if (200..300).contains(&status) {
        return serde_json::from_str(&text).map_err(|error| {
            BridgeError::internal(format!("the auth service answered with invalid JSON: {error}"))
        });
    }
    if status == 429 || status >= 500 {
        return Err(BridgeError::network(format!(
            "auth service HTTP {status}"
        )));
    }
    let mut error: HashMap<String, String> = HashMap::new();
    if let Ok(value) = serde_json::from_str::<Value>(&text) {
        if let Some(message) = value.get("message").and_then(Value::as_str) {
            error.insert("message".into(), message.to_string());
        }
        if let Some(code) = value.get("error").and_then(Value::as_str) {
            error.insert("error".into(), code.to_string());
        }
    }
    if status == 404 {
        return Err(BridgeError::new(
            "unauthenticated",
            "BitChord's addon verification service doesn't support the desktop app yet",
        ));
    }
    // An outdated app is worth asking about again soon: a refusal would lock
    // the user out for fifteen minutes after an update lands (addons.ts).
    if error.get("error").map(String::as_str) == Some("outdated_app") {
        let message = error
            .get("message")
            .map(String::as_str)
            .unwrap_or("This BitChord is too old for the addon verification service");
        return Err(BridgeError::new(
            "outdated_app",
            format!("BitChord couldn't verify this computer: {message}"),
        ));
    }
    let message = error
        .get("message")
        .cloned()
        .unwrap_or_else(|| format!("HTTP {status}"));
    Err(BridgeError::new(
        "unauthenticated",
        format!("BitChord couldn't verify this computer: {message}"),
    ))
}

async fn attest(app: &AppHandle, state: &AddonState) -> BridgeResult<Session> {
    let started = now_ms();
    let challenge = service(app, "/v1/challenge", None).await?;
    let challenge_text = challenge
        .get("challenge")
        .and_then(Value::as_str)
        .ok_or_else(|| BridgeError::internal("the auth service sent no challenge"))?
        .to_string();
    let server_time = challenge
        .get("serverTime")
        .and_then(Value::as_f64)
        .unwrap_or_else(now_ms);
    *state.clock_offset_ms.lock().expect("addon clock") =
        server_time - (started + now_ms()) / 2.0;

    let key = SigningKey::random(&mut OsRng);
    let public = key.verifying_key().to_encoded_point(false);
    let bytes = public.as_bytes();
    let x = bytes.get(1..33).unwrap_or(&[]);
    let y = bytes.get(33..65).unwrap_or(&[]);
    let message = format!("{DESKTOP_CONTEXT}\n{challenge_text}");
    let signature: Signature = key.sign(message.as_bytes());
    let signature_bytes = signature.to_bytes();

    let answer = service(
        app,
        "/v1/attest-desktop",
        Some(json!({
            "challenge": challenge_text,
            "publicKey": { "kty": "EC", "crv": "P-256", "x": b64url(x), "y": b64url(y) },
            "signature": b64url(signature_bytes.as_slice()),
            "platform": crate::platform::process_platform(),
            "version": app.package_info().version.to_string()
        })),
    )
    .await?;
    let token = answer
        .get("token")
        .and_then(Value::as_str)
        .ok_or_else(|| BridgeError::internal("the auth service sent no token"))?
        .to_string();
    let expires_at = answer
        .get("expiresAt")
        .and_then(Value::as_f64)
        .unwrap_or_else(|| now_ms() + 3_600_000.0);
    log::info!("BitChord: addon auth: verified until {expires_at} ms");
    Ok(Session {
        token_hash: b64url(&sha256(&token)),
        token,
        expires_at_ms: expires_at,
        key,
    })
}

async fn current_session(app: &AppHandle, rejected: Option<&str>) -> BridgeResult<Session> {
    let state = app.state::<AppState>();
    if let Some(session) = usable_session(&state.addons, rejected) {
        return Ok(session);
    }
    let _attesting = state.addons.attesting.lock().await;
    if let Some(session) = usable_session(&state.addons, rejected) {
        return Ok(session);
    }
    if let Some(refusal) = state.addons.standing_refusal() {
        return Err(state.addons.raise(refusal));
    }
    let fresh = match attest(app, &state.addons).await {
        Ok(session) => session,
        Err(error) => {
            // An outdated app is a short wait, not a refusal: the update is
            // the fix, and asking again in fifteen minutes helps nobody.
            let transient = error.code == "network" || error.code == "outdated_app";
            let refusal = Refusal {
                message: error.message.clone(),
                until_ms: now_ms()
                    + if transient {
                        TRANSIENT_BACKOFF_MS
                    } else {
                        REFUSED_BACKOFF_MS
                    },
                transient,
            };
            *state.addons.refusal.lock().expect("addon refusal") = Some(refusal.clone());
            return Err(state.addons.raise(refusal));
        }
    };
    *state.addons.refusal.lock().expect("addon refusal") = None;
    state.addons.proofs.lock().expect("addon proofs").clear();
    let stored = Stored {
        sources: read_store().sources,
        session: Some(StoredSession {
            token: fresh.token.clone(),
            expires_at: fresh.expires_at_ms,
            key: seal(
                &b64url(&fresh.key.to_bytes()),
                "addon-session-key",
            ),
        }),
        clock_offset: Some(*state.addons.clock_offset_ms.lock().expect("addon clock")),
    };
    write_store(&stored);
    *state.addons.session.lock().expect("addon session") = Some(fresh.clone());
    Ok(fresh)
}

/// Lowercase, no port, no brackets, no trailing dot: what the addon-side
/// verifiers compare.
fn normalize_host(host: &str) -> String {
    host.trim()
        .to_ascii_lowercase()
        .replace(['[', ']'], "")
        .trim_end_matches('.')
        .to_string()
}

fn proof(state: &AppState, session: &Session, host: &str) -> String {
    let cache_key = format!("{host}|{}", session.token_hash);
    let now = now_ms();
    if let Some((made_at, header)) = state
        .addons
        .proofs
        .lock()
        .expect("addon proofs")
        .get(&cache_key)
        .cloned()
    {
        if now - made_at < PROOF_REUSE_MS {
            return header;
        }
    }
    let timestamp = (now + *state.addons.clock_offset_ms.lock().expect("addon clock")).round() as i64;
    let message = format!(
        "{PROOF_CONTEXT}\n{host}\n{timestamp}\n{}",
        session.token_hash
    );
    let signature: Signature = session.key.sign(message.as_bytes());
    let header = format!("v1.{timestamp}.{}", b64url(signature.to_bytes().as_slice()));
    let mut proofs = state.addons.proofs.lock().expect("addon proofs");
    if proofs.len() > 64 {
        proofs.clear();
    }
    proofs.insert(cache_key, (now, header.clone()));
    header
}

async fn auth_headers(app: &AppHandle, url: &url::Url, rejected: Option<&str>) -> BridgeResult<HeaderMap> {
    let loopback = matches!(url.host_str(), Some("localhost") | Some("127.0.0.1") | Some("[::1]") | Some("::1"));
    if url.scheme() != "https" && !loopback {
        return Err(BridgeError::unauthenticated(
            "This addon asks for BitChord verification but isn't using HTTPS",
        ));
    }
    let state = app.state::<AppState>();
    let session = current_session(app, rejected).await?;
    let host = normalize_host(url.host_str().unwrap_or_default());
    let mut headers = HeaderMap::new();
    if let Ok(value) = HeaderValue::from_str(&session.token) {
        headers.insert(TOKEN_HEADER, value);
    }
    if let Ok(value) = HeaderValue::from_str(&proof(&state, &session, &host)) {
        headers.insert(PROOF_HEADER, value);
    }
    Ok(headers)
}

fn rejection_message(code: Option<&str>) -> String {
    match code {
        Some("stale_proof") => {
            "This addon rejected the request because its clock, or this computer's, is wrong"
                .to_string()
        }
        Some("unavailable") => "This addon couldn't check BitChord's verification right now".to_string(),
        Some(code) => format!("This addon didn't accept BitChord's verification ({code})"),
        None => "This addon didn't accept BitChord's verification".to_string(),
    }
}

fn auth_state(app: &AppHandle) -> Value {
    let state = app.state::<AppState>();
    let held = state.addons.usable(None);
    let problem = state
        .addons
        .standing_refusal()
        .map(|refusal| refusal.message);
    json!({
        "verified": held.is_some(),
        "expiresAt": held.as_ref().map(|session| session.expires_at_ms),
        "problem": problem
    })
}

// ---- Addon requests --------------------------------------------------------------

fn user_agent(app: &AppHandle) -> String {
    format!(
        "BitChord/v{} (desktop; {})",
        app.package_info().version,
        crate::platform::process_platform()
    )
}

async fn addon_fetch(
    app: &AppHandle,
    params: &Value,
) -> BridgeResult<Value> {
    let url_text = params
        .get("url")
        .and_then(Value::as_str)
        .ok_or_else(|| BridgeError::forbidden("That is not a usable address"))?;
    let url = url::Url::parse(url_text)
        .map_err(|_| BridgeError::forbidden("That is not a usable address"))?;
    if !matches!(url.scheme(), "http" | "https") {
        return Err(BridgeError::forbidden("Addons are reached over HTTP(S)"));
    }
    let method = params
        .get("method")
        .and_then(Value::as_str)
        .unwrap_or("GET")
        .to_string();
    let mut auth = params
        .get("auth")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let mut auth_retries = 0;
    let mut rejected: Option<String> = None;
    let http = app.state::<AppState>().http.clone();

    loop {
        let mut headers = HeaderMap::new();
        headers.insert("accept", HeaderValue::from_static("application/json"));
        if let Ok(value) = HeaderValue::from_str(&user_agent(app)) {
            headers.insert("user-agent", value);
        }
        if let Some(source) = params.get("headers").and_then(Value::as_object) {
            for (name, value) in source {
                if let Some(value) = value.as_str() {
                    if let (Ok(name), Ok(value)) = (
                        http::header::HeaderName::from_bytes(name.as_bytes()),
                        HeaderValue::from_str(value),
                    ) {
                        headers.insert(name.clone(), value.clone());
                    }
                }
            }
        }
        let mut sent_token: Option<String> = None;
        if auth {
            let auth_headers = auth_headers(app, &url, rejected.as_deref()).await?;
            for (name, value) in auth_headers.iter() {
                if name.as_str() == TOKEN_HEADER {
                    sent_token = value.to_str().ok().map(str::to_string);
                }
                headers.insert(name.clone(), value.clone());
            }
        }
        let body = params
            .get("body")
            .and_then(Value::as_str)
            .filter(|body| !body.is_empty())
            .map(|body| {
                decode_body(
                    body,
                    params
                        .get("bodyEncoding")
                        .and_then(Value::as_str)
                        .unwrap_or("text"),
                )
            });
        let request = http.request(
            reqwest::Method::from_bytes(method.as_bytes()).unwrap_or(reqwest::Method::GET),
            url_text,
            &headers,
            body,
        );
        let response = match crate::services::http::send_with_timeout(
            request,
            Duration::from_secs(45),
        )
        .await
        {
            Ok(response) => response,
            Err(error) => {
                return Err(BridgeError::network(format!(
                    "Couldn't reach the addon: {error}"
                )))
            }
        };
        let status = response.status().as_u16();
        let challenge = response
            .headers()
            .get("www-authenticate")
            .and_then(|value| value.to_str().ok())
            .map(str::to_string);
        if status == 401
            && challenge
                .as_deref()
                .map(|value| value.trim_start().starts_with("BitChord"))
                .unwrap_or(false)
        {
            let code = challenge
                .as_deref()
                .and_then(|value| {
                    regex::Regex::new("error=\"([^\"]*)\"")
                        .ok()
                        .and_then(|re| re.captures(value))
                        .and_then(|captures| captures.get(1))
                        .map(|m| m.as_str().to_string())
                });
            if auth_retries >= 2 {
                return Err(BridgeError::unauthenticated(rejection_message(
                    code.as_deref(),
                )));
            }
            if !auth {
                auth = true;
            } else if code.as_deref() == Some("expired") || code.as_deref() == Some("invalid_token") {
                rejected = sent_token;
            } else {
                return Err(BridgeError::unauthenticated(rejection_message(
                    code.as_deref(),
                )));
            }
            auth_retries += 1;
            continue;
        }
        let mut out_headers = HashMap::new();
        for (name, value) in response.headers().iter() {
            out_headers.insert(
                name.as_str().to_string(),
                value.to_str().unwrap_or_default().to_string(),
            );
        }
        let final_url = response.url().to_string();
        let body = response.text().await.map_err(BridgeError::from)?;
        return Ok(json!({
            "status": status,
            "headers": out_headers,
            "body": body,
            "bodyEncoding": "text",
            "url": final_url,
            "authed": auth
        }));
    }
}

// ---- The bridge's addon.* methods --------------------------------------------------

pub async fn handle(app: &AppHandle, method: &str, params: Value) -> BridgeResult<Value> {
    match method {
        "addon.fetch" => addon_fetch(app, &params).await,
        "addon.checkAuth" => {
            let url = params
                .get("url")
                .and_then(Value::as_str)
                .ok_or_else(|| BridgeError::forbidden("That is not a usable address"))?;
            let parsed = url::Url::parse(url)
                .map_err(|_| BridgeError::forbidden("That is not a usable address"))?;
            auth_headers(app, &parsed, None).await?;
            Ok(auth_state(app))
        }
        "addon.loadSources" => {
            let stored = read_store();
            let text = unseal(&stored.sources, "addon-sources");
            let sources = text
                .and_then(|text| serde_json::from_str::<Vec<Value>>(&text).ok());
            Ok(json!({ "sources": sources }))
        }
        "addon.saveSources" => {
            let Some(sources) = params.get("sources").and_then(Value::as_array) else {
                return Err(BridgeError::internal("sources must be a list"));
            };
            let text = Value::Array(sources.clone()).to_string();
            let stored = Stored {
                sources: Some(seal(&text, "addon-sources")),
                session: read_store().session,
                clock_offset: read_store().clock_offset,
            };
            write_store(&stored);
            Ok(json!({}))
        }
        _ => Err(BridgeError::unsupported(format!(
            "{method} isn't available in this version of the app."
        ))),
    }
}

/// Restores the last token, so a restart doesn't cost a fresh check-in.
pub fn restore(app: &AppHandle) {
    app.state::<AppState>().addons.restore();
}
