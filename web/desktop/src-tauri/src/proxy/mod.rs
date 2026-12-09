//! BitChord's loopback server.
//!
//! It replaces two Electron facilities at once:
//!
//! - `app://bitchord/`: serves the built web player with an SPA fallback, so the
//!   page's origin is `http://127.0.0.1:<port>` (same-origin with the proxy).
//! - `webRequest` header rewriting: `/__p/<token>/<url>` forwards a page request
//!   with the DNR rules applied and streams the answer back, so media keeps
//!   working with `Range` and without buffering.
//!
//! The page is redirected here by the injected compatibility script. Rust's own
//! requests (the bridge) go straight to `reqwest` and apply the same rules in
//! `crate::services::http`, never through this server.

use std::collections::HashSet;
use std::net::SocketAddr;
use std::path::{Path as FsPath, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::extract::ws::{Message as WsMessage, WebSocket, WebSocketUpgrade};
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, HeaderName, HeaderValue, Method, StatusCode, Uri};
use axum::response::{IntoResponse, Response};
use axum::routing::{any, get};
use axum::Router;
pub mod rules;
use futures_util::{SinkExt, StreamExt};
use rand::RngCore;
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tauri::Manager;
use tokio_tungstenite::tungstenite::Message as TungsteniteMessage;

use rules::{RequestContext, RuleEngine};

/// What the page needs to reach the proxy.
#[derive(Debug, Clone)]
pub struct ProxyInfo {
    /// `http://127.0.0.1:<port>`
    pub origin: String,
    /// A per-launch secret in the URL path, so no other local program can use
    /// the proxy as an open relay.
    pub token: String,
}

impl ProxyInfo {
    /// The URL the page's `fetch` is rewritten to.
    pub fn url_for(&self, target: &str) -> String {
        format!(
            "{}/__p/{}/{}",
            self.origin,
            self.token,
            urlencode_path(target)
        )
    }

    /// The URL addon media (`bitchord-media://`) is rewritten to.
    pub fn media_url_for(&self, target: &str) -> String {
        format!("{}/__m/{}/{}", self.origin, self.token, urlencode_path(target))
    }

    pub fn ws_url_for(&self, target: &str) -> String {
        let origin = self.origin.replacen("http://", "ws://", 1);
        format!("{origin}/__ws/{}/{}", self.token, urlencode_path(target))
    }

    pub fn callback_url(&self) -> String {
        format!("{}/__callback/{}", self.origin, self.token)
    }
}

/// `encodeURIComponent` for a whole URL: `/`, `?` and `#` become `%2F`, `%3F`,
/// `%23`, so the URL stays one path segment.
pub fn urlencode_path(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for byte in value.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'!' | b'~' | b'*'
            | b'\'' | b'(' | b')' => out.push(byte as char),
            _ => out.push_str(&format!("%{byte:02X}")),
        }
    }
    out
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
pub struct Callback {
    pub kind: String,
    #[serde(default)]
    pub value: Value,
}

struct ProxyState {
    token: String,
    dist: Option<PathBuf>,
    engine: RuleEngine,
    client: reqwest::Client,
    /// The User-Agent addon media is fetched with, as Electron's protocol
    /// handler did (addons.ts): the app's own name, not the webview's agent.
    media_user_agent: String,
    callbacks: tokio::sync::broadcast::Sender<Callback>,
}

/// The port the app used last time, so the page's origin (and with it its
/// localStorage and IndexedDB) stays put between launches.
fn saved_port() -> Option<u16> {
    crate::storage::read_json(&crate::paths::user_data_file("bitchord-desktop.json"))
        .and_then(|value| value.get("proxyPort").and_then(Value::as_u64))
        .map(|port| port as u16)
        .filter(|port| *port != 0)
}

fn save_port(port: u16) {
    let path = crate::paths::user_data_file("bitchord-desktop.json");
    let mut value = crate::storage::read_json(&path).unwrap_or_else(|| json!({}));
    if let Some(map) = value.as_object_mut() {
        map.insert("proxyPort".into(), json!(port));
    }
    crate::storage::write_json(&path, &value);
}

/// Starts the server and returns its address and token. It prefers the port it
/// used last time, then a small fixed range, and falls back to any free port.
pub async fn start(
    dist: Option<PathBuf>,
    media_user_agent: String,
) -> std::io::Result<(ProxyInfo, tokio::sync::broadcast::Sender<Callback>)> {
    let mut candidates: Vec<u16> = Vec::new();
    if let Some(port) = saved_port() {
        candidates.push(port);
    }
    candidates.extend(47821..=47830);
    let mut listener = None;
    for port in candidates {
        if let Ok(bound) = TcpListener::bind(("127.0.0.1", port)).await {
            listener = Some(bound);
            break;
        }
    }
    let listener = match listener {
        Some(listener) => listener,
        None => TcpListener::bind(("127.0.0.1", 0)).await?,
    };
    let addr: SocketAddr = listener.local_addr()?;
    save_port(addr.port());
    let token: String = {
        let mut bytes = [0u8; 32];
        rand::thread_rng().fill_bytes(&mut bytes);
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    };

    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(20))
        // The site's requests went out as Chromium's in the Electron build.
        .default_headers(std::iter::once((
            header::USER_AGENT,
            HeaderValue::from_str(&crate::services::http::chrome_user_agent())
                .expect("the user agent is ASCII"),
        ))
        .collect())
        // The proxy forwards bodies as-is; decompressing here would break
        // Content-Length and Range semantics for media.
        .gzip(false)
        .brotli(false)
        .deflate(false)
        .redirect(reqwest::redirect::Policy::limited(10))
        .build()
        .expect("a reqwest client");

    let (callbacks, _) = tokio::sync::broadcast::channel(16);
    let engine = rules::page_engine(vec!["127.0.0.1".into(), "localhost".into()]);
    let state = Arc::new(ProxyState {
        token: token.clone(),
        dist,
        engine,
        client,
        media_user_agent,
        callbacks: callbacks.clone(),
    });

    let app = Router::new()
        .route("/__p/{token}/{url}", any(proxy_handler))
        .route("/__m/{token}/{url}", any(media_handler))
        .route("/__ws/{token}/{url}", any(ws_handler))
        .route("/__callback/{token}", any(callback_handler))
        .route("/__health", get(|| async { "ok" }))
        .fallback(static_handler)
        .with_state(state);

    let origin = format!("http://{addr}");
    tokio::spawn(async move {
        if let Err(error) = axum::serve(listener, app).await {
            log::error!("BitChord: the loopback server stopped: {error}");
        }
    });

    Ok((ProxyInfo { origin, token }, callbacks))
}

fn check_token(state: &ProxyState, token: &str) -> bool {
    constant_time_eq(&state.token, token)
}

fn constant_time_eq(a: &str, b: &str) -> bool {
    if a.len() != b.len() {
        return false;
    }
    a.bytes().zip(b.bytes()).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

/// A request from the page, as the rules see it.
fn page_request(url: &str) -> RequestContext {
    RequestContext {
        url: url.to_string(),
        resource_type: "xmlhttprequest".into(),
        own: false,
        initiator: Some("127.0.0.1".into()),
    }
}

/// Listen Together's API: the party server accepts the browser origins it lists
/// and native clients, which send no Origin. The desktop app is the latter, as
/// the Android app is. The path is matched by whole segments, as the Electron
/// regex's `(\/|$)` did (`/api/parties`, not `/api/parties2`).
fn is_party_request(url: &str) -> bool {
    let Ok(parsed) = url::Url::parse(url) else {
        return false;
    };
    let segments: Vec<&str> = parsed
        .path()
        .split('/')
        .filter(|segment| !segment.is_empty())
        .collect();
    match segments.as_slice() {
        ["api", "time", ..]
        | ["api", "parties", ..]
        | ["api", "presence", ..]
        | ["api", "stats", "live", ..]
        | ["ws", "parties", ..] => true,
        _ => false,
    }
}

fn is_hop_by_hop(name: &HeaderName) -> bool {
    matches!(
        name.as_str(),
        "connection"
            | "keep-alive"
            | "proxy-authenticate"
            | "proxy-authorization"
            | "te"
            | "trailer"
            | "transfer-encoding"
            | "upgrade"
    )
}

fn header_value(headers: &HeaderMap, name: &str) -> Option<String> {
    headers
        .get(name)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string)
}

async fn proxy_handler(
    State(state): State<Arc<ProxyState>>,
    Path((token, target)): Path<(String, String)>,
    method: Method,
    headers: HeaderMap,
    body: Body,
) -> Response {
    proxy_request(state, token, target, method, headers, body, false).await
}

/// Addon media (`bitchord-media://`): fetched without an Origin or Referer, as
/// the Electron protocol did, because media CDNs refuse them.
async fn media_handler(
    State(state): State<Arc<ProxyState>>,
    Path((token, target)): Path<(String, String)>,
    method: Method,
    headers: HeaderMap,
    body: Body,
) -> Response {
    proxy_request(state, token, target, method, headers, body, true).await
}

async fn proxy_request(
    state: Arc<ProxyState>,
    token: String,
    target: String,
    method: Method,
    headers: HeaderMap,
    body: Body,
    media: bool,
) -> Response {
    if !check_token(&state, &token) {
        return StatusCode::FORBIDDEN.into_response();
    }
    if media {
        // Exactly what Electron's media protocol answered (addons.ts): a
        // preflight for GET/HEAD with Range, and nothing but GET/HEAD served.
        if method == Method::OPTIONS {
            return media_preflight();
        }
        if !matches!(method, Method::GET | Method::HEAD) {
            return StatusCode::METHOD_NOT_ALLOWED.into_response();
        }
    }
    if method == Method::OPTIONS {
        return cors_preflight();
    }

    let Ok(url) = url::Url::parse(&target) else {
        return StatusCode::BAD_REQUEST.into_response();
    };
    if !matches!(url.scheme(), "http" | "https") {
        return StatusCode::BAD_REQUEST.into_response();
    }
    if is_private_target(&url) {
        return StatusCode::FORBIDDEN.into_response();
    }

    let target = url.to_string();
    let request_context = page_request(&target);

    if media {
        // Addon media is asked for with only what identifies the request to a
        // CDN — a range to resume, what the player accepts, the app's own
        // agent — and nothing that identifies the page, as Electron's
        // serveAddonMedia forwarded (addons.ts): media CDNs fingerprint and
        // refuse browser-ish requests.
        let mut out = HeaderMap::new();
        if let Ok(value) = HeaderValue::from_str(&state.media_user_agent) {
            out.insert(header::USER_AGENT, value);
        }
        for name in ["range", "if-range", "accept"] {
            if let Some(value) = headers.get(name).and_then(|value| value.to_str().ok()) {
                if let (Ok(name), Ok(value)) = (
                    HeaderName::from_bytes(name.as_bytes()),
                    HeaderValue::from_str(value),
                ) {
                    out.insert(name, value);
                }
            }
        }
        return forward(state, token, target, method, out, body, true).await;
    }

    // Every header the page sent, minus the ones the transport owns and the ones
    // the rules replace. Cookies never ride along on a page request: the site
    // asks for YouTube anonymously, and its session lives in the app's jar.
    let mut out = HeaderMap::new();
    for (name, value) in headers.iter() {
        if is_hop_by_hop(name) {
            continue;
        }
        if matches!(name.as_str(), "host" | "content-length" | "accept-encoding" | "cookie") {
            continue;
        }
        if let Ok(value) = value.to_str() {
            if let (Ok(name), Ok(value)) = (
                HeaderName::from_bytes(name.as_str().as_bytes()),
                HeaderValue::from_str(value),
            ) {
                out.insert(name, value);
            }
        }
    }
    out.insert(header::ACCEPT_ENCODING, HeaderValue::from_static("identity"));

    let mut touched = HashSet::new();
    for rule in rules::matching(&state.engine, &request_context) {
        rules::apply(&mut out, &rule.action.request_headers, &mut touched);
    }
    // Native client for Listen Together: no Origin, whatever the page's is.
    if is_party_request(&target) {
        out.remove(header::ORIGIN);
    }
    forward(state, token, target, method, out, body, false).await
}

/// Sends the prepared request upstream and streams the answer back.
async fn forward(
    state: Arc<ProxyState>,
    _token: String,
    target: String,
    method: Method,
    out: HeaderMap,
    body: Body,
    media: bool,
) -> Response {
    let request_context = page_request(&target);
    log::debug!("BitChord: proxy {} {target}", method.as_str());
    let is_get = method == Method::GET;
    let is_head = method == Method::HEAD;
    let method = reqwest::Method::from_bytes(method.as_str().as_bytes())
        .unwrap_or(reqwest::Method::GET);
    let mut request = state.client.request(method, &target).headers(out);
    if !is_get && !is_head {
        let stream = body.into_data_stream();
        request = request.body(reqwest::Body::wrap_stream(stream));
    }

    let upstream = match request.send().await {
        Ok(response) => response,
        Err(error) => {
            log::warn!("BitChord: proxy request to {target} failed: {error}");
            return StatusCode::BAD_GATEWAY.into_response();
        }
    };

    let mut response_headers = HeaderMap::new();
    for (name, value) in upstream.headers().iter() {
        if is_hop_by_hop(name) || name == header::SET_COOKIE {
            continue;
        }
        if name == header::CONTENT_LENGTH {
            // reqwest may have decoded a body; the header no longer applies.
            if upstream.headers().contains_key(header::CONTENT_ENCODING) {
                continue;
            }
        }
        if let Ok(value) = value.to_str() {
            if let (Ok(name), Ok(value)) = (
                HeaderName::from_bytes(name.as_str().as_bytes()),
                HeaderValue::from_str(value),
            ) {
                response_headers.insert(name, value);
            }
        }
    }
    let mut touched = HashSet::new();
    for rule in rules::matching(&state.engine, &request_context) {
        rules::apply(&mut response_headers, &rule.action.response_headers, &mut touched);
    }
    if media {
        // Exactly the range headers the player needs to seek (addons.ts).
        response_headers.insert(
            header::ACCESS_CONTROL_EXPOSE_HEADERS,
            HeaderValue::from_static(
                "Content-Length, Content-Range, Content-Type, Accept-Ranges",
            ),
        );
    } else {
        // The page is same-origin in production; in development it is not, and
        // the lyric hosts answer with no CORS headers of their own.
        response_headers.insert(
            header::ACCESS_CONTROL_EXPOSE_HEADERS,
            HeaderValue::from_static("*"),
        );
    }
    response_headers.insert(
        header::ACCESS_CONTROL_ALLOW_ORIGIN,
        HeaderValue::from_static("*"),
    );
    response_headers.insert(header::VARY, HeaderValue::from_static("Origin"));

    let status = StatusCode::from_u16(upstream.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    log::debug!("BitChord: proxy {target} -> {}", status.as_u16());
    let body = if is_head {
        Body::empty()
    } else {
        Body::from_stream(upstream.bytes_stream())
    };
    let mut response = Response::new(body);
    *response.status_mut() = status;
    *response.headers_mut() = response_headers;
    response
}

fn cors_preflight() -> Response {
    let mut response = StatusCode::NO_CONTENT.into_response();
    let headers = response.headers_mut();
    headers.insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, HeaderValue::from_static("*"));
    headers.insert(header::ACCESS_CONTROL_ALLOW_METHODS, HeaderValue::from_static("*"));
    headers.insert(header::ACCESS_CONTROL_ALLOW_HEADERS, HeaderValue::from_static("*"));
    headers.insert(header::ACCESS_CONTROL_MAX_AGE, HeaderValue::from_static("86400"));
    response
}

/// Addon media's own preflight, as Electron's protocol answered it (addons.ts):
/// GET and HEAD, with Range the only extra header allowed.
fn media_preflight() -> Response {
    let mut response = StatusCode::NO_CONTENT.into_response();
    let headers = response.headers_mut();
    headers.insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, HeaderValue::from_static("*"));
    headers.insert(
        header::ACCESS_CONTROL_ALLOW_METHODS,
        HeaderValue::from_static("GET, HEAD"),
    );
    headers.insert(header::ACCESS_CONTROL_ALLOW_HEADERS, HeaderValue::from_static("Range"));
    headers.insert(
        header::ACCESS_CONTROL_EXPOSE_HEADERS,
        HeaderValue::from_static("Content-Length, Content-Range, Content-Type, Accept-Ranges"),
    );
    headers.insert(header::ACCESS_CONTROL_MAX_AGE, HeaderValue::from_static("86400"));
    response
}

/// The proxy is not an open relay: its token stops other local programs from
/// using it. Link-local and cloud-metadata addresses are still refused, as the
/// app never needs them; loopback and LAN addresses are allowed because a user
/// may run their own Listen Together server there.
fn is_private_target(url: &url::Url) -> bool {
    match url.host() {
        Some(url::Host::Ipv4(ip)) => ip.is_link_local() || ip.is_unspecified(),
        Some(url::Host::Ipv6(ip)) => ip.is_unspecified() || ip.segments() == [0xfe80, 0, 0, 0, 0, 0, 0, 0],
        Some(url::Host::Domain(domain)) => {
            let domain = domain.trim_end_matches('.').to_ascii_lowercase();
            domain == "metadata.google.internal" || domain == "169.254.169.254"
        }
        None => true,
    }
}

// ---- Static files -----------------------------------------------------------------

async fn static_handler(State(state): State<Arc<ProxyState>>, uri: Uri) -> Response {
    let Some(dist) = state.dist.clone() else {
        return (StatusCode::NOT_FOUND, "the web player was not built").into_response();
    };
    let path = uri.path();
    let decoded = percent_encoding::percent_decode_str(path)
        .decode_utf8_lossy()
        .into_owned();
    let relative = decoded.trim_start_matches('/');
    let mut file = dist.join(relative);
    if !file.starts_with(&dist) {
        return StatusCode::FORBIDDEN.into_response();
    }
    let is_file = file.is_file();
    if !is_file || file.is_dir() {
        file = dist.join("index.html");
    }
    serve_file(&file, path.starts_with("/assets/")).await
}

async fn serve_file(path: &FsPath, immutable: bool) -> Response {
    let Ok(bytes) = tokio::fs::read(path).await else {
        return (StatusCode::NOT_FOUND, "not found").into_response();
    };
    let mime = mime_guess::from_path(path)
        .first_raw()
        .unwrap_or("application/octet-stream");
    let mut response = Response::new(Body::from(bytes));
    *response.status_mut() = StatusCode::OK;
    let headers = response.headers_mut();
    headers.insert(header::CONTENT_TYPE, HeaderValue::from_static(mime));
    if immutable {
        headers.insert(
            header::CACHE_CONTROL,
            HeaderValue::from_static("public, max-age=31536000, immutable"),
        );
    } else {
        headers.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-cache"));
    }
    response
}

// ---- Callbacks from remote pages ---------------------------------------------------

async fn callback_handler(
    State(state): State<Arc<ProxyState>>,
    Path(token): Path<String>,
    method: Method,
    headers: HeaderMap,
    body: String,
) -> Response {
    if !check_token(&state, &token) {
        return StatusCode::FORBIDDEN.into_response();
    }
    // A page on another origin posting here (the Discord sign-in's token)
    // preflights first; the answer allows it, including from a public site to
    // this private address (Access-Control-Allow-Private-Network).
    if method == Method::OPTIONS {
        let mut response = StatusCode::NO_CONTENT.into_response();
        let out = response.headers_mut();
        out.insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, HeaderValue::from_static("*"));
        out.insert(header::ACCESS_CONTROL_ALLOW_METHODS, HeaderValue::from_static("POST, OPTIONS"));
        out.insert(header::ACCESS_CONTROL_ALLOW_HEADERS, HeaderValue::from_static("Content-Type"));
        out.insert(
            header::HeaderName::from_static("access-control-allow-private-network"),
            HeaderValue::from_static("true"),
        );
        out.insert(header::ACCESS_CONTROL_MAX_AGE, HeaderValue::from_static("86400"));
        return response;
    }
    if method != Method::POST {
        return StatusCode::METHOD_NOT_ALLOWED.into_response();
    }
    let _ = headers;
    if body.trim().is_empty() {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let Ok(value) = serde_json::from_str::<Callback>(&body) else {
        return StatusCode::BAD_REQUEST.into_response();
    };
    log::debug!("BitChord: callback {}: {}", value.kind, value.value);
    let _ = state.callbacks.send(value);
    StatusCode::NO_CONTENT.into_response()
}

/// Waits for a callback of `kind` (used by the Discord sign-in window).
/// The sign-in window moved to the agent shim's IPC reports (agent.rs), so
/// this helper sits unused for now — kept as part of the proxy's surface.
#[allow(dead_code)]
pub async fn wait_for_callback(
    app: &tauri::AppHandle,
    kind: &'static str,
    timeout: Duration,
) -> Option<Value> {
    let state = app.state::<crate::state::AppState>();
    let mut receiver = state.proxy_callbacks.subscribe();
    let deadline = tokio::time::Instant::now() + timeout;
    loop {
        let wait = tokio::time::Instant::now();
        if wait >= deadline {
            return None;
        }
        let Ok(Ok(callback)) = tokio::time::timeout(deadline - wait, receiver.recv()).await
        else {
            return None;
        };
        if callback.kind == kind {
            return Some(callback.value);
        }
    }
}

// ---- WebSocket proxy ---------------------------------------------------------------

async fn ws_handler(
    State(state): State<Arc<ProxyState>>,
    Path((token, target)): Path<(String, String)>,
    headers: HeaderMap,
    ws: WebSocketUpgrade,
) -> Response {
    if !check_token(&state, &token) {
        return StatusCode::FORBIDDEN.into_response();
    }
    let Ok(mut url) = url::Url::parse(&target) else {
        return StatusCode::BAD_REQUEST.into_response();
    };
    if url.scheme() == "https" {
        let _ = url.set_scheme("wss");
    } else if url.scheme() == "http" {
        let _ = url.set_scheme("ws");
    }
    if !matches!(url.scheme(), "ws" | "wss") || is_private_target(&url) {
        return StatusCode::FORBIDDEN.into_response();
    }

    let protocols = header_value(&headers, "sec-websocket-protocol")
        .map(|value| {
            value
                .split(',')
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string)
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();

    let mut request = url.as_str().into_client_request().expect("a ws request");
    request.headers_mut().remove(header::ORIGIN);
    if !protocols.is_empty() {
        if let Ok(value) = HeaderValue::from_str(&protocols.join(", ")) {
            request.headers_mut().insert(
                header::SEC_WEBSOCKET_PROTOCOL,
                value,
            );
        }
    }

    let (upstream, response) = match tokio_tungstenite::connect_async_with_config(
        request,
        None,
        false,
    )
    .await
    {
        Ok(pair) => pair,
        Err(error) => {
            log::warn!("BitChord: websocket proxy to {target} failed: {error}");
            return StatusCode::BAD_GATEWAY.into_response();
        }
    };

    let selected = response
        .headers()
        .get("sec-websocket-protocol")
        .and_then(|value| value.to_str().ok())
        .map(str::to_string);
    let mut upgrade = ws;
    if let Some(protocol) = selected {
        upgrade = upgrade.protocols([protocol]);
    }
    upgrade.on_upgrade(move |client| bridge_ws(client, upstream))
}

async fn bridge_ws(client: WebSocket, upstream: tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>) {
    let (mut client_sink, mut client_stream) = client.split();
    let (mut upstream_sink, mut upstream_stream) = upstream.split();

    let client_to_upstream = async {
        while let Some(Ok(message)) = client_stream.next().await {
            let message = match message {
                WsMessage::Text(text) => TungsteniteMessage::Text(text.as_str().to_string().into()),
                WsMessage::Binary(bytes) => TungsteniteMessage::Binary(bytes.to_vec().into()),
                WsMessage::Ping(bytes) => TungsteniteMessage::Ping(bytes.to_vec().into()),
                WsMessage::Pong(bytes) => TungsteniteMessage::Pong(bytes.to_vec().into()),
                WsMessage::Close(_) => TungsteniteMessage::Close(None),
            };
            if upstream_sink.send(message).await.is_err() {
                break;
            }
        }
        let _ = upstream_sink.close().await;
    };

    let upstream_to_client = async {
        while let Some(Ok(message)) = upstream_stream.next().await {
            let message = match message {
                TungsteniteMessage::Text(text) => WsMessage::Text(text.as_str().into()),
                TungsteniteMessage::Binary(bytes) => WsMessage::Binary(bytes.into()),
                TungsteniteMessage::Ping(bytes) => WsMessage::Ping(bytes.into()),
                TungsteniteMessage::Pong(bytes) => WsMessage::Pong(bytes.into()),
                TungsteniteMessage::Close(_) => WsMessage::Close(None),
                TungsteniteMessage::Frame(_) => continue,
            };
            if client_sink.send(message).await.is_err() {
                break;
            }
        }
        let _ = client_sink.close().await;
    };

    tokio::select! {
        _ = client_to_upstream => {},
        _ = upstream_to_client => {},
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    #[tokio::test]
    async fn serves_the_spa_and_proxies_a_request() {
        let dir = std::env::temp_dir().join(format!("bitchord-proxy-test-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(dir.join("assets")).unwrap();
        std::fs::write(dir.join("index.html"), "<html><body>BitChord</body></html>").unwrap();
        std::fs::write(dir.join("assets/app.js"), "console.log('app')").unwrap();

        let echo = axum::Router::new().route(
            "/echo",
            axum::routing::any(|headers: HeaderMap| async move {
                let mut out = HashMap::new();
                for (name, value) in headers.iter() {
                    out.insert(name.as_str().to_string(), value.to_str().unwrap_or_default().to_string());
                }
                (StatusCode::OK, axum::Json(out))
            }),
        );
        let echo_listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let echo_addr = echo_listener.local_addr().unwrap();
        tokio::spawn(async move {
            let _ = axum::serve(echo_listener, echo).await;
        });

        let (proxy, _callbacks) = start(Some(dir.clone()), "BitChord/v0.0.0 (desktop; test)".into())
            .await
            .unwrap();
        let client = reqwest::Client::new();

        let index = client.get(format!("{}/", proxy.origin)).send().await.unwrap();
        assert_eq!(index.status().as_u16(), 200);
        assert!(index.text().await.unwrap().contains("BitChord"));

        let asset = client
            .get(format!("{}/assets/app.js", proxy.origin))
            .send()
            .await
            .unwrap();
        assert_eq!(asset.status().as_u16(), 200);
        assert!(asset
            .headers()
            .get("content-type")
            .and_then(|value| value.to_str().ok())
            .unwrap_or_default()
            .contains("javascript"));

        let media = client
            .get(proxy.media_url_for(&format!("http://{echo_addr}/echo")))
            .header("origin", "http://127.0.0.1:4173")
            .header("referer", "http://127.0.0.1:4173/")
            .send()
            .await
            .unwrap();
        let media_body: Value = media.json().await.unwrap();
        assert!(media_body.get("origin").is_none(), "media strips Origin");
        assert!(media_body.get("referer").is_none(), "media strips Referer");

        let proxied = client
            .get(proxy.url_for(&format!("http://{echo_addr}/echo")))
            .header("x-bc-test", "1")
            .send()
            .await
            .unwrap();
        assert_eq!(proxied.status().as_u16(), 200);
        assert_eq!(
            proxied.headers().get("access-control-allow-origin").and_then(|v| v.to_str().ok()),
            Some("*")
        );
        let body: Value = proxied.json().await.unwrap();
        assert_eq!(body["x-bc-test"], "1");

        let _ = std::fs::remove_dir_all(dir);
    }
}

#[cfg(test)]
mod real_dist_tests {
    use super::*;

    #[tokio::test]
    async fn serves_the_built_web_player() {
        let Some(dist) = crate::paths::web_dist_dir(None) else {
            return; // The site has not been built in this checkout.
        };
        let (proxy, _callbacks) = start(Some(dist), "BitChord/v0.0.0 (desktop; test)".into())
            .await
            .unwrap();
        let client = reqwest::Client::new();
        let index = client.get(format!("{}/", proxy.origin)).send().await.unwrap();
        assert_eq!(index.status().as_u16(), 200);
        let html = index.text().await.unwrap();
        assert!(html.contains("id=\"root\""), "the built index.html is served");
        assert!(html.contains("<title>BitChord</title>"));
        // An asset referenced by the page is served with a JavaScript type.
        let asset = html
            .split("/assets/")
            .nth(1)
            .and_then(|rest| rest.split('"').next())
            .expect("an asset path");
        let response = client
            .get(format!("{}/assets/{asset}", proxy.origin))
            .send()
            .await
            .unwrap();
        assert_eq!(response.status().as_u16(), 200);
        assert!(response
            .headers()
            .get("content-type")
            .and_then(|value| value.to_str().ok())
            .unwrap_or_default()
            .contains("javascript"));
        // An unknown path falls back to the SPA, as the Electron protocol did.
        let fallback = client
            .get(format!("{}/settings/playback", proxy.origin))
            .send()
            .await
            .unwrap();
        assert_eq!(fallback.status().as_u16(), 200);
        assert!(fallback.text().await.unwrap().contains("id=\"root\""));
    }
}
