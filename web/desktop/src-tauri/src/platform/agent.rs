//! The agent window: the desktop replacement for "the browser tab the user
//! signs in on". A small window on the real service origin holds the user's
//! session; the injected agent shim reports its cookies (or Discord's token)
//! back, and the app's own services read the session from the webview store
//! all windows share.
//!
//! Ported from ForkChord's `src-tauri/src/agent.rs` (the login systems), with
//! the services underneath wired to BitChord's own: yt_auth, spotify and
//! discord read their sessions from the shared webview cookie store, so a
//! report only has to nudge them to re-read it — there is no separate cookie
//! jar to feed.
//!
//! Three things the live services do to embedded browsers are handled here:
//!
//! * Google refuses sign-ins from WebView/WKWebView ("This browser or app may
//!   not be secure"), so the window claims a plain Chrome user agent and the
//!   `chrome_spoof` script papers over the JS fingerprints Google checks.
//!   It is re-evaluated on every page load, because the sign-in flow hops
//!   origins (accounts.google.com → accounts.youtube.com → music.youtube.com)
//!   and each hop starts a fresh JS world.
//! * The window is built only from `async` commands or spawned tasks. Building
//!   it on the main thread (a sync command, an event handler) deadlocks the
//!   Windows event loop: white window, frozen app, and an app that cannot even
//!   be closed — which is exactly the report this port answers.
//! * A page's `document.cookie` never includes HttpOnly cookies, and YouTube's
//!   session is carried by exactly those (`__Secure-1PSID`, `__Secure-3PSID`,
//!   the rotating `PSIDTS` pair, `LOGIN_INFO`). So a background thread reads
//!   the webview's *native* cookie store (`cookies_for_url`, HttpOnly
//!   included) for both domains the session spans and reports through the
//!   same handler the shim uses; the shim's `document.cookie` reports stay as
//!   the fallback for engines without a native cookie API.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::Duration;

use serde_json::json;
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

use crate::services::{discord, spotify, yt_auth};
use crate::state::AppState;
use crate::{AGENT_SHIM, CHROME_SPOOF};

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum AgentKind {
    Yt,
    Spotify,
    Discord,
}

impl AgentKind {
    fn default_url(self) -> &'static str {
        match self {
            AgentKind::Yt => "https://music.youtube.com/",
            // The same continue target the page's Spotify sign-in used.
            AgentKind::Spotify => "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F",
            AgentKind::Discord => "https://discord.com/app",
        }
    }

    fn title(self) -> &'static str {
        match self {
            AgentKind::Yt => "Sign in to YouTube Music",
            AgentKind::Spotify => "Sign in to Spotify",
            AgentKind::Discord => "Sign in to Discord",
        }
    }
}

/// The host a sign-in flow may start on, mapped to its service — the routing
/// the Electron build's `setWindowOpenHandler` did. A host matches itself or
/// any sub-domain of itself.
const SIGNIN_HOSTS: &[(&str, AgentKind)] = &[
    ("google.com", AgentKind::Yt),
    ("youtube.com", AgentKind::Yt),
    ("spotify.com", AgentKind::Spotify),
    ("discord.com", AgentKind::Discord),
];

/// Which service a URL signs into, if it is one. `open_url` sends these into
/// the agent window (their cookies are the point) and everything else out of
/// the app.
pub fn kind_for_url(url: &str) -> Option<AgentKind> {
    let parsed = url::Url::parse(url).ok()?;
    if parsed.scheme() != "https" {
        return None;
    }
    let host = parsed.host_str()?.trim_end_matches('.').to_ascii_lowercase();
    SIGNIN_HOSTS
        .iter()
        .find(|(base, _)| host == *base || host.strip_suffix(base).is_some_and(|rest| rest.ends_with('.')))
        .map(|(_, kind)| *kind)
}

/// Opens a URL outside the app (the system browser), as Electron's shell did.
/// Only the schemes a browser can actually open pass through.
pub fn open_external(app: &AppHandle, url: &str) {
    use tauri_plugin_opener::OpenerExt;
    let Ok(parsed) = url::Url::parse(url) else {
        return;
    };
    if !matches!(parsed.scheme(), "http" | "https" | "mailto") {
        return;
    }
    if let Err(error) = app.opener().open_url(url.to_string(), None::<&str>) {
        log::warn!("BitChord: couldn't open {url}: {error}");
    }
}

/// The origins whose cookie store is harvested for each service, with the
/// domain an engine that does not spell one out should assume. YouTube's
/// session lives on two domains at once — SID / HSID / SSID / SAPISID on
/// `.google.com`, the PSID session cookies on `.youtube.com` — and both
/// halves are needed for YouTube to accept the session.
const YT_CAPTURE_ORIGINS: &[(&str, &str)] = &[
    ("https://music.youtube.com/", ".youtube.com"),
    ("https://accounts.google.com/", ".google.com"),
];

/// Spotify keeps its session on one domain; both login and player hosts are
/// polled so the report works no matter which page the flow ended on.
const SPOTIFY_CAPTURE_ORIGINS: &[(&str, &str)] = &[
    ("https://open.spotify.com/", ".spotify.com"),
    ("https://accounts.spotify.com/", ".spotify.com"),
];

/// The hosts each service's sign-in flow may land on. The capture only
/// harvests a service while the window's page is on one of its hosts: a
/// browser tab holds the session of the site it is ON, not of every site the
/// engine's persistent store has ever seen — and on macOS the whole store is
/// shared by every agent window, so without this gate a Discord sign-in
/// window would keep reporting the YouTube session it never navigated to
/// (which is exactly what yanked the window away before the user could
/// touch it).
const YT_PAGE_HOSTS: &[&str] = &["youtube.com", "google.com"];
const SPOTIFY_PAGE_HOSTS: &[&str] = &["spotify.com"];

/// The cookies that say WHICH YouTube session this is, as name → value from
/// [identity_cookies]. The rest of the jar is churn: `__Secure-1PSIDTS` and
/// friends rotate on their own — on the app's API calls, on the page's own
/// requests — and a rotation is not a sign-in, so it must never close the
/// window. A different account, or a first sign-in, changes one of these.
const YT_IDENTITY_COOKIES: &[&str] = &["SAPISID", "__Secure-1PSID", "__Secure-3PSID", "SID"];

fn identity_cookies(dump: &str) -> HashMap<String, String> {
    let mut pairs = HashMap::new();
    for segment in dump.split(['\n', ';']) {
        let Some((name, value)) = segment.trim().split_once('=') else { continue };
        let name = name.trim();
        let value = value.trim();
        if name.is_empty() || value.is_empty() || is_cookie_attribute(name) {
            continue;
        }
        if YT_IDENTITY_COOKIES.contains(&name) {
            pairs.insert(name.to_string(), value.to_string());
        }
    }
    pairs
}

/// Whether the report's identity cookies are the ones the window opened
/// with: every identity cookie the report carries must match the baseline's
/// value. The report may carry FEWER of them than the baseline — the shim's
/// `document.cookie` never sees the HttpOnly identity cookies, and YouTube's
/// session is carried by exactly those — which is the same session seen
/// through a smaller window, not a new one. An empty baseline (signed out at
/// open, or the first-ever read) fails every comparison, which is what a
/// fresh sign-in should do.
fn identity_unchanged(at_open: &HashMap<String, String>, report: &str) -> bool {
    let pairs = identity_cookies(report);
    pairs.iter().all(|(name, value)| at_open.get(name).is_some_and(|held| held == value))
}

fn agent_script() -> &'static str {
    AGENT_SHIM
}

/// The agent window's per-open state: the session values the window started
/// with, and the last YouTube report seen. A report that merely re-states the
/// session the window was opened with must not close it — a user who reopens
/// sign-in to switch accounts would get the window yanked away before they
/// could act. Only a *changed* session closes the window, and only once the
/// service verified it.
///
/// The baselines are the window's OWN store at open time (taken in
/// [open_signin] once the window exists), not anything read earlier: that is
/// the fix for the macOS instant close — WKWebView's default data store is
/// persistent and shared by every agent window, so it keeps the YouTube
/// session of every sign-in that came before, and a report of that session
/// lands 1.5 s after any agent window opens, Discord or Google alike. The
/// identity-cookie comparison (see [identity_unchanged]) reports the same
/// session as unchanged, whatever shape the report arrives in.
pub struct AgentState {
    /// Fingerprint of the last accepted yt cookie report.
    pub yt_seen: Mutex<Option<String>>,
    /// The YouTube identity cookies the window's webview store held at open
    /// time, as name → value.
    pub yt_at_open: Mutex<HashMap<String, String>>,
    /// sp_dc at window-open time (the window's own store's value).
    pub spotify_at_open: Mutex<String>,
    /// Discord token at window-open time.
    pub discord_at_open: Mutex<String>,
}

impl AgentState {
    /// Empty baselines. The real ones are taken per open, from the agent
    /// window's own store, in [open_signin] — nothing here can know what a
    /// window that does not exist yet will hold.
    pub fn new() -> AgentState {
        AgentState {
            yt_seen: Mutex::new(None),
            yt_at_open: Mutex::new(HashMap::new()),
            spotify_at_open: Mutex::new(String::new()),
            discord_at_open: Mutex::new(String::new()),
        }
    }
}

impl Default for AgentState {
    fn default() -> Self {
        Self::new()
    }
}

/// A comparable summary of a cookie dump: the sorted `name=value` pairs,
/// attributes stripped. Two dumps of the same session produce the same
/// fingerprint whether they came from `document.cookie` or the native cookie
/// store, which is what the dedup and the close guards compare.
pub fn fingerprint(dump: &str) -> String {
    let mut pairs: Vec<String> = dump
        .split(['\n', ';'])
        .filter_map(|segment| {
            let segment = segment.trim();
            let (name, value) = segment.split_once('=')?;
            let name = name.trim();
            if name.is_empty() || is_cookie_attribute(name) {
                return None;
            }
            let value = value.trim();
            if value.is_empty() {
                None
            } else {
                Some(format!("{name}={value}"))
            }
        })
        .collect();
    pairs.sort();
    pairs.dedup();
    pairs.join("\n")
}

/// The Set-Cookie attribute names: a segment keyed by one of these belongs
/// to the cookie before it.
fn is_cookie_attribute(key: &str) -> bool {
    matches!(
        key.to_ascii_lowercase().as_str(),
        "domain" | "path" | "expires" | "max-age" | "samesite" | "secure" | "httponly" | "partitioned" | "priority"
    )
}

/// The webview cookie store's cookies for [origins], as one full
/// `name=value; Domain=…; Path=…; Secure; HttpOnly` line per cookie.
/// Includes the HttpOnly session cookies `document.cookie` never sees.
/// `None` when the store has nothing for any origin (no session yet) or the
/// read failed.
///
/// Platform split, and it matters: wry's `cookies_for_url` is only correct
/// where the engine itself does the matching (WebView2 asks its cookie
/// manager; WebKitGTK asks libsoup). On macOS wry fetches every cookie and
/// then compares `cookie.domain() == url.domain()` as *strings* — but
/// `NSHTTPCookie.domain` carries the `Set-Cookie` attribute verbatim
/// (`.youtube.com`), which the cookie crate surfaces without the leading
/// dot, while the URL's host is `music.youtube.com`. A host never equals its
/// parent domain, so on WKWebView that filter drops every cookie a site set
/// with a `Domain=` attribute — which is YouTube's whole session: SID, the
/// `__Secure-1PSID`/`__Secure-3PSID` pair, the rotating `PSIDTS` pair,
/// `LOGIN_INFO`, SAPISID. The capture came back empty, the only reports left
/// were the shim's `document.cookie` (no HttpOnly cookies — a jar shaped like
/// that gets "signed out" answers however correct the SAPISIDHASH is), and a
/// completed sign-in never verified. So there the whole store is read with
/// [tauri::WebviewWindow::cookies] and matched with [domain_matches], the
/// rules a browser applies.
fn native_dump(window: &tauri::WebviewWindow, origins: &[(&str, &str)]) -> Option<String> {
    // One read of the full store serves every origin on the macOS path.
    #[cfg(target_os = "macos")]
    let store = window.cookies().ok();

    let mut lines = Vec::new();
    for (origin, fallback_domain) in origins {
        let Ok(url) = origin.parse::<tauri::Url>() else { continue };
        #[cfg(target_os = "macos")]
        let host = url.host_str().unwrap_or_default().trim().to_ascii_lowercase();

        #[cfg(target_os = "macos")]
        let cookies = match store.as_ref() {
            Some(all) => all
                .iter()
                // The same rule wry applies where its filter works: a secure
                // cookie rides https only, and these origins are https.
                .filter(|cookie| {
                    let secure = cookie.secure().unwrap_or(false);
                    (secure && url.scheme() == "https") || !secure
                })
                .filter(|cookie| {
                    let domain = cookie.domain().unwrap_or(fallback_domain);
                    domain_matches(domain, &host)
                })
                .cloned()
                .collect::<Vec<_>>(),
            None => Vec::new(),
        };
        #[cfg(not(target_os = "macos"))]
        let cookies = match window.cookies_for_url(url.clone()) {
            Ok(cookies) => cookies,
            Err(_) => continue,
        };

        for cookie in &cookies {
            let name = cookie.name().trim();
            let value = cookie.value().trim();
            if name.is_empty() || value.is_empty() {
                continue;
            }
            let domain = cookie.domain().unwrap_or(fallback_domain);
            let path = cookie.path().unwrap_or("/");
            let mut line = format!("{name}={value}; Domain={domain}; Path={path}");
            if cookie.secure().unwrap_or(false) {
                line.push_str("; Secure");
            }
            if cookie.http_only().unwrap_or(false) {
                line.push_str("; HttpOnly");
            }
            lines.push(line);
        }
    }
    if lines.is_empty() {
        None
    } else {
        Some(lines.join("\n"))
    }
}

/// RFC 6265 §5.1.4 domain-match, the way a browser decides which cookies a
/// host receives: an exact match, or the host ending in the cookie's domain
/// at a dot — `music.youtube.com` matches `.youtube.com` and itself, never
/// `notyoutube.com`. This is the matching `cookies_for_url` stands in for on
/// the engines that do it natively (and gets wrong on macOS, see
/// [native_dump]).
#[cfg(target_os = "macos")]
fn domain_matches(cookie_domain: &str, host: &str) -> bool {
    let domain = cookie_domain.trim().trim_start_matches('.').trim_end_matches('.').to_ascii_lowercase();
    let host = host.trim().to_ascii_lowercase();
    if domain.is_empty() || host.is_empty() {
        return false;
    }
    if host == domain {
        return true;
    }
    host.len() > domain.len()
        && host.ends_with(&domain)
        && host.as_bytes()[host.len() - domain.len() - 1] == b'.'
}

/// Whether [url]'s host belongs to one of [suffixes] — an exact match or a
/// sub-domain of one, the way [kind_for_url] matches.
fn on_service_page(url: &Result<tauri::Url, tauri::Error>, suffixes: &[&str]) -> bool {
    let Ok(url) = url.as_ref() else { return false };
    let Some(host) = url.host_str() else { return false };
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    suffixes
        .iter()
        .any(|suffix| host == *suffix || host.ends_with(&format!(".{suffix}")))
}

/// One background thread polls the agent window's native cookie store for as
/// long as the app runs — cheap when the window is absent, and the only
/// source of the HttpOnly half of YouTube's session. It never runs on the
/// main thread: like every cross-webview dispatch on Windows, that deadlocks
/// the event loop. Reports go through the same [handle_report] the shim's
/// IPC uses, so dedup and the close guards see one stream.
///
/// Each service is harvested only while the window's page is on that
/// service's hosts (see YT_PAGE_HOSTS): the persistent webview store keeps
/// every session the engine has ever held, and reading it for a window that
/// is signing into something else reports a stale foreign session — which is
/// what closed the freshly opened sign-in window on macOS.
static CAPTURE_THREAD: AtomicBool = AtomicBool::new(false);

pub fn start_capture(app: &AppHandle) {
    if CAPTURE_THREAD.swap(true, Ordering::SeqCst) {
        return;
    }
    let app = app.clone();
    let spawned = std::thread::Builder::new()
        .name("agent-cookie-capture".into())
        .spawn(move || loop {
            std::thread::sleep(Duration::from_millis(1500));
            let Some(window) = app.get_webview_window("agent") else {
                continue;
            };
            let page = window.url();
            if on_service_page(&page, YT_PAGE_HOSTS) {
                if let Some(dump) = native_dump(&window, YT_CAPTURE_ORIGINS) {
                    let _ = tauri::async_runtime::block_on(handle_report(&app, "yt", &dump));
                }
            }
            if on_service_page(&page, SPOTIFY_PAGE_HOSTS) {
                if let Some(dump) = native_dump(&window, SPOTIFY_CAPTURE_ORIGINS) {
                    let _ = tauri::async_runtime::block_on(handle_report(&app, "spotify", &dump));
                }
            }
        });
    if spawned.is_err() {
        CAPTURE_THREAD.store(false, Ordering::SeqCst);
    }
}

/// Opens the sign-in window for [kind] at [url] (or the service's own entry
/// page). An existing agent window is navigated instead of rebuilt — the shim
/// derives the service from the origin, so the window can move between
/// Google, Spotify and Discord targets freely.
///
/// Only ever called from `async` commands or spawned tasks: `build()` on the
/// main thread deadlocks WebView2 on Windows (the white window, the frozen
/// app the report opened with).
pub fn open_signin(app: &AppHandle, kind: AgentKind, url: Option<String>) {
    let target = url.unwrap_or_else(|| kind.default_url().to_string());
    let parsed: tauri::Url = match target.parse() {
        Ok(url) => url,
        Err(_) => return,
    };

    // Discord's token lives in the page's localStorage — reachable only from
    // the page (the shim), so its baseline is the app's copy. YouTube's and
    // Spotify's are taken from the window's own store below, once it exists.
    if let Some(state) = app.try_state::<AppState>() {
        let discord_token = state
            .storage
            .get_one("discord.account")
            .and_then(|account| {
                account
                    .get("token")
                    .and_then(serde_json::Value::as_str)
                    .map(str::to_string)
            })
            .unwrap_or_default();
        *state.agent.discord_at_open.lock().unwrap() = discord_token;
        *state.agent.yt_seen.lock().unwrap() = None;
    }

    // Reuse the window when there is one: building a second window with the
    // same label fails, and closing + rebuilding races the close.
    if let Some(existing) = app.get_webview_window("agent") {
        let navigated = existing.navigate(parsed.clone()).is_ok();
        if navigated {
            let _ = existing.set_title(kind.title());
            let _ = existing.show();
            let _ = existing.unminimize();
            let _ = existing.set_focus();
            note_session_at_open(app, kind);
            start_capture(app);
            return;
        }
        let _ = existing.close();
    }

    #[allow(unused_mut)]
    let mut builder = WebviewWindowBuilder::new(app, "agent", WebviewUrl::External(parsed))
        .title(kind.title())
        .inner_size(460.0, 680.0)
        .min_inner_size(360.0, 480.0)
        .user_agent(&*crate::services::http::chrome_user_agent())
        .initialization_script(agent_script())
        .initialization_script(CHROME_SPOOF);
    // Same WebView2 argument set as the main window: WebView2 only shares one
    // browser process between webviews whose environments agree, and a
    // second process for a differing arg set is memory spent on nothing —
    // worse, the environment creation refuses it outright.
    #[cfg(target_os = "windows")]
    {
        builder = builder.additional_browser_args(crate::platform::windows::BROWSER_ARGS);
    }
    let _ = builder
        // The shim must exist in every document the flow lands on; some
        // engines only honor initialization scripts for the first navigation,
        // so re-eval both on every load (they are idempotent).
        .on_page_load(|window, payload| {
            if payload.event() == tauri::webview::PageLoadEvent::Started {
                let _ = window.eval(agent_script());
                let _ = window.eval(CHROME_SPOOF);
            }
        })
        .build();
    note_session_at_open(app, kind);
    start_capture(app);
}

/// Baselines the session the agent window ALREADY holds for [kind], read
/// straight from the window's own webview store at open time — see
/// [AgentState] for why anything read earlier is the wrong source. Must run
/// after the window exists (both of open_signin's paths call it then). The
/// store read is page-independent, so a navigate() that has not landed yet
/// changes nothing about it.
fn note_session_at_open(app: &AppHandle, kind: AgentKind) {
    let Some(state) = app.try_state::<AppState>() else {
        return;
    };
    let origins = match kind {
        AgentKind::Yt => YT_CAPTURE_ORIGINS,
        AgentKind::Spotify => SPOTIFY_CAPTURE_ORIGINS,
        // Nothing to read natively for a token in localStorage.
        AgentKind::Discord => return,
    };
    let Some(window) = app.get_webview_window("agent") else {
        return;
    };
    let dump = native_dump(&window, origins);
    match kind {
        AgentKind::Yt => {
            *state.agent.yt_at_open.lock().unwrap() = identity_cookies(dump.as_deref().unwrap_or(""));
        }
        AgentKind::Spotify => {
            *state.agent.spotify_at_open.lock().unwrap() = dump
                .and_then(|dump| cookie_value(&dump, "sp_dc"))
                .unwrap_or_default();
        }
        AgentKind::Discord => {}
    }
}

/// What a report carries: a cookie dump (native lines or `document.cookie`),
/// or Discord's token. The window closes only when the service has *verified*
/// a session the window was not opened with — a mid-flow report (or a plain
/// restatement of the session the window already held) leaves it up.
pub async fn handle_report(app: &AppHandle, kind: &str, payload: &str) -> Result<(), String> {
    let state = app.state::<AppState>();
    match kind {
        "yt" => {
            if payload.contains("SAPISID") {
                let mark = fingerprint(payload);
                {
                    let mut seen = state.agent.yt_seen.lock().unwrap();
                    if seen.as_deref() == Some(mark.as_str()) {
                        // The same session, reported again by the next poll —
                        // nothing new for the services to re-read.
                        return Ok(());
                    }
                    *seen = Some(mark.clone());
                }
                let http = state.http.clone();
                yt_auth::invalidate_accounts(app);
                let fresh = yt_auth::auth_state(app, &http, true).await.map_err(|error| error.message)?;
                let _ = app.emit(
                    "bitchord-bridge:event",
                    json!({ "event": "yt.authState", "data": fresh }),
                );
                // The window's job is done once the app accepted a session
                // the window did not already hold: the user signed in or
                // switched accounts. A "signed out" answer (mid-flow, or the
                // report raced YouTube's own session setup) leaves the window
                // up for the next poll — and so does a report of the session
                // the window opened with (see [identity_unchanged]): the
                // window stays put for the account the user may still want
                // to switch.
                let at_open = state.agent.yt_at_open.lock().unwrap().clone();
                let unchanged = identity_unchanged(&at_open, payload);
                if fresh.signed_in && !unchanged {
                    if let Some(window) = app.get_webview_window("agent") {
                        let _ = window.close();
                    }
                }
            }
        }
        "spotify" => {
            if let Some(sp_dc) = cookie_value(payload, "sp_dc") {
                // Same guard as yt: a report of the session the window was
                // opened with is not a sign-in, and must not close it.
                let changed = *state.agent.spotify_at_open.lock().unwrap() != sp_dc;
                if changed {
                    spotify::invalidate_session(app);
                    spotify::refresh_and_broadcast(app).await;
                    if let Some(window) = app.get_webview_window("agent") {
                        let _ = window.close();
                    }
                }
            }
        }
        "discord" => {
            let token = payload.trim().to_string();
            if !token.is_empty() && *state.agent.discord_at_open.lock().unwrap() != token {
                match discord::adopt_token(app, &token).await {
                    Ok(()) => {
                        if let Some(window) = app.get_webview_window("agent") {
                            let _ = window.close();
                        }
                    }
                    Err(error) => {
                        log::warn!("BitChord: Discord connect failed: {}", error.message);
                    }
                }
            }
        }
        _ => {}
    }
    Ok(())
}

/// The value of [name] in a cookie dump, if present — both dump shapes work,
/// since attribute segments never carry a cookie's value.
fn cookie_value(dump: &str, name: &str) -> Option<String> {
    for segment in dump.split(['\n', ';']) {
        let Some((key, value)) = segment.trim().split_once('=') else { continue };
        if key.trim().eq_ignore_ascii_case(name) && !value.trim().is_empty() {
            return Some(value.trim().to_string());
        }
    }
    None
}

/// The sign-in window does not outlive the player (Electron's 'closed'
/// handler closed the sign-in windows along with it).
pub fn close_agent(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("agent") {
        let _ = window.close();
    }
}
