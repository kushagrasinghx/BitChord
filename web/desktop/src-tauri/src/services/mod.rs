//! The bridge's services: the same method table the browser extension serves,
//! with the desktop app's own network and storage underneath.

pub mod addons;
pub mod discord;
pub mod http;
pub mod lyrics;
pub mod spotify;
pub mod yt_auth;
pub mod yt_fetch;

/// Milliseconds since the epoch, as the page's `Date.now()`.
pub fn now_ms() -> f64 {
    use std::time::{SystemTime, UNIX_EPOCH};
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64() * 1000.0)
        .unwrap_or(0.0)
}
