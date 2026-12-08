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

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            platform::windows::show_main_window(app);
        }))
        .plugin(tauri_plugin_opener::init())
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
        ])
        .setup(|app| {
            let handle = app.handle().clone();
            let _ = paths::ensure_app_folders();
            let dist = paths::web_dist_dir(handle.path().resource_dir().ok().as_deref());
            let (proxy, callbacks) = tauri::async_runtime::block_on(proxy::start(dist))?;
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
                    platform::memory::release_page_memory(window.app_handle());
                }
            }
            WindowEvent::Resized(_) => {
                if window.label() == "main" {
                    platform::windows::broadcast_window_state(window.app_handle());
                }
            }
            WindowEvent::Destroyed => {
                let label = window.label().to_string();
                if label != "main" {
                    crate::platform::signin::close_window(window.app_handle(), &label);
                } else {
                    let app = window.app_handle();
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

/// Polls the two session cookies, as Electron's `cookies.onChanged` did.
async fn watch_cookies(app: tauri::AppHandle) {
    let mut last_sapisid: Option<String> = None;
    let mut last_sp_dc: Option<String> = None;
    let mut pending_yt = false;
    let mut pending_spotify = false;
    loop {
        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
        let Some(window) = app.get_webview_window("main") else {
            continue;
        };
        let sapisid = window
            .cookies_for_url("https://music.youtube.com/".parse().expect("a url"))
            .ok()
            .and_then(|cookies| {
                cookies
                    .into_iter()
                    .find(|cookie| cookie.name() == "SAPISID")
                    .map(|cookie| cookie.value().to_string())
            });
        let sp_dc = window
            .cookies_for_url("https://open.spotify.com/".parse().expect("a url"))
            .ok()
            .and_then(|cookies| {
                cookies
                    .into_iter()
                    .find(|cookie| cookie.name() == "sp_dc")
                    .map(|cookie| cookie.value().to_string())
            });
        if sapisid != last_sapisid {
            last_sapisid = sapisid;
            pending_yt = true;
        }
        if sp_dc != last_sp_dc {
            last_sp_dc = sp_dc;
            pending_spotify = true;
        }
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
