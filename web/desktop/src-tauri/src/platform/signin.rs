//! Sign-in windows for Google (YouTube Music), Spotify and Discord. They share
//! the app's webview profile, so the cookies a sign-in leaves behind are the
//! ones the bridge reads, and they never reach the page.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use tauri::{AppHandle, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder};

/// How a host is matched, exactly as Electron's windows.ts regexes did:
/// google/youtube/gstatic and their subdomains; spotify's account and open
/// hosts alone; spotify.com and discord.com with `www.` only.
enum HostRule {
    /// `host` and any `*.host`.
    Subdomains(&'static str),
    /// The host alone.
    Exact(&'static str),
    /// The host and `www.host`.
    WwwOnly(&'static str),
}

const IN_APP_HOSTS: [HostRule; 7] = [
    HostRule::Subdomains("google.com"),
    HostRule::Subdomains("youtube.com"),
    HostRule::Subdomains("gstatic.com"),
    HostRule::Exact("accounts.spotify.com"),
    HostRule::Exact("open.spotify.com"),
    HostRule::WwwOnly("spotify.com"),
    HostRule::WwwOnly("discord.com"),
];

pub fn opens_in_app(url: &str) -> bool {
    let Ok(parsed) = url::Url::parse(url) else {
        return false;
    };
    if parsed.scheme() != "https" {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    let host = host.trim_end_matches('.').to_ascii_lowercase();
    IN_APP_HOSTS.iter().any(|rule| match rule {
        HostRule::Subdomains(base) => {
            host == *base
                || host
                    .strip_suffix(base)
                    .map(|rest| rest.ends_with('.'))
                    .unwrap_or(false)
        }
        HostRule::Exact(base) => host == *base,
        HostRule::WwwOnly(base) => {
            host == *base || host == format!("www.{base}")
        }
    })
}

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

static WINDOW_COUNTER: AtomicUsize = AtomicUsize::new(0);
static WINDOWS: std::sync::OnceLock<
    std::sync::Mutex<std::collections::HashMap<String, WebviewWindow>>,
> = std::sync::OnceLock::new();

fn windows_map() -> &'static std::sync::Mutex<std::collections::HashMap<String, WebviewWindow>> {
    WINDOWS.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

fn next_label() -> String {
    format!(
        "sign-in-{}",
        WINDOW_COUNTER.fetch_add(1, Ordering::Relaxed)
    )
}

/// A sign-in window's finish line: when the service has set its session cookie.
struct Finish {
    start: &'static str,
    cookie_url: &'static str,
    cookie_name: &'static str,
}

const FINISHES: [Finish; 2] = [
    Finish {
        start: "https://accounts.google.com/",
        cookie_url: "https://music.youtube.com/",
        cookie_name: "SAPISID",
    },
    Finish {
        start: "https://accounts.spotify.com/",
        cookie_url: "https://open.spotify.com/",
        cookie_name: "sp_dc",
    },
];

fn finish_for(url: &str) -> Option<&'static Finish> {
    FINISHES.iter().find(|finish| url.starts_with(finish.start))
}

/// Opens `url` in a window that shares the app's session.
pub fn open_browser_window(app: &AppHandle, url: &str) -> tauri::Result<()> {
    let label = next_label();
    let app_for_popups = app.clone();
    let label_for_popups = label.clone();
    let window = WebviewWindowBuilder::new(
        app,
        &label,
        WebviewUrl::External(url.parse().map_err(tauri::Error::InvalidUrl)?),
    )
    .title("BitChord")
    .inner_size(520.0, 760.0)
    .on_new_window(move |url, _features| {
        let app = app_for_popups.clone();
        let url = url.to_string();
        if opens_in_app(&url) {
            // Popups inside a sign-in (Google's account chooser, "Continue
            // with…") stay in this window, as Electron's did.
            let parsed: tauri::Url = match url.parse() {
                Ok(parsed) => parsed,
                Err(_) => return tauri::webview::NewWindowResponse::Deny,
            };
            if let Some(window) = app.get_webview_window(&label_for_popups) {
                let _ = window.navigate(parsed);
            } else {
                let _ = open_browser_window(&app, &url);
            }
        } else {
            open_external(&app, &url);
        }
        tauri::webview::NewWindowResponse::Deny
    })
    .build()?;
    let _ = window.show();

    if let Ok(mut windows) = windows_map().lock() {
        windows.insert(label.clone(), window.clone());
    }

    if let Some(finish) = finish_for(url) {
        let app = app.clone();
        let label = label.clone();
        let cookie_url = finish.cookie_url.to_string();
        let cookie_name = finish.cookie_name.to_string();
        tauri::async_runtime::spawn(async move {
            let deadline = tokio::time::Instant::now() + Duration::from_secs(15 * 60);
            while tokio::time::Instant::now() < deadline {
                if app.get_webview_window(&label).is_none() {
                    return;
                }
                let found = app
                    .get_webview_window(&label)
                    .and_then(|window| {
                        window
                            .cookies_for_url(cookie_url.parse().ok()?)
                            .ok()
                    })
                    .map(|cookies| {
                        cookies
                            .iter()
                            .any(|cookie| cookie.name() == cookie_name && !cookie.value().is_empty())
                    })
                    .unwrap_or(false);
                if found {
                    if let Some(window) = app.get_webview_window(&label) {
                        let _ = window.close();
                    }
                    if let Ok(mut windows) = windows_map().lock() {
                        windows.remove(&label);
                    }
                    return;
                }
                tokio::time::sleep(Duration::from_millis(500)).await;
            }
        });
    }
    Ok(())
}

/// The page's "Sign in to Spotify" button.
pub fn open_spotify_sign_in(app: &AppHandle) -> tauri::Result<()> {
    open_browser_window(
        app,
        "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F",
    )
}

/// The windows the bridge's `browser.tabs` saw.
pub fn windows(_app: &AppHandle) -> Vec<(String, String)> {
    windows_map()
        .lock()
        .map(|windows| {
            windows
                .iter()
                .filter_map(|(label, window)| {
                    window.url().ok().map(|url| (label.clone(), url.to_string()))
                })
                .collect()
        })
        .unwrap_or_default()
}

pub fn close_window(_app: &AppHandle, label: &str) {
    if let Ok(mut windows) = windows_map().lock() {
        if let Some(window) = windows.remove(label) {
            let _ = window.close();
        }
    }
}

/// Every sign-in window goes: the player window has closed (Electron's
/// 'closed' handler closed them along with it).
pub fn close_all_windows(_app: &AppHandle) {
    if let Ok(mut windows) = windows_map().lock() {
        for (_, window) in windows.drain() {
            let _ = window.close();
        }
    }
}
