//! Closing the window can keep BitChord running in the system tray (the menu
//! bar on macOS), still playing; the tray icon brings it back or quits. On by
//! default; the site's Settings page turns it off.

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent, TrayIconId};
use tauri::{AppHandle, Manager};

use crate::platform::windows::show_main_window;
use crate::state::AppState;

const TRAY_ID: &str = "main-tray";

/// The tray icon for the screen's density, as Electron's nativeImage picked
/// tray.png, tray@2x.png and tray@3x.png apart.
fn tray_icon(app: &AppHandle) -> tauri::Result<tauri::image::Image<'static>> {
    let scale = app
        .get_webview_window("main")
        .and_then(|window| window.scale_factor().ok())
        .unwrap_or(1.0);
    let bytes: &[u8] = if scale >= 2.25 {
        include_bytes!("../../icons/tray@3x.png")
    } else if scale >= 1.75 {
        include_bytes!("../../icons/tray@2x.png")
    } else {
        include_bytes!("../../icons/tray.png")
    };
    tauri::image::Image::from_bytes(bytes)
}

fn build_tray(app: &AppHandle) -> tauri::Result<()> {
    let show = MenuItem::with_id(app, "show", "Show BitChord", true, None::<&str>)?;
    let separator = PredefinedMenuItem::separator(app)?;
    let quit = MenuItem::with_id(app, "quit", "Quit BitChord", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show, &separator, &quit])?;
    let icon = tray_icon(app)?;
    let tray = TrayIconBuilder::with_id(TRAY_ID)
        .icon(icon)
        .tooltip("BitChord")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "show" => show_main_window(app),
            "quit" => {
                app.state::<AppState>().set_quitting(true);
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                if cfg!(target_os = "macos") {
                    let _ = tray.show_menu();
                } else {
                    show_main_window(tray.app_handle());
                }
            }
        })
        .build(app)?;
    if let Ok(mut slot) = app.state::<AppState>().tray.lock() {
        *slot = Some(tray);
    }
    Ok(())
}

/// Reads the settings and puts up the tray icon if they ask for it.
pub fn sync_tray(app: &AppHandle) {
    let close_to_tray = app.state::<AppState>().desktop.now().close_to_tray;
    if close_to_tray {
        if app.state::<AppState>().tray.lock().map(|slot| slot.is_none()).unwrap_or(true) {
            if let Err(error) = build_tray(app) {
                log::warn!("BitChord: couldn't create the tray icon: {error}");
            }
        }
    } else if let Ok(mut slot) = app.state::<AppState>().tray.lock() {
        *slot = None;
        let _ = app.remove_tray_by_id(&TrayIconId::new(TRAY_ID));
    }
}

/// The first close-to-tray says where the app went, once (Electron's Windows
/// balloon; Tauri has none, so the tooltip says it until the window is back).
pub fn first_hide_hint(app: &AppHandle) {
    let state = app.state::<AppState>();
    if state.desktop.tray_hint_shown() {
        return;
    }
    state.desktop.mark_tray_hint_shown();
    if let Some(tray) = state.tray.lock().ok().and_then(|slot| slot.clone()) {
        let _ = tray.set_tooltip(Some(
            "BitChord is still running: music keeps playing. Click the tray icon to bring it back, right-click it to quit.",
        ));
    }
}

/// The window is back: the tooltip returns to the plain name.
pub fn reset_tooltip(app: &AppHandle) {
    if let Some(tray) = app
        .state::<AppState>()
        .tray
        .lock()
        .ok()
        .and_then(|slot| slot.clone())
    {
        let _ = tray.set_tooltip(Some("BitChord"));
    }
}
