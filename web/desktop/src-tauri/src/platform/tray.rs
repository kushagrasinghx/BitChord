//! Closing the window can keep BitChord running in the system tray (the menu
//! bar on macOS), still playing; the tray icon brings it back or quits. On by
//! default; the site's Settings page turns it off.

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent, TrayIconId};
use tauri::{AppHandle, Manager};

use crate::platform::windows::show_main_window;
use crate::state::AppState;

const TRAY_ID: &str = "main-tray";

fn build_tray(app: &AppHandle) -> tauri::Result<()> {
    let show = MenuItem::with_id(app, "show", "Show BitChord", true, None::<&str>)?;
    let separator = PredefinedMenuItem::separator(app)?;
    let quit = MenuItem::with_id(app, "quit", "Quit BitChord", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show, &separator, &quit])?;
    let icon_bytes = include_bytes!("../../icons/tray@2x.png");
    let icon = tauri::image::Image::from_bytes(icon_bytes)?;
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
