//! The desktop app's build script.
//!
//! The commands the page's compatibility layer calls are registered in the
//! application ACL manifest, so capabilities can grant them (the page lives on
//! the loopback server's origin, which Tauri sees as a remote URL —
//! capabilities/default.json grants `__app__:default` to it).

fn main() {
    tauri_build::try_build(
        tauri_build::Attributes::new().app_manifest(tauri_build::AppManifest::new().commands(&[
            "bridge_call",
            "desktop_settings_get",
            "desktop_settings_set",
            "app_root",
            "downloads_save",
            "downloads_reveal",
            "config_get",
            "config_set",
            "playback_get",
            "playback_set",
            "playback_save_now",
            "thumbar_update",
            "window_state",
            "window_set_fullscreen",
            "window_minimize",
            "window_maximize",
            "window_close",
            "open_url",
            "agent_report",
        ])),
    )
    .expect("BitChord's build script should run");
}
