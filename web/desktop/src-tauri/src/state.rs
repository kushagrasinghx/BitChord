//! Shared application state, managed by Tauri.

use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex};

use tokio::sync::broadcast;

use crate::config_store::ConfigStore;
use crate::desktop_settings::DesktopSettingsStore;
use crate::playback_store::PlaybackStore;
use crate::platform::agent::AgentState;
use crate::proxy::{Callback, ProxyInfo};
use crate::services::addons::AddonState;
use crate::services::discord::DiscordService;
use crate::services::http::Http;
use crate::services::spotify::SpotifyState;
use crate::services::yt_auth::YtState;
use crate::storage::FileStorage;

pub struct AppState {
    pub http: Arc<Http>,
    pub storage: Arc<FileStorage>,
    pub config: ConfigStore,
    pub playback: PlaybackStore,
    pub desktop: DesktopSettingsStore,
    pub proxy: ProxyInfo,
    /// Callbacks the loopback proxy's POST endpoint forwards (the old
    /// Discord sign-in reported through it; the agent shim reports over IPC
    /// now). Kept for the proxy's surface.
    #[allow(dead_code)]
    pub proxy_callbacks: broadcast::Sender<Callback>,
    pub yt: YtState,
    pub spotify: SpotifyState,
    pub discord: DiscordService,
    pub addons: AddonState,
    /// The agent window's per-open session baseline and report dedup.
    pub agent: AgentState,
    pub tray: Mutex<Option<tauri::tray::TrayIcon>>,
    pub quitting: AtomicBool,
}

impl AppState {
    pub fn new(proxy: ProxyInfo, proxy_callbacks: broadcast::Sender<Callback>) -> Self {
        Self {
            http: Arc::new(Http::new()),
            storage: Arc::new(FileStorage::open_user_data("bitchord-extension.json")),
            config: ConfigStore::new(),
            playback: PlaybackStore::new(),
            desktop: DesktopSettingsStore::open(),
            proxy,
            proxy_callbacks,
            yt: YtState::default(),
            spotify: SpotifyState::default(),
            discord: DiscordService::default(),
            addons: AddonState::default(),
            agent: AgentState::new(),
            tray: Mutex::new(None),
            quitting: AtomicBool::new(false),
        }
    }

    pub fn is_quitting(&self) -> bool {
        self.quitting.load(std::sync::atomic::Ordering::SeqCst)
    }

    pub fn set_quitting(&self, value: bool) {
        self.quitting
            .store(value, std::sync::atomic::Ordering::SeqCst);
    }
}
