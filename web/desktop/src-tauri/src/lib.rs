//! BitChord's desktop app: the web player (web/app's build) in a window, with
//! the companion extension's work done in Rust instead of in a browser
//! extension. The page finds it as it finds the Firefox extension, through
//! window messages (the injected script relays them over Tauri commands), so
//! the site's code is unchanged.

mod bridge;
mod commands;
mod config_store;
mod desktop_settings;
mod error;
mod paths;
mod playback_store;
mod platform;
mod proxy;
mod services;
mod state;
mod storage;

use tauri::{Manager, RunEvent, WindowEvent};

use crate::state::AppState;

/// The scripts the agent window runs on every service page it lands on: the
/// shim reports the session (cookies or Discord's token) over IPC, and the
/// chrome spoof papers over the fingerprints Google checks before serving
/// the sign-in (agent.rs).
pub const AGENT_SHIM: &str = include_str!("platform/agent_shim.js");
pub const CHROME_SPOOF: &str = include_str!("platform/chrome_spoof.js");

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            platform::windows::show_main_window(app);
        }))
        // The plugin's automatic link handling is off: it opens every
        // target="_blank" link in the system browser, which would send
        // Google's sign-in to Chrome instead of the app's own window
        // (exactly what Electron's setWindowOpenHandler existed to prevent).
        // init.js routes new windows instead, and on_navigation/
        // on_new_window in Rust are the backstop.
        .plugin(
            tauri_plugin_opener::Builder::new()
                .open_js_links_on_click(false)
                .build(),
        )
        .plugin(tauri_plugin_log::Builder::new().build())
        .invoke_handler(tauri::generate_handler![
            commands::bridge_call,
            commands::desktop_settings_get,
            commands::desktop_settings_set,
            commands::app_root,
            commands::downloads_save,
            commands::downloads_reveal,
            commands::config_get,
            commands::config_set,
            commands::playback_get,
            commands::playback_set,
            commands::playback_save_now,
            commands::thumbar_update,
            commands::window_state,
            commands::window_set_fullscreen,
            commands::window_minimize,
            commands::window_maximize,
            commands::window_close,
            commands::open_url,
            commands::agent_report,
        ])
        .setup(|app| {
            let handle = app.handle().clone();
            let _ = paths::ensure_app_folders();
            let dist = paths::web_dist_dir(handle.path().resource_dir().ok().as_deref());
            // The agent addon media is fetched with (Electron's addons.ts).
            let media_user_agent = format!(
                "BitChord/v{} (desktop; {})",
                handle.package_info().version,
                platform::process_platform()
            );
            let (proxy, callbacks) = tauri::async_runtime::block_on(proxy::start(dist, media_user_agent))?;
            log::info!("BitChord: the web player is served from {}", proxy.origin);
            app.manage(AppState::new(proxy, callbacks));

            // Restore the addon auth session, and the tray the settings ask for.
            services::addons::restore(&handle);
            platform::tray::sync_tray(&handle);
            platform::windows::create_main_window(&handle)?;
            platform::thumbar::attach(&handle);

            // Cookie changes mean a sign-in or sign-out in one of the app's
            // windows; re-read the accounts and tell the page.
            tauri::async_runtime::spawn(async move {
                watch_cookies(handle).await;
            });
            Ok(())
        })
        .on_window_event(|window, event| match event {
            WindowEvent::CloseRequested { api, .. } => {
                if window.label() != "main" {
                    return;
                }
                let state = window.state::<AppState>();
                let has_tray = state
                    .tray
                    .lock()
                    .map(|tray| tray.is_some())
                    .unwrap_or(false);
                if !state.is_quitting() && state.desktop.now().close_to_tray && has_tray {
                    api.prevent_close();
                    let _ = window.hide();
                    platform::tray::first_hide_hint(window.app_handle());
                    platform::memory::release_page_memory(window.app_handle());
                }
            }
            WindowEvent::Resized(_) => {
                if window.label() == "main" {
                    platform::windows::broadcast_window_state(window.app_handle());
                }
            }
            // Coming back to the front (restore, un-tray, focus): Windows can
            // have dropped the taskbar hover buttons, so they're put back, as
            // Electron did on 'show'/'restore'. A theme switch redraws them.
            WindowEvent::Focused(gained) => {
                if window.label() == "main" && *gained {
                    platform::thumbar::reapply(window.app_handle());
                }
            }
            WindowEvent::ThemeChanged(_) => {
                if window.label() == "main" {
                    platform::thumbar::reapply(window.app_handle());
                }
            }
            WindowEvent::Destroyed => {
                let label = window.label().to_string();
                if label != "main" {
                    // The agent window's own destruction needs no bookkeeping.
                } else {
                    let app = window.app_handle();
                    // The sign-in window doesn't outlive the player; the
                    // Discord presence comes down too (Electron's 'closed'
                    // handler).
                    crate::platform::agent::close_agent(app);
                    {
                        let app = app.clone();
                        tauri::async_runtime::spawn(async move {
                            crate::services::discord::all_pages_closed(&app).await;
                        });
                    }
                    let state = app.state::<AppState>();
                    if !state.is_quitting() && !cfg!(target_os = "macos") {
                        app.exit(0);
                    }
                }
            }
            _ => {}
        });

    let app = builder.build(tauri::generate_context!()).expect("BitChord should start");
    app.run(|handle, event| match event {
        RunEvent::Exit => {
            let state = handle.state::<AppState>();
            state.playback.flush();
            state.config.flush();
            state.storage.flush();
            platform::thumbar::dispose();
        }
        #[cfg(target_os = "macos")]
        RunEvent::Reopen { .. } => platform::windows::show_main_window(handle),
        _ => {}
    });
}

/// Polls the session cookies, as Electron's `cookies.onChanged` did: every
/// YouTube session cookie (a sign-out can rotate `SID` alone) and Spotify's
/// `sp_dc`. While the loop is awake it also notices a minimized window and
/// lets the memory the page isn't using go back to the system, as Electron's
/// 'minimize' hook did. The reads go through http::jar_cookies, whose
/// macOS path matches cookies the way a browser does (wry's own
/// `cookies_for_url` filter drops YouTube's whole session on WKWebView).
/// The agent window's sign-ins land in the same store, so this loop is the
/// backstop that keeps the page current even without a shim report.
async fn watch_cookies(app: tauri::AppHandle) {
    const YOUTUBE_COOKIES: [&str; 6] = [
        "SAPISID",
        "__Secure-3PAPISID",
        "__Secure-1PAPISID",
        "SID",
        "__Secure-1PSID",
        "__Secure-3PSID",
    ];
    let mut last_youtube: Option<String> = None;
    let mut last_sp_dc: Option<String> = None;
    let mut pending_yt = false;
    let mut pending_spotify = false;
    let mut was_minimized = false;
    loop {
        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
        let cookie = |url: &str, name: &str| -> Option<String> {
            crate::services::http::jar_cookies(&app, url)
                .into_iter()
                .find(|(cookie_name, value)| cookie_name == name && !value.is_empty())
                .map(|(_, value)| value)
        };
        // The whole YouTube set, so a rotation in any one of them is a change.
        let youtube = YOUTUBE_COOKIES
            .iter()
            .map(|name| format!("{name}={}", cookie("https://music.youtube.com/", name).unwrap_or_default()))
            .collect::<Vec<_>>()
            .join(";");
        let sp_dc = cookie("https://open.spotify.com/", "sp_dc");
        if last_youtube.as_deref() != Some(youtube.as_str()) {
            last_youtube = Some(youtube);
            pending_yt = true;
        }
        if sp_dc != last_sp_dc {
            last_sp_dc = sp_dc;
            pending_spotify = true;
        }
        // Minimized: nobody sees the page, so its memory goes back (memory.rs).
        let minimized = app
            .get_webview_window("main")
            .and_then(|window| window.is_minimized().ok())
            .unwrap_or(false);
        if minimized && !was_minimized {
            platform::memory::release_page_memory(&app);
        }
        was_minimized = minimized;
        if pending_yt || pending_spotify {
            // Signing in sets several cookies in a burst; answer the last one.
            tokio::time::sleep(std::time::Duration::from_millis(1000)).await;
            if pending_yt {
                pending_yt = false;
                let http = app.state::<AppState>().http.clone();
                services::yt_auth::refresh_and_broadcast(&app, &http).await;
            }
            if pending_spotify {
                pending_spotify = false;
                services::spotify::refresh_and_broadcast(&app).await;
            }
        }
    }
}
