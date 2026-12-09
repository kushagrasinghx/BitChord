//! The main window: frameless, with the page's own title bar, and with
//! navigation kept inside the app.

use serde_json::json;
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

use crate::state::AppState;

/// The WebView2 argument set every window of the app is built with. One set
/// for all of them: WebView2 only shares one browser process between webviews
/// whose environments agree, and a second process for a differing arg set is
/// memory spent on nothing — worse, the environment creation refuses it
/// outright. The switches Electron set: a music player keeps working while it
/// is behind other windows or in the tray, and its timers keep their pace.
/// wry's own defaults (--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection)
/// are kept, as additional_browser_args replaces them.
#[cfg_attr(not(target_os = "windows"), allow(dead_code))]
pub const BROWSER_ARGS: &str = "--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection,CalculateNativeWinOcclusion \
         --disable-renderer-backgrounding --disable-backgrounding-occluded-windows \
         --disable-background-timer-throttling --js-flags=--expose-gc \
         --autoplay-policy=no-user-gesture-required";

/// A URL the app doesn't host goes to the system browser (the agent module's
/// opener, re-exported here for the two routing handlers above).
fn open_external_of(app: &AppHandle, url: &str) {
    crate::platform::agent::open_external(app, url);
}

/// Where the page lives: the loopback server in a packaged build, Vite in
/// development.
pub fn page_url(app: &AppHandle) -> String {
    if let Ok(url) = std::env::var("BITCHORD_DEV_URL") {
        if !url.trim().is_empty() {
            return url;
        }
    }
    if cfg!(debug_assertions) {
        "http://localhost:5173/".to_string()
    } else {
        format!("{}/", app.state::<AppState>().proxy.origin)
    }
}

fn page_origin(url: &str) -> String {
    url::Url::parse(url)
        .map(|parsed| parsed.origin().ascii_serialization())
        .unwrap_or_default()
}

/// The script that gives the page the desktop API and relays the bridge.
fn init_script(app: &AppHandle) -> String {
    let proxy = app.state::<AppState>().proxy.clone();
    let script = include_str!("init.js");
    script
        .replace("__BC_PROXY_ORIGIN__", &proxy.origin)
        .replace("__BC_PROXY_TOKEN__", &proxy.token)
        .replace("__BC_CALLBACK_URL__", &proxy.callback_url())
        .replace("__BC_DEV__", if cfg!(debug_assertions) { "true" } else { "false" })
        .replace(
            "__BC_PLATFORM__",
            if cfg!(target_os = "windows") {
                "win32"
            } else if cfg!(target_os = "macos") {
                "darwin"
            } else {
                "linux"
            },
        )
}

pub fn create_main_window(app: &AppHandle) -> tauri::Result<()> {
    let url = page_url(app);
    let origin = page_origin(&url);
    let script = init_script(app);
    let app_nav = app.clone();
    let app_new = app.clone();

    let builder = WebviewWindowBuilder::new(
        app,
        "main",
        WebviewUrl::External(url.parse().map_err(tauri::Error::InvalidUrl)?),
    )
    .title("BitChord")
    .inner_size(1280.0, 820.0)
    .min_inner_size(760.0, 560.0)
    .decorations(false)
    .visible(false)
    // The page saw Chromium's user agent in the Electron build; sign-in
    // windows are built without this and keep the webview's own agent, as
    // Electron's did (browserShim.ts's chromeUserAgent vs windows.ts).
    .user_agent(&*crate::services::http::chrome_user_agent());
    #[cfg(target_os = "macos")]
    let builder = builder
        .title_bar_style(tauri::TitleBarStyle::Overlay)
        .hidden_title(true);
    #[cfg(target_os = "windows")]
    let builder = builder.additional_browser_args(BROWSER_ARGS);
    #[cfg(not(target_os = "macos"))]
    let builder = {
        let icon = tauri::image::Image::from_bytes(include_bytes!("../../icons/128x128.png"))?;
        builder.icon(icon)?
    };
    let _window = builder
    .initialization_script(&script)
    .on_navigation(move |url| {
        if url.origin().ascii_serialization() == origin {
            return true;
        }
        let url = url.to_string();
        // Sign-in hosts open in the app's agent window, everything else in
        // the system browser. The routing itself is spawned: this handler
        // runs on the main thread, and building a webview window here
        // deadlocks WebView2 on Windows — the same rules open_url follows.
        match crate::platform::agent::kind_for_url(&url) {
            Some(kind) => {
                let app = app_nav.clone();
                tauri::async_runtime::spawn(async move {
                    crate::platform::agent::open_signin(&app, kind, Some(url));
                });
            }
            None => open_external_of(&app_nav, &url),
        }
        false
    })
    .on_page_load(|window, payload| {
        if payload.event() == tauri::webview::PageLoadEvent::Finished {
            let _ = window.show();
        }
    })
    .on_new_window(move |url, _features| {
        let url = url.to_string();
        // Same routing and the same deadlock rules as on_navigation: the
        // window is built in a spawned task, this handler only denies.
        match crate::platform::agent::kind_for_url(&url) {
            Some(kind) => {
                let app = app_new.clone();
                tauri::async_runtime::spawn(async move {
                    crate::platform::agent::open_signin(&app, kind, Some(url));
                });
            }
            None => open_external_of(&app_new, &url),
        }
        tauri::webview::NewWindowResponse::Deny
    })
    .build()?;
    Ok(())
}

/// Brings the window back: from the tray, the dock, or launching BitChord again.
pub fn show_main_window(app: &AppHandle) {
    // The tray's first-hide hint (if any) is done with.
    crate::platform::tray::reset_tooltip(app);
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    } else {
        let _ = create_main_window(app);
    }
}

/// The page's `desktop.window.state()` answer.
pub fn window_state(app: &AppHandle) -> serde_json::Value {
    let (maximized, fullscreen) = app
        .get_webview_window("main")
        .map(|window| {
            (
                window.is_maximized().unwrap_or(false),
                window.is_fullscreen().unwrap_or(false),
            )
        })
        .unwrap_or((false, false));
    json!({ "maximized": maximized, "fullscreen": fullscreen })
}

/// Tells the page when the window enters or leaves full screen or is maximised,
/// so the full-screen player can keep its own toggle in step.
pub fn broadcast_window_state(app: &AppHandle) {
    let _ = app.emit("bitchord-desktop:window-state", window_state(app));
}

/// The page's `desktop.window.setFullScreen`.
pub fn set_fullscreen(app: &AppHandle, on: bool) -> bool {
    let Some(window) = app.get_webview_window("main") else {
        return false;
    };
    let _ = window.set_fullscreen(on);
    broadcast_window_state(app);
    window.is_fullscreen().unwrap_or(false)
}

pub fn minimize(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.minimize();
    }
}

pub fn toggle_maximize(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        if window.is_maximized().unwrap_or(false) {
            let _ = window.unmaximize();
        } else {
            let _ = window.maximize();
        }
        broadcast_window_state(app);
    }
}

pub fn close(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.close();
    }
}
