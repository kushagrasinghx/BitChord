//! YouTube Music sign-in: the user's own browser session, used from here and
//! nowhere else. The cookies stay in the webview's jar, the SAPISIDHASH is
//! computed here, and the page only ever learns names and pictures.
//!
//! Ported from `web/extension/lib/ytAuth.ts` (Innertube.kt and
//! DesktopYouTubeAuth.kt on Android).

use std::collections::HashSet;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use base64::Engine;
use http::header::{HeaderMap, HeaderValue};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use tauri::{AppHandle, Emitter, Manager};

use crate::error::{BridgeError, BridgeResult};
use crate::services::http::{cookie, cookie_header, header_map, Http};
use crate::state::AppState;

pub const MUSIC_ORIGIN: &str = "https://music.youtube.com";

/// The cookies the signature can be taken over, in the order Google's clients
/// prefer them.
const SIGNING_COOKIES: [&str; 3] = ["SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"];
/// Cookies whose arrival or departure means a sign-in or sign-out.
const SESSION_COOKIES: [&str; 6] = [
    "SAPISID",
    "__Secure-3PAPISID",
    "__Secure-1PAPISID",
    "SID",
    "__Secure-1PSID",
    "__Secure-3PSID",
];

/// Any recent WEB_REMIX version is accepted for the account endpoints.
const WEB_REMIX_VERSION: &str = "1.20251006.03.00";
/// How many `X-Goog-AuthUser` indices are tried. Google allows ten logins per
/// browser, and the live ones needn't be contiguous.
const MAX_LOGINS: usize = 10;
/// Accounts rarely change; a cookie change clears this at once anyway.
const ACCOUNTS_TTL: Duration = Duration::from_secs(10 * 60);

const PREFS_KEY: &str = "yt.prefs";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Prefs {
    #[serde(default = "default_true")]
    connected: bool,
    #[serde(default)]
    selected_channel_id: Option<String>,
}

fn default_true() -> bool {
    true
}

impl Default for Prefs {
    fn default() -> Self {
        Self {
            connected: true,
            selected_channel_id: None,
        }
    }
}

fn load_prefs(app: &AppHandle) -> Prefs {
    app.state::<AppState>()
        .storage
        .get_one(PREFS_KEY)
        .and_then(|value| serde_json::from_value(value).ok())
        .unwrap_or_default()
}

fn save_prefs(app: &AppHandle, change: Prefs) {
    app.state::<AppState>()
        .storage
        .set_one(PREFS_KEY, serde_json::to_value(change).unwrap_or(Value::Null));
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct YtChannel {
    pub id: String,
    pub name: String,
    pub handle: Option<String>,
    pub avatar_url: Option<String>,
    pub brand: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct StoredChannel {
    #[serde(flatten)]
    channel: YtChannel,
    auth_user: String,
    page_id: Option<String>,
    selected_on_web: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct StoredAccount {
    auth_user: String,
    name: String,
    email: Option<String>,
    avatar_url: Option<String>,
    channels: Vec<StoredChannel>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct YtAccount {
    pub auth_user: String,
    pub name: String,
    pub email: Option<String>,
    pub avatar_url: Option<String>,
    pub channels: Vec<YtChannel>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ActiveChannel {
    #[serde(flatten)]
    pub channel: YtChannel,
    pub auth_user: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct YtAuthState {
    pub browser_signed_in: bool,
    pub connected: bool,
    pub signed_in: bool,
    pub accounts: Vec<YtAccount>,
    pub active: Option<ActiveChannel>,
    pub problem: Option<String>,
}

#[derive(Debug, Clone)]
struct Identity {
    auth_user: String,
    page_id: Option<String>,
}

#[derive(Debug, Clone)]
struct Accounts {
    list: Vec<StoredAccount>,
    web_index: Option<String>,
}

#[derive(Debug, Clone)]
struct CachedAccounts {
    accounts: Accounts,
    at: Instant,
}

pub struct YtState {
    cache: tokio::sync::Mutex<Option<CachedAccounts>>,
    /// One account read at a time: a burst of requests waits for the same one.
    reading: tokio::sync::Mutex<()>,
    problem: std::sync::Mutex<Option<String>>,
}

impl Default for YtState {
    fn default() -> Self {
        Self {
            cache: tokio::sync::Mutex::new(None),
            reading: tokio::sync::Mutex::new(()),
            problem: std::sync::Mutex::new(None),
        }
    }
}

impl YtState {
    pub fn invalidate(&self) {
        self.cache.try_lock().map(|mut cache| *cache = None).ok();
    }
}

fn channel_id(auth_user: &str, page_id: Option<&str>) -> String {
    format!("{auth_user}:{}", page_id.unwrap_or("own"))
}

async fn signing_secret(app: &AppHandle) -> Option<String> {
    for name in SIGNING_COOKIES {
        if let Some(value) = cookie(app, &format!("{MUSIC_ORIGIN}/"), name).await {
            if !value.is_empty() {
                return Some(value);
            }
        }
    }
    None
}

/// `SAPISIDHASH <seconds>_<sha1(seconds + " " + secret + " " + origin)>`.
fn sapisid_hash(secret: &str, origin: &str) -> String {
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let mut hasher = Sha1::new();
    hasher.update(format!("{timestamp} {secret} {origin}"));
    let hex: String = hasher
        .finalize()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    format!("SAPISIDHASH {timestamp}_{hex}")
}

fn origin_of(url: &str) -> String {
    url::Url::parse(url)
        .map(|parsed| parsed.origin().ascii_serialization())
        .unwrap_or_else(|_| MUSIC_ORIGIN.to_string())
}

/// A request made as `identity`, signed for `sign_as` when that isn't the URL's
/// own origin. Cookies are read from the webview's jar and sent explicitly, as
/// the extension's `credentials: 'include'` did.
async fn signed_fetch(
    app: &AppHandle,
    http: &Http,
    url: &str,
    method: reqwest::Method,
    headers: HeaderMap,
    body: Option<Vec<u8>>,
    identity: &Identity,
    sign_as: Option<&str>,
) -> BridgeResult<reqwest::Response> {
    let Some(secret) = signing_secret(app).await else {
        return Err(BridgeError::unauthenticated(
            "The browser is not signed in to YouTube.",
        ));
    };
    let origin = sign_as.map(str::to_string).unwrap_or_else(|| origin_of(url));
    let mut headers = headers;
    if let Ok(value) = HeaderValue::from_str(&sapisid_hash(&secret, &origin)) {
        headers.insert("authorization", value);
    }
    if let Ok(value) = HeaderValue::from_str(&identity.auth_user) {
        headers.insert("x-goog-authuser", value);
    }
    if let Ok(value) = HeaderValue::from_str(&origin) {
        headers.insert("x-origin", value);
    }
    match &identity.page_id {
        Some(page_id) => {
            if let Ok(value) = HeaderValue::from_str(page_id) {
                headers.insert("x-goog-pageid", value);
            }
        }
        None => {
            headers.remove("x-goog-pageid");
        }
    }
    if let Some(cookie) = cookie_header(app, url).await {
        if let Ok(value) = HeaderValue::from_str(&cookie) {
            headers.insert("cookie", value);
        }
    }
    let request = http.request(method, url, &headers, body);
    let response = tokio::time::timeout(Duration::from_secs(30), request.send())
        .await
        .map_err(|_| BridgeError::network("YouTube didn't answer in time"))?
        .map_err(BridgeError::from)?;
    Ok(response)
}

async fn music_api(
    app: &AppHandle,
    http: &Http,
    endpoint: &str,
    identity: &Identity,
) -> BridgeResult<Value> {
    let body = json!({
        "context": {
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": WEB_REMIX_VERSION,
                "hl": "en",
                "gl": "US"
            },
            "user": {}
        }
    });
    let mut headers = HeaderMap::new();
    headers.insert("content-type", HeaderValue::from_static("application/json"));
    headers.insert("x-youtube-client-name", HeaderValue::from_static("67"));
    if let Ok(value) = HeaderValue::from_str(WEB_REMIX_VERSION) {
        headers.insert("x-youtube-client-version", value);
    }
    let url = format!("{MUSIC_ORIGIN}/youtubei/v1/{endpoint}?prettyPrint=false");
    let response = signed_fetch(
        app,
        http,
        &url,
        reqwest::Method::POST,
        headers,
        Some(body.to_string().into_bytes()),
        identity,
        None,
    )
    .await?;
    let status = response.status();
    let text = response.text().await.map_err(BridgeError::from)?;
    if !status.is_success() {
        return Err(BridgeError::internal(format!("HTTP {}", status.as_u16())));
    }
    serde_json::from_str(&text).map_err(|error| {
        BridgeError::internal(format!("YouTube answered with something other than JSON: {error}"))
    })
}

// ---- Reading the account renderers ----------------------------------------------

/// Every object stored under `key`, anywhere inside.
fn renderers(root: &Value, key: &str, out: &mut Vec<serde_json::Map<String, Value>>) {
    match root {
        Value::Array(items) => {
            for item in items {
                renderers(item, key, out);
            }
        }
        Value::Object(map) => {
            for (name, value) in map {
                if name == key {
                    if let Value::Object(inner) = value {
                        out.push(inner.clone());
                    }
                } else {
                    renderers(value, key, out);
                }
            }
        }
        _ => {}
    }
}

/// The first string under `key`, anywhere inside.
fn find_string(root: &Value, key: &str) -> Option<String> {
    match root {
        Value::Array(items) => items.iter().find_map(|item| find_string(item, key)),
        Value::Object(map) => {
            for (name, value) in map {
                if name == key {
                    if let Value::String(text) = value {
                        if !text.is_empty() {
                            return Some(text.clone());
                        }
                    }
                }
                if let Some(found) = find_string(value, key) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

/// A `runs` or `simpleText` field as plain text.
fn text(node: &Value) -> String {
    if let Some(runs) = node.get("runs").and_then(Value::as_array) {
        return runs
            .iter()
            .filter_map(|run| run.get("text").and_then(Value::as_str))
            .collect::<Vec<_>>()
            .join("");
    }
    node.get("simpleText")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string()
}

fn photo(item: &serde_json::Map<String, Value>) -> Option<String> {
    item.get("accountPhoto")?
        .get("thumbnails")?
        .as_array()?
        .last()?
        .get("url")?
        .as_str()
        .map(str::to_string)
}

fn parse_channels(root: &Value, auth_user: &str) -> Vec<StoredChannel> {
    let mut items = Vec::new();
    renderers(root, "accountItem", &mut items);
    let mut channels: Vec<StoredChannel> = Vec::new();
    for item in items {
        let name = text(item.get("accountName").unwrap_or(&Value::Null));
        if name.is_empty() {
            continue;
        }
        let page_id = find_string(&Value::Object(item.clone()), "pageId");
        let handle = {
            let byline = text(item.get("channelHandle").unwrap_or(&Value::Null));
            if !byline.is_empty() {
                Some(byline)
            } else {
                let account = text(item.get("accountByline").unwrap_or(&Value::Null));
                (!account.is_empty()).then_some(account)
            }
        };
        let id = channel_id(auth_user, page_id.as_deref());
        if channels.iter().any(|channel| channel.channel.id == id) {
            continue;
        }
        channels.push(StoredChannel {
            channel: YtChannel {
                id,
                name,
                handle,
                avatar_url: photo(&item),
                brand: page_id.is_some(),
            },
            auth_user: auth_user.to_string(),
            page_id,
            selected_on_web: item
                .get("isSelected")
                .and_then(Value::as_bool)
                .unwrap_or(false),
        });
    }
    channels
}

/// Why a response has no account in it, read from what Google says about the
/// session.
fn describe_empty(endpoint: &str, body: &Value) -> String {
    let services = body
        .pointer("/responseContext/serviceTrackingParams")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    for service in services {
        let Some(params) = service.get("params").and_then(Value::as_array) else {
            continue;
        };
        for param in params {
            if param.get("key").and_then(Value::as_str) == Some("logged_in")
                && param.get("value").and_then(Value::as_str) == Some("0")
            {
                return format!(
                    "{endpoint}: YouTube answered as if signed out (the session wasn't accepted)"
                );
            }
        }
    }
    let keys = match body {
        Value::Object(map) => map.keys().cloned().collect::<Vec<_>>().join(", "),
        other => other.to_string(),
    };
    format!("{endpoint}: no account in the answer ({keys})")
}

/// One login, or `None` with the reason when that index isn't signed in.
async fn read_login(
    app: &AppHandle,
    http: &Http,
    auth_user: String,
) -> (Option<StoredAccount>, Option<String>) {
    let identity = Identity {
        auth_user: auth_user.clone(),
        page_id: None,
    };
    let menu = match music_api(app, http, "account/account_menu", &identity).await {
        Ok(menu) => menu,
        Err(error) => {
            return (
                None,
                Some(format!("account_menu: {error}")),
            )
        }
    };
    let mut headers = Vec::new();
    renderers(&menu, "activeAccountHeaderRenderer", &mut headers);
    let Some(header) = headers.into_iter().next() else {
        return (
            None,
            Some(describe_empty("account_menu", &menu)),
        );
    };
    let header = Value::Object(header);

    let name = {
        let value = text(header.get("accountName").unwrap_or(&Value::Null));
        if value.is_empty() {
            "YouTube Music".to_string()
        } else {
            value
        }
    };
    let email = {
        let value = text(header.get("email").unwrap_or(&Value::Null));
        (!value.is_empty()).then_some(value)
    };
    let handle = {
        let value = text(header.get("channelHandle").unwrap_or(&Value::Null));
        (!value.is_empty()).then_some(value)
    };
    let avatar_url = header.as_object().and_then(|object| photo(object));

    let mut channels = Vec::new();
    if let Ok(list) = music_api(app, http, "account/accounts_list", &identity).await {
        channels = parse_channels(&list, &auth_user);
    }
    if channels.is_empty() {
        channels.push(StoredChannel {
            channel: YtChannel {
                id: channel_id(&auth_user, None),
                name: name.clone(),
                handle: handle.clone().or_else(|| email.clone()),
                avatar_url: avatar_url.clone(),
                brand: false,
            },
            auth_user: auth_user.to_string(),
            page_id: None,
            selected_on_web: true,
        });
    }
    (
        Some(StoredAccount {
            auth_user: auth_user.to_string(),
            name,
            email,
            avatar_url,
            channels,
        }),
        None,
    )
}

/// The login YouTube Music itself is using in this browser: its page's
/// `SESSION_INDEX` (ytcfg).
async fn web_session_index(app: &AppHandle, http: &Http) -> Option<String> {
    let mut headers = HeaderMap::new();
    headers.insert("accept", HeaderValue::from_static("text/html"));
    let identity = Identity {
        auth_user: "0".into(),
        page_id: None,
    };
    let response = signed_fetch(
        app,
        http,
        &format!("{MUSIC_ORIGIN}/"),
        reqwest::Method::GET,
        headers,
        None,
        &identity,
        None,
    )
    .await
    .ok()?;
    let html = response.text().await.ok()?;
    static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let re = RE.get_or_init(|| regex::Regex::new(r#""SESSION_INDEX":"?(\d+)"#).expect("regex"));
    re.captures(&html)
        .and_then(|captures| captures.get(1))
        .map(|m| m.as_str().to_string())
}

async fn read_accounts(app: &AppHandle, http: &Http, state: &YtState) -> Accounts {
    let mut futures = Vec::new();
    for index in 0..MAX_LOGINS {
        futures.push(read_login(app, http, index.to_string()));
    }
    let logins = futures_util::future::join_all(futures);
    let index = web_session_index(app, http);
    let (results, web_index) = tokio::join!(logins, index);

    let mut list: Vec<StoredAccount> = Vec::new();
    let mut seen = HashSet::new();
    for (account, _) in &results {
        let Some(account) = account.clone() else { continue };
        let key = account.email.clone().unwrap_or_else(|| {
            format!(
                "{}|{}",
                account.name,
                account
                    .channels
                    .iter()
                    .map(|c| c.channel.id.split(':').nth(1).unwrap_or(""))
                    .collect::<Vec<_>>()
                    .join(",")
            )
        });
        if seen.insert(key) {
            list.push(account);
        }
    }

    let mut problem = None;
    if list.is_empty() {
        let index = web_index
            .as_deref()
            .and_then(|value| value.parse::<usize>().ok())
            .unwrap_or(0);
        problem = Some(
            results
                .get(index)
                .and_then(|(_, why)| why.clone())
                .or_else(|| results.first().and_then(|(_, why)| why.clone()))
                .unwrap_or_else(|| "no signed-in Google account found".to_string()),
        );
        log::warn!(
            "BitChord: no YouTube account found: {}",
            problem.clone().unwrap_or_default()
        );
    }
    *state.problem.lock().expect("yt problem lock") = problem;

    Accounts { list, web_index }
}

fn choose_channel(accounts: &Accounts, selected_id: Option<&str>) -> Option<StoredChannel> {
    let all = accounts.list.iter().flat_map(|a| a.channels.iter());
    if let Some(selected) = selected_id {
        if let Some(found) = all.clone().find(|c| c.channel.id == selected) {
            return Some(found.clone());
        }
    }
    let web = accounts
        .list
        .iter()
        .find(|a| Some(&a.auth_user) == accounts.web_index.as_ref())
        .or_else(|| accounts.list.first())?;
    web.channels
        .iter()
        .find(|c| c.selected_on_web)
        .or_else(|| web.channels.first())
        .cloned()
}

fn public_channel(stored: &StoredChannel) -> YtChannel {
    stored.channel.clone()
}

async fn accounts(app: &AppHandle, http: &Http, state: &YtState, refresh: bool) -> Accounts {
    if !refresh {
        if let Some(cached) = state.cache.lock().await.as_ref() {
            if cached.at.elapsed() < ACCOUNTS_TTL {
                return cached.accounts.clone();
            }
        }
    }
    let _reading = state.reading.lock().await;
    if !refresh {
        if let Some(cached) = state.cache.lock().await.as_ref() {
            if cached.at.elapsed() < ACCOUNTS_TTL {
                return cached.accounts.clone();
            }
        }
    }
    let accounts = read_accounts(app, http, state).await;
    *state.cache.lock().await = Some(CachedAccounts {
        accounts: accounts.clone(),
        at: Instant::now(),
    });
    accounts
}

pub async fn auth_state(app: &AppHandle, http: &Http, refresh: bool) -> BridgeResult<YtAuthState> {
    let state = app.state::<AppState>();
    let prefs = load_prefs(app);
    let browser_signed_in = signing_secret(app).await.is_some();
    if !browser_signed_in || !prefs.connected {
        return Ok(YtAuthState {
            browser_signed_in,
            connected: prefs.connected,
            signed_in: false,
            accounts: Vec::new(),
            active: None,
            problem: None,
        });
    }
    let accounts = accounts(app, http, &state.yt, refresh).await;
    let active = choose_channel(&accounts, prefs.selected_channel_id.as_deref());
    let problem = if active.is_some() {
        None
    } else {
        state.yt.problem.lock().ok().and_then(|p| p.clone())
    };
    Ok(YtAuthState {
        browser_signed_in,
        connected: true,
        signed_in: active.is_some(),
        accounts: accounts
            .list
            .iter()
            .map(|account| YtAccount {
                auth_user: account.auth_user.clone(),
                name: account.name.clone(),
                email: account.email.clone(),
                avatar_url: account.avatar_url.clone(),
                channels: account
                    .channels
                    .iter()
                    .map(public_channel)
                    .collect(),
            })
            .collect(),
        active: active.map(|channel| ActiveChannel {
            channel: channel.channel.clone(),
            auth_user: channel.auth_user.clone(),
        }),
        problem,
    })
}

/// The identity signed requests use right now, or `None` when they can't be made.
pub async fn active_identity(app: &AppHandle, http: &Http) -> Option<Identity> {
    let state = app.state::<AppState>();
    let prefs = load_prefs(app);
    if !prefs.connected || signing_secret(app).await.is_none() {
        return None;
    }
    let accounts = accounts(app, http, &state.yt, false).await;
    choose_channel(&accounts, prefs.selected_channel_id.as_deref()).map(|channel| Identity {
        auth_user: channel.auth_user,
        page_id: channel.page_id,
    })
}

pub async fn select_channel(
    app: &AppHandle,
    http: &Http,
    id: &str,
) -> BridgeResult<YtAuthState> {
    let state = app.state::<AppState>();
    let accounts = accounts(app, http, &state.yt, false).await;
    if !accounts
        .list
        .iter()
        .any(|a| a.channels.iter().any(|c| c.channel.id == id))
    {
        return Err(BridgeError::internal(format!(
            "No channel {id} in this browser"
        )));
    }
    let mut prefs = load_prefs(app);
    prefs.selected_channel_id = Some(id.to_string());
    save_prefs(app, prefs);
    auth_state(app, http, false).await
}

pub async fn set_connected(
    app: &AppHandle,
    http: &Http,
    connected: bool,
) -> BridgeResult<YtAuthState> {
    let mut prefs = load_prefs(app);
    prefs.connected = connected;
    save_prefs(app, prefs);
    auth_state(app, http, connected).await
}

/// Forgets the account list, after a sign-in or sign-out in the browser.
pub fn invalidate_accounts(app: &AppHandle) {
    app.state::<AppState>().yt.invalidate();
}

pub fn is_session_cookie(name: &str, domain: &str) -> bool {
    SESSION_COOKIES.contains(&name) && {
        let domain = domain.trim_start_matches('.');
        domain == "youtube.com" || domain.ends_with(".youtube.com")
    }
}

/// A signed request as the current channel, for `yt.fetch` with `auth`.
pub async fn signed_request(
    app: &AppHandle,
    http: &Http,
    url: &str,
    method: reqwest::Method,
    headers: HeaderMap,
    body: Option<Vec<u8>>,
    sign_as: Option<&str>,
) -> BridgeResult<reqwest::Response> {
    let Some(identity) = active_identity(app, http).await else {
        return Err(BridgeError::unauthenticated(
            "Not signed in to YouTube Music.",
        ));
    };
    signed_fetch(app, http, url, method, headers, body, &identity, sign_as).await
}

/// A raw signed fetch for code that already holds an identity (the account
/// reads do).
pub async fn raw_signed_fetch(
    app: &AppHandle,
    http: &Http,
    url: &str,
    method: reqwest::Method,
    headers: HeaderMap,
    body: Option<Vec<u8>>,
    identity: &Identity,
    sign_as: Option<&str>,
) -> BridgeResult<reqwest::Response> {
    signed_fetch(app, http, url, method, headers, body, identity, sign_as).await
}

/// Re-reads the accounts and tells the page, after a cookie change.
pub async fn refresh_and_broadcast(app: &AppHandle, http: &Http) {
    invalidate_accounts(app);
    match auth_state(app, http, true).await {
        Ok(state) => {
            let _ = app.emit(
                "bitchord-bridge:event",
                json!({ "event": "yt.authState", "data": state }),
            );
        }
        Err(error) => log::warn!("BitChord: reading the YouTube session failed: {error}"),
    }
}

/// A helper for building a header map from the bridge's string pairs.
pub fn headers_from(value: &Value) -> HeaderMap {
    let map = value
        .as_object()
        .map(|map| {
            map.iter()
                .filter_map(|(k, v)| {
                    v.as_str().map(|v| (k.clone(), v.to_string()))
                })
                .collect::<std::collections::HashMap<_, _>>()
        })
        .unwrap_or_default();
    header_map(&map)
}

/// The app's shared HTTP client, from state.
pub fn http(app: &AppHandle) -> Arc<Http> {
    app.state::<AppState>().http.clone()
}

/// Base64url encoding, as the addon auth protocol uses it.
pub fn b64url(bytes: &[u8]) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sapisid_hash_has_the_documented_shape() {
        let value = sapisid_hash("secret", "https://music.youtube.com");
        assert!(value.starts_with("SAPISIDHASH "));
        let (_, hash) = value.split_once(' ').unwrap();
        let (timestamp, digest) = hash.split_once('_').unwrap();
        assert!(timestamp.chars().all(|c| c.is_ascii_digit()));
        assert_eq!(digest.len(), 40);
        assert!(digest.chars().all(|c| c.is_ascii_hexdigit()));
    }

    #[test]
    fn channel_ids_are_stable() {
        assert_eq!(channel_id("0", None), "0:own");
        assert_eq!(channel_id("2", Some("UC123")), "2:UC123");
    }

    #[test]
    fn session_cookies_are_recognised() {
        assert!(is_session_cookie("SAPISID", ".youtube.com"));
        assert!(is_session_cookie("__Secure-3PAPISID", "youtube.com"));
        assert!(!is_session_cookie("PREF", ".youtube.com"));
    }
}
