//! Windows taskbar hover controls: Shuffle / Previous / Play-Pause / Next /
//! Repeat, drawn as anti-aliased bitmaps exactly as the Electron build drew
//! them (`web/desktop/src/thumbar.ts`). No-ops on other platforms.

use serde::Deserialize;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Repeat {
    Off,
    All,
    One,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ThumbarState {
    #[serde(default)]
    pub has_track: bool,
    #[serde(default)]
    pub playing: bool,
    #[serde(default)]
    pub has_next: bool,
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default = "default_repeat")]
    pub repeat: String,
}

fn default_repeat() -> String {
    "off".into()
}

impl ThumbarState {
    fn repeat(&self) -> Repeat {
        match self.repeat.as_str() {
            "one" => Repeat::One,
            "all" => Repeat::All,
            _ => Repeat::Off,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Glyph {
    ShuffleOff,
    ShuffleOn,
    Previous,
    Play,
    Pause,
    Next,
    RepeatOff,
    RepeatAll,
    RepeatOne,
}

const GLYPHS: [Glyph; 9] = [
    Glyph::ShuffleOff,
    Glyph::ShuffleOn,
    Glyph::Previous,
    Glyph::Play,
    Glyph::Pause,
    Glyph::Next,
    Glyph::RepeatOff,
    Glyph::RepeatAll,
    Glyph::RepeatOne,
];

const ICON_SIZE: usize = 32;

// ---- Signed-distance glyphs --------------------------------------------------------

fn clamp01(value: f64) -> f64 {
    value.clamp(0.0, 1.0)
}

fn sd_circle(px: f64, py: f64, cx: f64, cy: f64, radius: f64) -> f64 {
    ((px - cx).powi(2) + (py - cy).powi(2)).sqrt() - radius
}

fn sd_segment(px: f64, py: f64, ax: f64, ay: f64, bx: f64, by: f64) -> f64 {
    let pax = px - ax;
    let pay = py - ay;
    let bax = bx - ax;
    let bay = by - ay;
    let denominator = bax * bax + bay * bay;
    let h = if denominator > 0.0 {
        clamp01((pax * bax + pay * bay) / denominator)
    } else {
        0.0
    };
    ((pax - bax * h).powi(2) + (pay - bay * h).powi(2)).sqrt()
}

fn sd_rounded_box(
    px: f64,
    py: f64,
    cx: f64,
    cy: f64,
    half_w: f64,
    half_h: f64,
    radius: f64,
) -> f64 {
    let dx = (px - cx).abs() - (half_w - radius);
    let dy = (py - cy).abs() - (half_h - radius);
    (dx.max(0.0).powi(2) + dy.max(0.0).powi(2)).sqrt() + dx.max(dy).min(0.0) - radius
}

fn sd_triangle(
    px: f64,
    py: f64,
    ax: f64,
    ay: f64,
    bx: f64,
    by: f64,
    cx: f64,
    cy: f64,
) -> f64 {
    let e0x = bx - ax;
    let e0y = by - ay;
    let e1x = cx - bx;
    let e1y = cy - by;
    let e2x = ax - cx;
    let e2y = ay - cy;

    let v0x = px - ax;
    let v0y = py - ay;
    let v1x = px - bx;
    let v1y = py - by;
    let v2x = px - cx;
    let v2y = py - cy;

    let t0 = clamp01((v0x * e0x + v0y * e0y) / (e0x * e0x + e0y * e0y));
    let t1 = clamp01((v1x * e1x + v1y * e1y) / (e1x * e1x + e1y * e1y));
    let t2 = clamp01((v2x * e2x + v2y * e2y) / (e2x * e2x + e2y * e2y));

    let pq0x = v0x - e0x * t0;
    let pq0y = v0y - e0y * t0;
    let pq1x = v1x - e1x * t1;
    let pq1y = v1y - e1y * t1;
    let pq2x = v2x - e2x * t2;
    let pq2y = v2y - e2y * t2;

    let d2 = (pq0x * pq0x + pq0y * pq0y)
        .min(pq1x * pq1x + pq1y * pq1y)
        .min(pq2x * pq2x + pq2y * pq2y);
    let s = (e0x * e2y - e0y * e2x).signum();
    let inside = (s * (v0x * e0y - v0y * e0x))
        .min(s * (v1x * e1y - v1y * e1x))
        .min(s * (v2x * e2y - v2y * e2x));
    -d2.sqrt() * inside.signum()
}

fn sd_shuffle(px: f64, py: f64) -> f64 {
    let stroke = 1.05;
    let path_a = sd_segment(px, py, 8.5, 11.0, 12.2, 11.0)
        .min(sd_segment(px, py, 12.2, 11.0, 18.2, 19.2))
        .min(sd_segment(px, py, 18.2, 19.2, 21.8, 19.2))
        - stroke;
    let path_b = sd_segment(px, py, 8.5, 19.2, 12.2, 19.2)
        .min(sd_segment(px, py, 12.2, 19.2, 18.2, 11.0))
        .min(sd_segment(px, py, 18.2, 11.0, 21.8, 11.0))
        - stroke;
    let head_top = sd_triangle(px, py, 20.2, 8.4, 24.4, 11.0, 20.2, 13.6) - 0.35;
    let head_bottom = sd_triangle(px, py, 20.2, 16.6, 24.4, 19.2, 20.2, 21.8) - 0.35;
    path_a.min(path_b).min(head_top).min(head_bottom)
}

fn sd_repeat(px: f64, py: f64) -> f64 {
    let stroke = 1.05;
    let top_arm = sd_segment(px, py, 8.8, 15.0, 8.8, 12.4)
        .min(sd_segment(px, py, 8.8, 12.4, 10.6, 10.6))
        .min(sd_segment(px, py, 10.6, 10.6, 21.4, 10.6))
        - stroke;
    let bottom_arm = sd_segment(px, py, 23.2, 15.4, 23.2, 17.8)
        .min(sd_segment(px, py, 23.2, 17.8, 21.4, 19.6))
        .min(sd_segment(px, py, 21.4, 19.6, 10.6, 19.6))
        - stroke;
    let head_right = sd_triangle(px, py, 19.6, 8.0, 23.8, 10.6, 19.6, 13.2) - 0.35;
    let head_left = sd_triangle(px, py, 12.4, 17.0, 8.2, 19.6, 12.4, 22.2) - 0.35;
    top_arm.min(bottom_arm).min(head_right).min(head_left)
}

fn sd_repeat_one(px: f64, py: f64) -> f64 {
    let stem = sd_segment(px, py, 16.2, 13.1, 16.2, 17.2) - 0.85;
    let serif = sd_segment(px, py, 14.8, 14.1, 16.2, 13.1) - 0.75;
    stem.min(serif)
}

fn glyph_sample(glyph: Glyph, px: f64, py: f64) -> f64 {
    match glyph {
        Glyph::Play => sd_triangle(px, py, 10.5, 6.8, 24.2, 16.0, 10.5, 25.2) - 0.9,
        Glyph::Pause => sd_rounded_box(px, py, 11.4, 16.0, 2.5, 8.6, 1.1)
            .min(sd_rounded_box(px, py, 20.6, 16.0, 2.5, 8.6, 1.1)),
        Glyph::Previous => sd_rounded_box(px, py, 8.8, 16.0, 1.4, 7.6, 0.7)
            .min(sd_triangle(px, py, 23.2, 8.4, 12.2, 16.0, 23.2, 23.6) - 0.7),
        Glyph::Next => (sd_triangle(px, py, 8.8, 8.4, 19.8, 16.0, 8.8, 23.6) - 0.7)
            .min(sd_rounded_box(px, py, 23.2, 16.0, 1.4, 7.6, 0.7)),
        Glyph::ShuffleOff => sd_shuffle(px, py),
        Glyph::ShuffleOn => sd_shuffle(px, py).min(sd_circle(px, py, 16.0, 25.0, 1.4)),
        Glyph::RepeatOff => sd_repeat(px, py),
        Glyph::RepeatAll => sd_repeat(px, py).min(sd_circle(px, py, 16.0, 25.0, 1.4)),
        Glyph::RepeatOne => sd_repeat(px, py)
            .min(sd_repeat_one(px, py))
            .min(sd_circle(px, py, 16.0, 25.0, 1.4)),
    }
}

/// A premultiplied BGRA bitmap, as Windows' taskbar buttons take.
fn render_bgra(glyph: Glyph, dark: bool, size: usize) -> Vec<u8> {
    let mut buffer = vec![0u8; size * size * 4];
    let channel = if dark { 255.0 } else { 24.0 };
    let opacity = if matches!(glyph, Glyph::ShuffleOff | Glyph::RepeatOff) {
        0.52
    } else {
        1.0
    };
    for y in 0..size {
        for x in 0..size {
            let distance = glyph_sample(glyph, x as f64 + 0.5, y as f64 + 0.5);
            let coverage = clamp01(0.5 - distance / 1.15) * opacity;
            if coverage <= 0.0 {
                continue;
            }
            let alpha = (coverage * 255.0).round() as u8;
            let premultiplied = if dark {
                alpha
            } else {
                ((channel * alpha as f64) / 255.0).round() as u8
            };
            let offset = (y * size + x) * 4;
            buffer[offset] = premultiplied;
            buffer[offset + 1] = premultiplied;
            buffer[offset + 2] = premultiplied;
            buffer[offset + 3] = alpha;
        }
    }
    buffer
}

// ---- Windows integration -----------------------------------------------------------

#[cfg(target_os = "windows")]
mod win {
    use super::*;
    use std::sync::Mutex;

    use tauri::{AppHandle, Manager};
    use crate::state::AppState;
    use windows::Win32::Foundation::HWND;
    use windows::Win32::Graphics::Gdi::{CreateBitmap, DeleteObject};
    use windows::Win32::System::Com::{
        CoCreateInstance, CoInitializeEx, CLSCTX_ALL, COINIT_APARTMENTTHREADED,
    };
    use windows::Win32::Foundation::{LPARAM, LRESULT, WPARAM};
    use windows::Win32::UI::Shell::{
        DefSubclassProc, ITaskbarList3, SetWindowSubclass, TaskbarList, THBF_DISABLED,
        THBF_ENABLED, THB_FLAGS, THB_ICON, THB_TOOLTIP, THUMBBUTTON, THBN_CLICKED,
    };
    use windows::Win32::UI::WindowsAndMessaging::{
        CreateIconIndirect, DestroyIcon, HICON, ICONINFO, WM_COMMAND, WM_ENDSESSION,
    };

    const SUBCLASS_ID: usize = 0xBC01;
    static APP: std::sync::OnceLock<AppHandle> = std::sync::OnceLock::new();
    static SUBCLASSED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

    unsafe extern "system" fn subclass_proc(
        hwnd: HWND,
        message: u32,
        wparam: WPARAM,
        lparam: LPARAM,
        _subclass: usize,
        _reference: usize,
    ) -> LRESULT {
        let value = wparam.0;
        if message == WM_ENDSESSION && value != 0 {
            if let Some(app) = APP.get() {
                app.state::<AppState>().set_quitting(true);
                app.exit(0);
            }
            return LRESULT(0);
        }
        if message == WM_COMMAND && ((value >> 16) & 0xffff) as u32 == THBN_CLICKED {
            let action = match (value & 0xffff) as u32 {
                0 => "toggleShuffle",
                1 => "previous",
                2 => "togglePlay",
                3 => "next",
                4 => "cycleRepeat",
                _ => "",
            };
            if !action.is_empty() {
                if let Some(app) = APP.get() {
                    use tauri::Emitter;
                    let _ = app.emit("bitchord-playback:thumbar-action", action);
                }
            }
            return LRESULT(0);
        }
        DefSubclassProc(hwnd, message, wparam, lparam)
    }

    fn subclass(hwnd: HWND) {
        if SUBCLASSED.swap(true, std::sync::atomic::Ordering::SeqCst) {
            return;
        }
        unsafe {
            let _ = SetWindowSubclass(hwnd, Some(subclass_proc), SUBCLASS_ID, 0);
        }
    }

    struct Icons {
        dark: bool,
        icons: Vec<HICON>,
    }

    // HICON is a raw handle (*mut c_void) and is not Send by default. Access is
    // serialized through the THUMBBAR mutex and only used on the window thread.
    unsafe impl Send for Icons {}

    struct Thumbar {
        state: Option<ThumbarState>,
        icons: Option<Icons>,
        generation: u64,
    }

    static THUMBBAR: Mutex<Option<Thumbar>> = Mutex::new(None);

    fn create_icon(bgra: &[u8], size: i32) -> Option<HICON> {
        unsafe {
            let color = CreateBitmap(size, size, 1, 32, Some(bgra.as_ptr() as *const _));
            let mask_bytes = vec![0u8; ((size as usize * size as usize) / 8).max(1)];
            let mask = CreateBitmap(size, size, 1, 1, Some(mask_bytes.as_ptr() as *const _));
            let info = ICONINFO {
                fIcon: true.into(),
                xHotspot: 0,
                yHotspot: 0,
                hbmMask: mask,
                hbmColor: color,
            };
            let icon = CreateIconIndirect(&info).ok();
            let _ = DeleteObject(color.into());
            let _ = DeleteObject(mask.into());
            icon
        }
    }

    fn build_icons(dark: bool) -> Option<Icons> {
        let mut icons = Vec::with_capacity(GLYPHS.len());
        for glyph in GLYPHS {
            let bgra = render_bgra(glyph, dark, ICON_SIZE);
            icons.push(create_icon(&bgra, ICON_SIZE as i32)?);
        }
        Some(Icons { dark, icons })
    }

    fn icon_for(icons: &Icons, glyph: Glyph) -> HICON {
        let index = GLYPHS.iter().position(|g| *g == glyph).unwrap_or(0);
        icons.icons[index]
    }

    fn button(
        id: u32,
        icon: HICON,
        tooltip: &str,
        enabled: bool,
    ) -> THUMBBUTTON {
        let mut tip = [0u16; 260];
        for (slot, unit) in tip.iter_mut().zip(tooltip.encode_utf16()) {
            *slot = unit;
        }
        THUMBBUTTON {
            dwMask: THB_ICON | THB_TOOLTIP | THB_FLAGS,
            iId: id,
            iBitmap: 0,
            hIcon: icon,
            szTip: tip,
            dwFlags: if enabled { THBF_ENABLED } else { THBF_DISABLED },
        }
    }

    fn apply(app: &AppHandle, update_only: bool) -> windows::core::Result<bool> {
        let Some(window) = app.get_webview_window("main") else {
            return Ok(false);
        };
        if !window.is_visible().unwrap_or(false) {
            return Ok(false);
        }
        let hwnd: HWND = window
            .hwnd()
            .map_err(|e| windows::core::Error::new(windows::core::HRESULT(-1), e.to_string()))?;
        // Subclassing must happen on the thread that owns the window.
        // HWND is a raw handle (*mut c_void) and isn't Send; pass it as an isize.
        let hwnd_raw = hwnd.0 as isize;
        let app_for_subclass = app.clone();
        let _ = app_for_subclass.run_on_main_thread(move || {
            subclass(HWND(hwnd_raw as *mut std::ffi::c_void));
        });
        let dark = window
            .theme()
            .map(|theme| theme == tauri::Theme::Dark)
            .unwrap_or(true);

        let state = {
            let mut guard = THUMBBAR.lock().expect("thumbar lock");
            let Some(state) = guard
                .as_ref()
                .and_then(|thumbar| thumbar.state.clone())
            else {
                return Ok(false);
            };
            if guard
                .as_ref()
                .and_then(|thumbar| thumbar.icons.as_ref())
                .map(|icons| icons.dark != dark)
                .unwrap_or(true)
            {
                let icons = build_icons(dark);
                if let Some(thumbar) = guard.as_mut() {
                    if let Some(old) = thumbar.icons.take() {
                        for icon in old.icons {
                            unsafe {
                                let _ = DestroyIcon(icon);
                            }
                        }
                    }
                    thumbar.icons = icons;
                }
            }
            state
        };
        let icons = THUMBBAR
            .lock()
            .expect("thumbar lock")
            .as_ref()
            .and_then(|thumbar| thumbar.icons.as_ref())
            .map(|icons| Icons {
                dark: icons.dark,
                icons: icons.icons.clone(),
            })
            .ok_or_else(|| windows::core::Error::from(windows::core::HRESULT(0x80004005u32 as i32)))?;

        let repeat = state.repeat();
        let repeat_glyph = match repeat {
            Repeat::One => Glyph::RepeatOne,
            Repeat::All => Glyph::RepeatAll,
            Repeat::Off => Glyph::RepeatOff,
        };
        let repeat_tip = match repeat {
            Repeat::One => "Repeat: One",
            Repeat::All => "Repeat: All",
            Repeat::Off => "Repeat: Off",
        };
        let buttons = [
            button(
                0,
                icon_for(&icons, if state.shuffle { Glyph::ShuffleOn } else { Glyph::ShuffleOff }),
                if state.shuffle { "Shuffle: On" } else { "Shuffle: Off" },
                true,
            ),
            button(1, icon_for(&icons, Glyph::Previous), "Previous", state.has_track),
            button(
                2,
                icon_for(&icons, if state.playing { Glyph::Pause } else { Glyph::Play }),
                if state.playing { "Pause" } else { "Play" },
                state.has_track,
            ),
            button(3, icon_for(&icons, Glyph::Next), "Next", state.has_next),
            button(
                4,
                icon_for(&icons, repeat_glyph),
                repeat_tip,
                true,
            ),
        ];

        unsafe {
            let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
            let taskbar: ITaskbarList3 = CoCreateInstance(&TaskbarList, None, CLSCTX_ALL)?;
            taskbar.HrInit()?;
            if update_only {
                taskbar.ThumbBarUpdateButtons(hwnd, &buttons)?;
            } else {
                taskbar.ThumbBarAddButtons(hwnd, &buttons)?;
            }
        }
        Ok(true)
    }

    pub fn update(app: &AppHandle, next: ThumbarState) {
        let mut guard = THUMBBAR.lock().expect("thumbar lock");
        if guard.as_ref().and_then(|thumbar| thumbar.state.as_ref()) == Some(&next) {
            return;
        }
        let generation = guard.as_ref().map(|thumbar| thumbar.generation).unwrap_or(0) + 1;
        if guard.is_none() {
            *guard = Some(Thumbar {
                state: Some(next),
                icons: None,
                generation,
            });
        } else if let Some(thumbar) = guard.as_mut() {
            thumbar.state = Some(next);
            thumbar.generation = generation;
        }
        drop(guard);
        retry_apply(app, generation, 0, false);
    }

    fn retry_apply(app: &AppHandle, generation: u64, mut attempt: usize, mut update_only: bool) {
        let app = app.clone();
        tauri::async_runtime::spawn(async move {
            let delays = [80u64, 180, 400, 800, 1500];
            loop {
                if apply(&app, update_only).unwrap_or(false) {
                    return;
                }
                let current = THUMBBAR
                    .lock()
                    .ok()
                    .and_then(|guard| guard.as_ref().map(|thumbar| thumbar.generation));
                if current != Some(generation) {
                    return;
                }
                let Some(delay) = delays.get(attempt).copied() else {
                    return;
                };
                tokio::time::sleep(std::time::Duration::from_millis(delay)).await;
                attempt += 1;
                update_only = true;
            }
        });
    }

    pub fn dispose() {
        if let Ok(mut guard) = THUMBBAR.lock() {
            if let Some(mut thumbar) = guard.take() {
                if let Some(icons) = thumbar.icons.take() {
                    for icon in icons.icons {
                        unsafe {
                            let _ = DestroyIcon(icon);
                        }
                    }
                }
            }
        }
    }

    pub fn attach(app: &AppHandle) {
        let _ = APP.set(app.clone());
        if let Some(window) = app.get_webview_window("main") {
            if let Ok(hwnd) = window.hwnd() {
                subclass(hwnd);
            }
        }
    }

    /// Puts the last state's buttons back: Windows can drop them when the
    /// window is minimized or hidden and shown again, and a light/dark switch
    /// needs them redrawn (Electron's 'show'/'restore'/'nativeTheme' hooks).
    pub fn reapply(app: &AppHandle) {
        let has_state = THUMBBAR
            .lock()
            .ok()
            .and_then(|guard| guard.as_ref().and_then(|thumbar| thumbar.state.clone()))
            .is_some();
        if !has_state {
            return;
        }
        let app = app.clone();
        tauri::async_runtime::spawn(async move {
            // Add when the taskbar has none (it was dropped), update otherwise.
            if !apply(&app, false).unwrap_or(false) {
                let _ = apply(&app, true);
            }
        });
    }
}

#[cfg(target_os = "windows")]
pub use win::{attach, dispose, reapply, update};

#[cfg(not(target_os = "windows"))]
pub fn update(_app: &tauri::AppHandle, _state: ThumbarState) {}

#[cfg(not(target_os = "windows"))]
pub fn dispose() {}

#[cfg(not(target_os = "windows"))]
pub fn attach(_app: &tauri::AppHandle) {}

#[cfg(not(target_os = "windows"))]
pub fn reapply(_app: &tauri::AppHandle) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renders_an_opaque_play_glyph() {
        let bgra = render_bgra(Glyph::Play, true, 32);
        assert_eq!(bgra.len(), 32 * 32 * 4);
        assert!(bgra.chunks_exact(4).any(|pixel| pixel[3] > 0));
        // Premultiplied white: every visible pixel is white, not transparent.
        for pixel in bgra.chunks_exact(4) {
            if pixel[3] > 0 {
                assert_eq!(pixel[0], pixel[3]);
                assert_eq!(pixel[1], pixel[3]);
                assert_eq!(pixel[2], pixel[3]);
            }
        }
    }
}
