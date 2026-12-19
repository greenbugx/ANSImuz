use std::{
    cell::Cell,
    collections::VecDeque,
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
pub const MAX_HISTORY_SIZE: usize = 100;
pub const PREFETCH_REORDER_DEBOUNCE: Duration = Duration::from_millis(350);
pub const PREVIEW_ARTWORK_DEBOUNCE: Duration = Duration::from_millis(180);

use crate::config::Settings;
use crate::music::{PlaybackSource, PlaylistResponse, PrefetchResolveResponse, Track};
use crate::playback::Repeat;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Type,
    Nav,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ListFocus {
    Search,
    Queue,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum QuitChoice {
    Yes,
    No,
}

#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub enum PlaybackState {
    #[default]
    Stopped,
    Resolving {
        track: Track,
        source: PlaybackSource,
        active: Option<Box<PlaybackState>>,
    },
    Playing {
        track: Track,
    },
    Paused {
        track: Track,
    },
}

impl PlaybackState {
    pub fn current_track(&self) -> Option<&Track> {
        match self {
            PlaybackState::Playing { track } | PlaybackState::Paused { track } => Some(track),
            PlaybackState::Resolving { active, .. } => {
                active.as_ref().and_then(|a| a.current_track())
            }
            PlaybackState::Stopped => None,
        }
    }

    pub fn current_track_mut(&mut self) -> Option<&mut Track> {
        match self {
            PlaybackState::Playing { track } | PlaybackState::Paused { track } => Some(track),
            PlaybackState::Resolving { active, .. } => {
                active.as_mut().and_then(|a| a.current_track_mut())
            }
            PlaybackState::Stopped => None,
        }
    }

    pub fn pending_track(&self) -> Option<&Track> {
        match self {
            PlaybackState::Resolving { track, .. } => Some(track),
            _ => None,
        }
    }

    pub fn is_playing(&self) -> bool {
        match self {
            PlaybackState::Playing { .. } => true,
            PlaybackState::Resolving { active, .. } => {
                active.as_ref().is_some_and(|a| a.is_playing())
            }
            _ => false,
        }
    }

    pub fn is_paused(&self) -> bool {
        match self {
            PlaybackState::Paused { .. } => true,
            PlaybackState::Resolving { active, .. } => {
                active.as_ref().is_some_and(|a| a.is_paused())
            }
            _ => false,
        }
    }

    pub fn is_resolving(&self) -> bool {
        matches!(self, PlaybackState::Resolving { .. })
    }

    pub fn is_stopped(&self) -> bool {
        matches!(self, PlaybackState::Stopped)
    }
}

#[derive(Clone, Debug)]
pub struct QueueEntry {
    pub id: u64,
    pub track: Track,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PrefetchSlot {
    pub entry_id: u64,
    pub track: Track,
    pub direct_stream_url: Option<String>,
}

/// What the bottom-right preview panel should render for the focused list (`Search` or `Queue`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum SearchPreviewState<'a> {
    Disabled,
    Idle,
    NoResults,
    QueueEmpty,
    Searching,
    SameAsActive(&'a Track),
    Track(&'a Track),
}

/// Anchors failure recovery to the queue item following a failed queued entry
/// so failures in the middle of the queue never jump back to index `0`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct QueueFailureFallback {
    pub pos: usize,
    pub next_entry_id: Option<u64>,
}

pub struct App {
    pub mode: Mode,
    pub list_focus: ListFocus,
    pub query: String,
    pub last_query: String,
    pub tracks: Vec<Track>,
    pub selected: usize,
    pub search_scroll_offset: Cell<usize>,
    pub playing: Option<usize>,
    pub shuffle: bool,
    pub repeat: Repeat,
    rng_state: u64,
    pub loading: bool,
    pub volume: u8,
    pub status: String,
    status_at: Option<Instant>,
    pub settings: Settings,
    pub settings_open: bool,
    pub settings_cursor: usize,
    pub lyrics_open: bool,
    pub should_quit: bool,
    pub quit_dialog_open: bool,
    pub quit_dialog_choice: QuitChoice,
    pub about_open: bool,
    pub command_palette_open: bool,
    pub command_palette_query: String,
    pub command_palette_cursor: usize,
    pub resolve_generation: u64,
    pub playback_generation: u64,
    pub search_generation: u64,
    pub playlist_generation: u64,
    pub playlist_tx: Option<std::sync::mpsc::Sender<PlaylistResponse>>,
    pub clipboard_tx: Option<std::sync::mpsc::Sender<String>>,
    pub clipboard_in_flight: bool,
    pub queue: Vec<QueueEntry>,
    pub queue_selected: usize,
    pub queue_scroll_offset: Cell<usize>,
    pub next_queue_id: u64,
    pub pending_queue_entry_id: Option<u64>,
    pub queue_failure_fallback: Option<QueueFailureFallback>,
    pub history: VecDeque<Track>,
    pub playback_state: PlaybackState,
    pub current_position: Option<Duration>,
    pub seek_sync: Option<(Instant, f64, f64)>,
    pub discord_worker: Option<crate::discord::DiscordWorker>,
    pub lyrics_state: crate::lyrics::LyricsState,
    pub lyrics_synchronizer: crate::lyrics::LyricsSynchronizer,
    pub lyrics_scroll_offset: usize,
    pub lyrics_auto_scroll: bool,
    pub lyrics_worker: Option<crate::lyrics::LyricsWorker>,
    pub prefetch_slot: Option<PrefetchSlot>,
    pub prefetch_generation: u64,
    pub active_prefetch_gen: Arc<AtomicU64>,
    pub prefetch_in_flight: Option<u64>,
    pub prefetch_due_at: Option<Instant>,
    pub prefetch_tx: Option<std::sync::mpsc::Sender<PrefetchResolveResponse>>,
    pub preview_pending_url: Option<String>,
    pub preview_settled_url: Option<String>,
    pub preview_due_at: Option<Instant>,
    pub active_direct_retried: bool,
    pub resolver_status: Option<crate::ytdlp::ResolverStatus>,
    pub limited_js_mode: bool,
    pub consecutive_resolve_failures: u32,
    pub ytdlp_update_tx: Option<std::sync::mpsc::Sender<crate::ytdlp::UpdateEvent>>,
}

impl App {
    pub fn new() -> Self {
        Self {
            mode: Mode::Nav,
            list_focus: ListFocus::Search,
            query: String::new(),
            last_query: String::new(),
            tracks: Vec::new(),
            selected: 0,
            search_scroll_offset: Cell::new(0),
            playing: None,
            shuffle: false,
            repeat: Repeat::Off,
            rng_state: SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_nanos() as u64)
                .unwrap_or(0x9E3779B97F4A7C15)
                | 1,
            loading: false,
            volume: 70,
            status: String::new(),
            status_at: None,
            settings: Settings::load(),
            settings_open: false,
            settings_cursor: 0,
            lyrics_open: false,
            quit_dialog_open: false,
            quit_dialog_choice: QuitChoice::Yes,
            should_quit: false,
            about_open: false,
            command_palette_open: false,
            command_palette_query: String::new(),
            command_palette_cursor: 0,
            resolve_generation: 0,
            playback_generation: 0,
            search_generation: 0,
            playlist_generation: 0,
            playlist_tx: None,
            clipboard_tx: None,
            clipboard_in_flight: false,
            queue: Vec::new(),
            queue_selected: 0,
            queue_scroll_offset: Cell::new(0),
            next_queue_id: 1,
            history: VecDeque::new(),
            pending_queue_entry_id: None,
            queue_failure_fallback: None,
            playback_state: PlaybackState::Stopped,
            current_position: None,
            seek_sync: None,
            discord_worker: None,
            lyrics_state: crate::lyrics::LyricsState::new(),
            lyrics_synchronizer: crate::lyrics::LyricsSynchronizer::new(),
            lyrics_scroll_offset: 0,
            lyrics_auto_scroll: true,
            lyrics_worker: None,
            prefetch_slot: None,
            prefetch_generation: 0,
            active_prefetch_gen: Arc::new(AtomicU64::new(0)),
            prefetch_in_flight: None,
            prefetch_due_at: None,
            prefetch_tx: None,
            preview_pending_url: None,
            preview_settled_url: None,
            preview_due_at: None,
            active_direct_retried: false,
            resolver_status: None,
            limited_js_mode: false,
            consecutive_resolve_failures: 0,
            ytdlp_update_tx: None,
        }
    }

    pub fn init_discord(&mut self) {
        if self.settings.discord.enabled && self.discord_worker.is_none() {
            match crate::discord::DiscordWorker::spawn_with_config(
                crate::discord::DEFAULT_CLIENT_ID,
                self.settings.discord.clone(),
            ) {
                Ok(worker) => self.discord_worker = Some(worker),
                Err(err) => self.set_status(format!("DISCORD RPC ERROR: {err}")),
            }
        }
    }

    pub fn is_discord_connected(&self) -> bool {
        self.settings.discord.enabled
            && self
                .discord_worker
                .as_ref()
                .is_some_and(|w| w.is_connected())
    }

    pub fn toggle_discord_rpc(&mut self) {
        self.settings.discord.enabled = !self.settings.discord.enabled;
        if let Err(error) = self.settings.save() {
            self.set_status(format!("SETTINGS ERROR: {error}"));
        }

        if self.settings.discord.enabled {
            if self.discord_worker.is_none() {
                match crate::discord::DiscordWorker::spawn_with_config(
                    crate::discord::DEFAULT_CLIENT_ID,
                    self.settings.discord.clone(),
                ) {
                    Ok(worker) => {
                        if let Some(track) = self.current_track() {
                            let mut info = crate::discord::PlaybackInfo::from(track)
                                .with_paused(self.is_paused());
                            if let Some(pos) = self.current_position {
                                info = info.with_position(pos);
                            }
                            let artwork =
                                crate::discord::artwork::ArtworkRequest::from_track(track);
                            worker.track_changed(info, artwork);
                        }
                        self.discord_worker = Some(worker);
                    }
                    Err(err) => {
                        self.set_status(format!("DISCORD RPC ERROR: {err}"));
                    }
                }
            }
        } else if let Some(mut worker) = self.discord_worker.take() {
            worker.clear();
            worker.shutdown();
        }
    }

    pub fn open_command_palette(&mut self) {
        self.command_palette_open = true;
        self.command_palette_query.clear();
        self.command_palette_cursor = 0;
        self.about_open = false;
    }

    pub fn close_command_palette(&mut self) {
        self.command_palette_open = false;
        self.command_palette_query.clear();
        self.command_palette_cursor = 0;
    }

    pub fn current_track(&self) -> Option<&Track> {
        self.playback_state.current_track()
    }

    pub fn current_track_mut(&mut self) -> Option<&mut Track> {
        self.playback_state.current_track_mut()
    }

    pub fn now_playing(&self) -> Option<&Track> {
        self.playback_state.current_track()
    }

    pub fn pending_track(&self) -> Option<&Track> {
        self.playback_state.pending_track()
    }

    pub fn is_playing(&self) -> bool {
        self.playback_state.is_playing()
    }

    pub fn is_paused(&self) -> bool {
        self.playback_state.is_paused()
    }

    pub fn is_resolving(&self) -> bool {
        self.playback_state.is_resolving()
    }

    pub fn playback_state(&self) -> &PlaybackState {
        &self.playback_state
    }

    pub fn set_stopped(&mut self) {
        self.playback_state = PlaybackState::Stopped;
        self.current_position = None;
        self.seek_sync = None;
        self.pending_queue_entry_id = None;
        self.playing = None;
    }

    pub fn set_resolving(&mut self, track: Track, source: PlaybackSource) {
        let active = match &self.playback_state {
            PlaybackState::Playing { track: t } => {
                Some(Box::new(PlaybackState::Playing { track: t.clone() }))
            }
            PlaybackState::Paused { track: t } => {
                Some(Box::new(PlaybackState::Paused { track: t.clone() }))
            }
            PlaybackState::Resolving { active: prev, .. } => prev.clone(),
            PlaybackState::Stopped => None,
        };

        self.playback_state = PlaybackState::Resolving {
            track,
            source,
            active,
        };
    }

    pub fn cancel_pending_resolution(&mut self) {
        self.resolve_generation = self.resolve_generation.wrapping_add(1);
        self.pending_queue_entry_id = None;

        if let PlaybackState::Resolving { active, .. } = &self.playback_state {
            self.playback_state = active
                .as_ref()
                .map(|b| *b.clone())
                .unwrap_or(PlaybackState::Stopped);
        }
    }

    pub fn cancel_loading(&mut self) {
        if self.loading {
            self.loading = false;
            self.search_generation = self.search_generation.wrapping_add(1);
            self.playlist_generation = self.playlist_generation.wrapping_add(1);
        }
    }

    pub fn finish_active_track_while_resolving(&mut self) {
        let prev_active_track = match &self.playback_state {
            PlaybackState::Resolving { active, .. } => {
                active.as_ref().and_then(|a| a.current_track()).cloned()
            }
            _ => None,
        };

        if let Some(track) = prev_active_track {
            self.push_history(track);
        }

        if let PlaybackState::Resolving { active, .. } = &mut self.playback_state {
            *active = None;
            self.playing = None;
            self.seek_sync = None;
        }
    }

    pub fn set_playing(&mut self, track: Track) {
        self.playback_state = PlaybackState::Playing { track };
        self.current_position = Some(Duration::ZERO);
        self.seek_sync = None;
        self.pending_queue_entry_id = None;
    }

    pub fn set_paused(&mut self, paused: bool) {
        if let Some(track) = self.current_track().cloned() {
            if paused {
                self.playback_state = PlaybackState::Paused { track };
            } else {
                self.playback_state = PlaybackState::Playing { track };
            }
        }
    }
    pub fn toggle_about(&mut self) {
        self.about_open = !self.about_open;
        if self.about_open {
            self.command_palette_open = false;
        }
    }

    pub fn toggle_lyrics(&mut self) {
        self.lyrics_open = !self.lyrics_open;
        if self.lyrics_open {
            self.settings_open = false;
            self.command_palette_open = false;
            self.about_open = false;
            if self.lyrics_state.status.is_idle()
                && let Some(track) = self.current_track().cloned()
                && let Some(worker) = &self.lyrics_worker
            {
                worker.fetch(track);
            }
        }
    }

    pub fn open_lyrics(&mut self) {
        self.lyrics_open = true;
        self.settings_open = false;
        self.command_palette_open = false;
        self.about_open = false;
        if self.lyrics_state.status.is_idle()
            && let Some(track) = self.current_track().cloned()
            && let Some(worker) = &self.lyrics_worker
        {
            worker.fetch(track);
        }
    }

    pub fn close_lyrics(&mut self) {
        self.lyrics_open = false;
    }

    pub fn scroll_lyrics_up(&mut self) {
        self.lyrics_auto_scroll = false;
        self.lyrics_scroll_offset = self.lyrics_scroll_offset.saturating_sub(1);
    }

    pub fn scroll_lyrics_down(&mut self) {
        self.lyrics_auto_scroll = false;
        self.lyrics_scroll_offset = self.lyrics_scroll_offset.saturating_add(1);
    }

    pub fn scroll_lyrics_page_up(&mut self) {
        self.lyrics_auto_scroll = false;
        self.lyrics_scroll_offset = self.lyrics_scroll_offset.saturating_sub(10);
    }

    pub fn scroll_lyrics_page_down(&mut self) {
        self.lyrics_auto_scroll = false;
        self.lyrics_scroll_offset = self.lyrics_scroll_offset.saturating_add(10);
    }

    pub fn resume_lyrics_auto_scroll(&mut self) {
        self.lyrics_auto_scroll = true;
    }

    pub fn handle_lyrics_event(&mut self, event: crate::lyrics::LyricsEvent) {
        // Discard responses that do not match the current playback track
        if let Some(event_track) = event.track() {
            if let Some(current_track) = self.current_track() {
                if !current_track.same_identity(event_track) {
                    return;
                }
            } else {
                return;
            }
        }

        if let crate::lyrics::LyricsEvent::Success { ref lyrics, .. } = event
            && let Some(pos) = self.current_position
        {
            self.lyrics_synchronizer.sync_position(
                self.playback_generation,
                pos.as_secs_f64(),
                None,
                lyrics,
            );
        }
        self.lyrics_state.apply_event(event);
    }

    pub fn open_quit_dialog(&mut self) {
        self.quit_dialog_open = true;
        self.quit_dialog_choice = QuitChoice::Yes;
        self.command_palette_open = false;
        self.about_open = false;
        self.settings_open = false;
        self.lyrics_open = false;
    }

    pub fn clear_preview_state(&mut self) {
        self.preview_pending_url = None;
        self.preview_settled_url = None;
        self.preview_due_at = None;
    }

    pub fn toggle_preview_window(&mut self, show_status: bool) {
        self.settings.preview_window = !self.settings.preview_window;
        if !self.settings.preview_window {
            self.clear_preview_state();
        }
        if let Err(error) = self.settings.save() {
            self.set_status(format!("SETTINGS ERROR: {error}"));
        } else if show_status {
            self.set_status(if self.settings.preview_window {
                "PREVIEW: ON"
            } else {
                "PREVIEW: OFF"
            });
        }
    }

    pub fn toggle_keybinds_window(&mut self, show_status: bool) {
        self.settings.keybinds_window = !self.settings.keybinds_window;
        if let Err(error) = self.settings.save() {
            self.set_status(format!("SETTINGS ERROR: {error}"));
        } else if show_status {
            self.set_status(if self.settings.keybinds_window {
                "KEYBINDS: ON"
            } else {
                "KEYBINDS: OFF"
            });
        }
    }

    pub fn search_preview_state(&self) -> SearchPreviewState<'_> {
        if !self.settings.preview_window {
            return SearchPreviewState::Disabled;
        }
        let current = self.current_track();
        let pending = self.pending_track();
        if current.is_none() && pending.is_none() {
            return SearchPreviewState::Idle;
        }
        let selected = match self.list_focus {
            ListFocus::Search => match self.tracks.get(self.selected) {
                Some(track) => track,
                None => {
                    return if self.loading {
                        SearchPreviewState::Searching
                    } else {
                        SearchPreviewState::NoResults
                    };
                }
            },
            ListFocus::Queue => match self.queue.get(self.queue_selected) {
                Some(entry) => &entry.track,
                None => return SearchPreviewState::QueueEmpty,
            },
        };
        if current.is_some_and(|t| selected.same_identity(t))
            || pending.is_some_and(|t| selected.same_identity(t))
        {
            SearchPreviewState::SameAsActive(selected)
        } else {
            SearchPreviewState::Track(selected)
        }
    }

    pub fn sync_preview_artwork(&mut self, can_show_preview: bool) {
        if !can_show_preview || !self.settings.preview_window {
            self.clear_preview_state();
            return;
        }

        let target_url = match self.search_preview_state() {
            SearchPreviewState::Track(track) => track
                .art_url
                .as_deref()
                .map(str::trim)
                .filter(|u| !u.is_empty())
                .map(str::to_string),
            _ => None,
        };

        let Some(url) = target_url else {
            self.clear_preview_state();
            return;
        };

        let cached_or_failed = matches!(
            crate::artwork::artwork_status(&url, crate::artwork::decode::HQ_SOURCE_SIDE),
            Some(crate::artwork::CacheEntry::Ready(_) | crate::artwork::CacheEntry::Failed { .. })
        );
        if cached_or_failed {
            self.preview_settled_url = Some(url);
            self.preview_pending_url = None;
            self.preview_due_at = None;
            return;
        }

        if self.preview_settled_url.as_deref() == Some(url.as_str()) {
            return;
        }

        if self.preview_pending_url.as_deref() != Some(url.as_str()) {
            self.preview_pending_url = Some(url);
            self.preview_due_at = Some(Instant::now() + PREVIEW_ARTWORK_DEBOUNCE);
            self.preview_settled_url = None;
            return;
        }

        if self.preview_due_at.is_some_and(|due| Instant::now() >= due) {
            self.preview_settled_url = self.preview_pending_url.take();
            self.preview_due_at = None;
        }
    }

    pub fn is_preview_artwork_ready(&self, url: &str) -> bool {
        if !self.settings.preview_window || url.trim().is_empty() {
            return false;
        }
        if self.preview_settled_url.as_deref() == Some(url) {
            return true;
        }
        matches!(
            crate::artwork::artwork_status(url, crate::artwork::decode::HQ_SOURCE_SIDE),
            Some(crate::artwork::CacheEntry::Ready(_) | crate::artwork::CacheEntry::Failed { .. })
        )
    }

    pub fn close_quit_dialog(&mut self) {
        self.quit_dialog_open = false;
    }

    pub fn apply_setting(&mut self) {
        match self.settings_cursor {
            0 => self.settings.provider = self.settings.provider.toggle(),
            1 => self.settings.audio_cache = !self.settings.audio_cache,
            2 => self.settings.art_hq = !self.settings.art_hq,
            3 => self.settings.art_palette = !self.settings.art_palette,
            4 => {
                self.toggle_preview_window(false);
                return;
            }
            5 => {
                self.toggle_keybinds_window(false);
                return;
            }
            6 => {
                self.toggle_discord_rpc();
                return;
            }
            7 => self.settings.auto_update_ytdlp = self.settings.auto_update_ytdlp.cycle(),
            _ => {
                match crate::config::clear_caches() {
                    Ok(()) => self.set_status("CACHES CLEARED"),
                    Err(error) => self.set_status(format!("CACHE ERROR: {error}")),
                }
                return;
            }
        }

        if let Err(error) = self.settings.save() {
            self.set_status(format!("SETTINGS ERROR: {error}"));
        }
    }

    pub fn set_status(&mut self, message: impl Into<String>) {
        self.status = message.into();
        self.status_at = Some(Instant::now());
    }

    pub fn apply_resolver_status(&mut self, status: &crate::ytdlp::ResolverStatus) {
        self.limited_js_mode = status.js_runtime.is_empty() || status.js_runtime == "none";
        self.resolver_status = Some(status.clone());
    }

    pub fn apply_resolver_warmup_error(&mut self, error: &str) {
        self.resolver_status = Some(crate::ytdlp::ResolverStatus {
            version: format!("unavailable ({error})"),
            bundle_age: None,
            js_runtime: "error".into(),
            js_runtime_path: None,
        });
    }

    pub fn handle_update_event(
        &mut self,
        event: crate::ytdlp::UpdateEvent,
        update_tx: Option<&std::sync::mpsc::Sender<crate::ytdlp::UpdateEvent>>,
    ) {
        match event {
            crate::ytdlp::UpdateEvent::Check(Ok(check)) => {
                if !check.update_available {
                    return;
                }
                match self.settings.auto_update_ytdlp {
                    crate::config::AutoUpdateMode::On => {
                        if let Some(tx) = update_tx {
                            crate::ytdlp::spawn_install_update(tx.clone());
                        }
                    }
                    crate::config::AutoUpdateMode::Ask => {
                        let ver = check.latest_version.as_deref().unwrap_or("update");
                        self.set_status(format!("yt-dlp {ver} available, run :update-ytdlp"));
                    }
                    crate::config::AutoUpdateMode::Off => {}
                }
            }
            crate::ytdlp::UpdateEvent::Check(Err(_)) => {}
            crate::ytdlp::UpdateEvent::Install(Ok(result)) => {
                self.set_status(result.message);
            }
            crate::ytdlp::UpdateEvent::Install(Err(err)) => {
                self.set_status(format!("UPDATE ERROR: {err}"));
            }
        }
    }

    pub fn visible_status(&self) -> String {
        if self.loading {
            return format!(" {} ", crate::artwork::loading_moons());
        }

        match self.status_at {
            Some(at) if at.elapsed() < Duration::from_secs(3) => return self.status.clone(),
            _ => {}
        }

        if self.limited_js_mode {
            return "LIMITED MODE: no JS runtime".to_string();
        }

        String::new()
    }

    pub fn move_selection(&mut self, delta: isize) {
        if self.tracks.is_empty() {
            self.selected = 0;
            return;
        }

        let len = self.tracks.len() as isize;
        self.selected = (self.selected as isize + delta).rem_euclid(len) as usize;
    }

    pub fn page_selection(&mut self, delta: isize) {
        self.selected = step_index_clamped(self.selected, self.tracks.len(), delta);
    }

    pub fn jump_selection(&mut self, to_end: bool) {
        self.selected = if to_end {
            self.tracks.len().saturating_sub(1)
        } else {
            0
        };
    }

    pub fn toggle_focus(&mut self) {
        self.list_focus = match self.list_focus {
            ListFocus::Search => ListFocus::Queue,
            ListFocus::Queue => ListFocus::Search,
        };
    }

    pub fn move_queue_selection(&mut self, delta: isize) {
        if self.queue.is_empty() {
            self.queue_selected = 0;
            return;
        }

        let len = self.queue.len() as isize;
        self.queue_selected = (self.queue_selected as isize + delta).rem_euclid(len) as usize;
    }

    pub fn page_queue_selection(&mut self, delta: isize) {
        self.queue_selected = step_index_clamped(self.queue_selected, self.queue.len(), delta);
    }

    pub fn jump_queue_selection(&mut self, to_end: bool) {
        self.queue_selected = if to_end {
            self.queue.len().saturating_sub(1)
        } else {
            0
        };
    }

    pub fn move_selected_queue_item(&mut self, delta: isize) -> bool {
        if self.queue.is_empty() {
            return false;
        }
        let current = self.queue_selected;
        let target = if delta < 0 {
            if current == 0 {
                return false;
            }
            current - 1
        } else {
            if current + 1 >= self.queue.len() {
                return false;
            }
            current + 1
        };
        self.move_queue_item(current, target)
    }

    pub fn queue_contains(&self, track: &Track) -> bool {
        self.queue.iter().any(|entry| entry.track.is_same(track))
    }

    pub fn enqueue_selected(&mut self) -> Option<u64> {
        let track = self.tracks.get(self.selected)?.clone();
        let title = track.title.clone();
        if let Some(id) = self.enqueue(track) {
            self.set_status(format!("QUEUED: {}", title));
            Some(id)
        } else {
            self.set_status("ALREADY IN QUEUE");
            None
        }
    }

    pub fn push_history(&mut self, track: Track) {
        if self.history.len() >= MAX_HISTORY_SIZE {
            self.history.pop_front();
        }
        self.history.push_back(track);
    }

    pub fn next_random(&mut self, bound: usize) -> usize {
        if bound == 0 {
            return 0;
        }
        self.rng_state ^= self.rng_state << 13;
        self.rng_state ^= self.rng_state >> 7;
        self.rng_state ^= self.rng_state << 17;

        (self.rng_state % bound as u64) as usize
    }

    pub fn push_front_queue(&mut self, track: Track) -> u64 {
        let selected_id = self.queue.get(self.queue_selected).map(|e| e.id);
        self.queue.retain(|entry| !entry.track.is_same(&track));

        let id = self.next_queue_id;
        self.next_queue_id = self.next_queue_id.wrapping_add(1);
        self.queue.insert(0, QueueEntry { id, track });

        if let Some(sel_id) = selected_id {
            if let Some(new_idx) = self.queue.iter().position(|e| e.id == sel_id) {
                self.queue_selected = new_idx;
            } else {
                self.queue_selected = (self.queue_selected + 1).min(self.queue.len() - 1);
            }
        } else {
            self.queue_selected = 0;
        }
        let prev_offset = self.queue_scroll_offset.get();
        if prev_offset > 0 {
            self.queue_scroll_offset
                .set((prev_offset + 1).min(self.queue.len().saturating_sub(1)));
        }

        self.invalidate_prefetch();
        if self.current_track().is_some() {
            self.maybe_prefetch_next();
        }

        id
    }

    pub fn shuffle_queue(&mut self) {
        let len = self.queue.len();
        if len < 2 {
            return;
        }
        for i in (1..len).rev() {
            let j = self.next_random(i + 1);
            self.queue.swap(i, j);
        }
        self.queue_selected = 0;
        self.queue_scroll_offset.set(0);
        self.invalidate_prefetch();
        if self.current_track().is_some() {
            self.maybe_prefetch_next();
        }
    }

    fn push_queue_entry(&mut self, track: Track) -> Option<u64> {
        if self.queue_contains(&track) {
            return None;
        }
        let id = self.next_queue_id;
        self.next_queue_id = self.next_queue_id.wrapping_add(1);
        self.queue.push(QueueEntry { id, track });
        Some(id)
    }

    pub fn enqueue(&mut self, track: Track) -> Option<u64> {
        let id = self.push_queue_entry(track)?;
        if self.queue.len() == 1 && self.current_track().is_some() {
            self.maybe_prefetch_next();
        }
        Some(id)
    }

    pub fn enqueue_playlist(&mut self, tracks: Vec<Track>) -> usize {
        let was_empty = self.queue.is_empty();
        let mut added = 0;
        for track in tracks {
            if self.push_queue_entry(track).is_some() {
                added += 1;
            }
        }
        if added > 0 && self.shuffle {
            self.shuffle_queue();
        } else if was_empty && !self.queue.is_empty() {
            self.queue_selected = 0;
            if self.current_track().is_some() {
                self.maybe_prefetch_next();
            }
        }
        added
    }

    pub fn remove_queue_item(&mut self, index: usize) -> Option<QueueEntry> {
        if index >= self.queue.len() {
            return None;
        }

        let entry = self.queue.remove(index);

        if self.queue.is_empty() {
            self.queue_selected = 0;
            self.queue_scroll_offset.set(0);
        } else {
            if index < self.queue_selected {
                self.queue_selected -= 1;
            } else if self.queue_selected >= self.queue.len() {
                self.queue_selected = self.queue.len() - 1;
            }
            let cur_offset = self.queue_scroll_offset.get();
            if index < cur_offset {
                self.queue_scroll_offset.set(cur_offset.saturating_sub(1));
            } else if cur_offset >= self.queue.len() {
                self.queue_scroll_offset.set(self.queue.len() - 1);
            }
        }

        if self.is_resolving() && self.pending_queue_entry_id == Some(entry.id) {
            self.cancel_pending_resolution();
            self.set_status("RESOLVE CANCELLED");
        }

        if index == 0
            || self
                .prefetch_slot
                .as_ref()
                .is_some_and(|s| s.entry_id == entry.id)
            || self.prefetch_in_flight == Some(entry.id)
        {
            self.invalidate_prefetch();
            if index == 0 {
                self.schedule_prefetch();
            }
        }

        Some(entry)
    }

    pub fn move_queue_item(&mut self, from: usize, to: usize) -> bool {
        if from >= self.queue.len() || to >= self.queue.len() {
            return false;
        }
        if from == to {
            return true;
        }

        let item = self.queue.remove(from);
        self.queue.insert(to, item);

        if self.queue_selected == from {
            self.queue_selected = to;
        } else if from < self.queue_selected && to >= self.queue_selected {
            self.queue_selected = self.queue_selected.saturating_sub(1);
        } else if from > self.queue_selected && to <= self.queue_selected {
            self.queue_selected = self.queue_selected.saturating_add(1);
        }

        if from == 0 || to == 0 {
            self.invalidate_prefetch();
            self.schedule_prefetch();
        }

        true
    }

    pub fn pop_next_queue_entry(&mut self) -> Option<QueueEntry> {
        self.remove_queue_item(0)
    }

    pub fn pop_next_queued(&mut self) -> Option<Track> {
        self.pop_next_queue_entry().map(|e| e.track)
    }

    pub fn clear_queue(&mut self) {
        self.queue.clear();
        self.queue_selected = 0;
        self.queue_scroll_offset.set(0);
        self.invalidate_prefetch();
    }

    pub fn consume_prefetch(&mut self, entry_id: u64) -> Option<PrefetchSlot> {
        if self
            .prefetch_slot
            .as_ref()
            .is_some_and(|s| s.entry_id == entry_id)
        {
            self.prefetch_slot.take()
        } else {
            None
        }
    }

    pub fn invalidate_prefetch(&mut self) {
        self.prefetch_generation = self.prefetch_generation.wrapping_add(1);
        self.active_prefetch_gen
            .store(self.prefetch_generation, Ordering::SeqCst);
        self.prefetch_slot = None;
        self.prefetch_in_flight = None;
        self.prefetch_due_at = None;
    }

    pub fn schedule_prefetch(&mut self) {
        if self.current_track().is_some() && !self.queue.is_empty() {
            self.prefetch_due_at = Some(Instant::now() + PREFETCH_REORDER_DEBOUNCE);
        } else {
            self.prefetch_due_at = None;
        }
    }

    pub fn flush_scheduled_prefetch(&mut self) {
        if let Some(due) = self.prefetch_due_at
            && Instant::now() >= due
        {
            self.prefetch_due_at = None;
            if self.current_track().is_some() {
                self.maybe_prefetch_next();
            }
        }
    }

    pub fn maybe_prefetch_next(&mut self) {
        self.prefetch_due_at = None;
        if self.prefetch_slot.is_some() {
            return;
        }
        let Some(next) = self.queue.first() else {
            return;
        };
        if self.prefetch_in_flight == Some(next.id) {
            return;
        }

        let entry_id = next.id;
        let track = next.track.clone();
        let generation = self.prefetch_generation;

        // Fast path: if metadata & stream/audio cache already have the head item,
        // avoid spawning any background extraction or network load on reorder.
        if let Some(cached_track) = crate::music::get_cached_track(&track)
            && let Some(watch_url) = cached_track.stream_url.clone()
        {
            let disk_cached = crate::playback::AudioPlayer::cached_audio(&watch_url).is_some();
            if disk_cached || !crate::ytdlp::is_youtube_watch_url(&watch_url) {
                self.prefetch_slot = Some(PrefetchSlot {
                    entry_id,
                    track: cached_track,
                    direct_stream_url: None,
                });
                return;
            }
            if let Some(cached_stream) = crate::ytdlp::get_cached_stream(&watch_url) {
                if !self.settings.audio_cache {
                    self.prefetch_slot = Some(PrefetchSlot {
                        entry_id,
                        track: cached_track,
                        direct_stream_url: Some(cached_stream.url),
                    });
                    return;
                }
                if let Some(tx) = &self.prefetch_tx {
                    let _ = tx.send(PrefetchResolveResponse {
                        prefetch_generation: generation,
                        entry_id,
                        result: Ok((cached_track, Some(cached_stream.url))),
                    });
                    return;
                }
            }
        }

        let Some(prefetch_tx) = &self.prefetch_tx else {
            return;
        };

        self.prefetch_in_flight = Some(entry_id);
        let tx = prefetch_tx.clone();
        let active_gen = Arc::clone(&self.active_prefetch_gen);

        std::thread::spawn(move || {
            if active_gen.load(Ordering::SeqCst) != generation {
                return;
            }

            let resolved_track = if !track.has_stream_url() {
                match crate::music::resolve_playable(&track) {
                    Ok(t) => t,
                    Err(e) => {
                        let _ = tx.send(PrefetchResolveResponse {
                            prefetch_generation: generation,
                            entry_id,
                            result: Err(e),
                        });
                        return;
                    }
                }
            } else {
                track
            };

            if active_gen.load(Ordering::SeqCst) != generation {
                return;
            }

            let Some(watch_url) = resolved_track.stream_url.clone() else {
                let _ = tx.send(PrefetchResolveResponse {
                    prefetch_generation: generation,
                    entry_id,
                    result: Err("No stream URL available".into()),
                });
                return;
            };

            if crate::playback::AudioPlayer::cached_audio(&watch_url).is_some() {
                let _ = tx.send(PrefetchResolveResponse {
                    prefetch_generation: generation,
                    entry_id,
                    result: Ok((resolved_track, None)),
                });
                return;
            }

            match crate::ytdlp::resolve_stream(&watch_url, true) {
                Ok(resolved_stream) => {
                    let _ = tx.send(PrefetchResolveResponse {
                        prefetch_generation: generation,
                        entry_id,
                        result: Ok((resolved_track, Some(resolved_stream.url))),
                    });
                }
                Err(_) => {
                    let _ = tx.send(PrefetchResolveResponse {
                        prefetch_generation: generation,
                        entry_id,
                        result: Ok((resolved_track, None)),
                    });
                }
            }
        });
    }
}

impl Default for App {
    fn default() -> Self {
        Self::new()
    }
}

fn step_index_clamped(current: usize, len: usize, delta: isize) -> usize {
    if len == 0 {
        return 0;
    }
    let last = len - 1;
    let next = current.min(last) as isize + delta;
    next.clamp(0, last as isize) as usize
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_playback_state_transitions() {
        let mut app = App::new();
        assert_eq!(*app.playback_state(), PlaybackState::Stopped);

        let track = Track {
            provider: "ytmusic".into(),
            track_id: None,
            title: "Test Track".into(),
            artist: "Test Artist".into(),
            album: None,
            stream_url: None,
            art_url: None,
            spotify_id: None,
            artists: vec![],
            duration_ms: None,
        };

        // Resolving from stopped
        app.set_resolving(track.clone(), PlaybackSource::SearchResult { index: 0 });
        assert_eq!(
            *app.playback_state(),
            PlaybackState::Resolving {
                track: track.clone(),
                source: PlaybackSource::SearchResult { index: 0 },
                active: None,
            }
        );
        assert!(app.is_resolving());
        assert!(app.current_track().is_none());
        assert_eq!(app.pending_track().unwrap().title, "Test Track");

        // Cancel resolution when nothing was playing -> Stopped
        app.cancel_pending_resolution();
        assert_eq!(*app.playback_state(), PlaybackState::Stopped);
        assert!(!app.is_resolving());
        assert!(app.pending_track().is_none());

        // Playing
        let mut resolved = track.clone();
        resolved.stream_url = Some("http://stream/test".into());
        app.set_playing(resolved.clone());
        assert_eq!(
            *app.playback_state(),
            PlaybackState::Playing {
                track: resolved.clone()
            }
        );
        assert_eq!(
            app.now_playing().map(|t| t.title.as_str()),
            Some("Test Track")
        );
        assert!(!app.is_paused());
        assert!(app.is_playing());

        // Resolving a second track while first is playing preserves active
        let track2 = Track {
            provider: "ytmusic".into(),
            track_id: None,
            title: "Second Track".into(),
            artist: "Second Artist".into(),
            album: None,
            stream_url: None,
            art_url: None,
            spotify_id: None,
            artists: vec![],
            duration_ms: None,
        };
        app.set_resolving(track2.clone(), PlaybackSource::SearchResult { index: 1 });
        assert!(app.is_resolving());
        // Active track is still Test Track!
        assert_eq!(
            app.now_playing().map(|t| t.title.as_str()),
            Some("Test Track")
        );
        assert_eq!(
            app.pending_track().map(|t| t.title.as_str()),
            Some("Second Track")
        );

        // Cancel restores active playing track
        app.cancel_pending_resolution();
        assert_eq!(
            *app.playback_state(),
            PlaybackState::Playing {
                track: resolved.clone()
            }
        );
        assert_eq!(
            app.now_playing().map(|t| t.title.as_str()),
            Some("Test Track")
        );

        // Paused
        app.set_paused(true);
        assert_eq!(
            *app.playback_state(),
            PlaybackState::Paused {
                track: resolved.clone()
            }
        );
        assert!(app.is_paused());
        assert!(!app.is_playing());

        // Unpaused
        app.set_paused(false);
        assert_eq!(
            *app.playback_state(),
            PlaybackState::Playing {
                track: resolved.clone()
            }
        );
        assert!(!app.is_paused());
        assert!(app.is_playing());

        // Stopped
        app.set_stopped();
        assert_eq!(*app.playback_state(), PlaybackState::Stopped);
        assert!(app.now_playing().is_none());
        assert!(!app.is_paused());
        assert!(!app.is_playing());
    }

    #[test]
    fn test_cancel_pending_resolution_invalidates_generation() {
        let mut app = App::new();
        assert_eq!(app.resolve_generation, 0);
        assert!(!app.is_resolving());
        assert!(app.pending_track().is_none());

        app.set_resolving(
            Track {
                provider: "spotify".into(),
                track_id: Some("spotify123".into()),
                title: "Test Track".into(),
                artist: "Test Artist".into(),
                album: Some("Test Album".into()),
                stream_url: None,
                art_url: None,
                spotify_id: Some("spotify123".into()),
                artists: vec!["Test Artist".into()],
                duration_ms: Some(180_000),
            },
            PlaybackSource::SearchResult { index: 0 },
        );

        assert_eq!(app.resolve_generation, 0);
        assert!(app.is_resolving());
        assert!(app.pending_track().is_some());

        app.cancel_pending_resolution();
        assert_eq!(app.resolve_generation, 1);
        assert!(!app.is_resolving());
        assert!(app.pending_track().is_none());
    }

    fn sample_track(title: &str) -> Track {
        Track {
            provider: "ytmusic".into(),
            track_id: None,
            title: title.into(),
            artist: "Sample Artist".into(),
            album: Some("Sample Album".into()),
            stream_url: Some(format!("https://example.com/{title}.mp3")),
            art_url: None,
            spotify_id: None,
            artists: vec!["Sample Artist".into()],
            duration_ms: Some(210_000),
        }
    }

    #[test]
    fn test_queue_enqueue_rejects_duplicates() {
        let mut app = App::new();
        assert!(app.queue.is_empty());
        assert_eq!(app.next_queue_id, 1);

        let id1 = app.enqueue(sample_track("Song A"));
        let id2 = app.enqueue(sample_track("Song A")); // Duplicate song must be rejected
        let id3 = app.enqueue(sample_track("Song B"));

        assert_eq!(app.queue.len(), 2);
        assert_eq!(id1, Some(1));
        assert_eq!(
            id2, None,
            "Duplicate song must return None and not be added"
        );
        assert_eq!(id3, Some(2));
        assert_eq!(app.queue[0].track.title, "Song A");
        assert_eq!(app.queue[1].track.title, "Song B");
    }

    #[test]
    fn test_queue_remove_item() {
        let mut app = App::new();
        app.enqueue(sample_track("Track 0"));
        app.enqueue(sample_track("Track 1"));
        app.enqueue(sample_track("Track 2"));

        // Out of bounds remove
        assert!(app.remove_queue_item(10).is_none());
        assert_eq!(app.queue.len(), 3);

        // Select index 2, remove index 0 (before selection)
        app.queue_selected = 2;
        let removed = app.remove_queue_item(0).unwrap();
        assert_eq!(removed.track.title, "Track 0");
        assert_eq!(app.queue.len(), 2);
        assert_eq!(app.queue[0].track.title, "Track 1");
        assert_eq!(app.queue[1].track.title, "Track 2");
        assert_eq!(
            app.queue_selected, 1,
            "Cursor should adjust down when earlier item removed"
        );

        // Remove last item while selected
        let removed = app.remove_queue_item(1).unwrap();
        assert_eq!(removed.track.title, "Track 2");
        assert_eq!(app.queue.len(), 1);
        assert_eq!(app.queue_selected, 0, "Cursor should clamp to last element");

        // Remove final remaining item
        let removed = app.remove_queue_item(0).unwrap();
        assert_eq!(removed.track.title, "Track 1");
        assert!(app.queue.is_empty());
        assert_eq!(app.queue_selected, 0);
    }

    #[test]
    fn test_queue_move_item() {
        let mut app = App::new();
        app.enqueue(sample_track("T0"));
        app.enqueue(sample_track("T1"));
        app.enqueue(sample_track("T2"));
        app.enqueue(sample_track("T3"));

        // Invalid bounds
        assert!(!app.move_queue_item(0, 10));
        assert!(!app.move_queue_item(10, 0));

        // Same index
        assert!(app.move_queue_item(1, 1));
        assert_eq!(app.queue[1].track.title, "T1");

        // Move T0 from 0 to 2: [T1, T2, T0, T3]
        app.queue_selected = 0;
        assert!(app.move_queue_item(0, 2));
        assert_eq!(app.queue[0].track.title, "T1");
        assert_eq!(app.queue[1].track.title, "T2");
        assert_eq!(app.queue[2].track.title, "T0");
        assert_eq!(app.queue[3].track.title, "T3");
        assert_eq!(
            app.queue_selected, 2,
            "Selection must follow the moved item"
        );

        // Move T3 from 3 to 0 while cursor is at 2 (T0): [T3, T1, T2, T0]
        assert!(app.move_queue_item(3, 0));
        assert_eq!(app.queue[0].track.title, "T3");
        assert_eq!(app.queue[1].track.title, "T1");
        assert_eq!(app.queue[2].track.title, "T2");
        assert_eq!(app.queue[3].track.title, "T0");
        assert_eq!(app.queue_selected, 3, "Selection on T0 should shift right");
    }

    #[test]
    fn test_queue_pop_next_queued() {
        let mut app = App::new();
        assert!(app.pop_next_queued().is_none());

        app.enqueue(sample_track("First"));
        app.enqueue(sample_track("Second"));
        app.queue_selected = 1;

        let first = app.pop_next_queued().unwrap();
        assert_eq!(first.title, "First");
        assert_eq!(app.queue.len(), 1);
        assert_eq!(app.queue_selected, 0);

        let second = app.pop_next_queued().unwrap();
        assert_eq!(second.title, "Second");
        assert!(app.queue.is_empty());
        assert_eq!(app.queue_selected, 0);

        assert!(app.pop_next_queued().is_none());
    }

    #[test]
    fn test_queue_clear() {
        let mut app = App::new();
        app.enqueue(sample_track("Song 1"));
        app.enqueue(sample_track("Song 2"));
        app.queue_selected = 1;

        app.clear_queue();
        assert!(app.queue.is_empty());
        assert_eq!(app.queue_selected, 0);
    }

    #[test]
    fn test_push_front_queue_adjusts_queue_selected() {
        let mut app = App::new();
        app.enqueue(sample_track("Track A"));
        let id_b = app.enqueue(sample_track("Track B")).unwrap();
        app.queue_selected = 1;

        assert_eq!(app.queue[app.queue_selected].id, id_b);

        app.push_front_queue(sample_track("Track C"));
        assert_eq!(app.queue.len(), 3);
        assert_eq!(app.queue[0].track.title, "Track C");
        assert_eq!(app.queue[1].track.title, "Track A");
        assert_eq!(app.queue[2].track.title, "Track B");
        assert_eq!(app.queue_selected, 2);
        assert_eq!(app.queue[app.queue_selected].id, id_b);
    }

    #[test]
    fn test_finish_active_track_while_resolving() {
        let mut app = App::new();
        let t0 = sample_track("Track 0");
        let t1 = sample_track("Track 1");
        app.set_playing(t0.clone());
        app.set_resolving(t1.clone(), PlaybackSource::SearchResult { index: 1 });
        assert!(app.is_resolving());
        assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Track 0"));

        app.finish_active_track_while_resolving();

        assert!(app.is_resolving());
        assert!(app.current_track().is_none());
        assert_eq!(app.history.len(), 1);
        assert_eq!(app.history[0].title, "Track 0");

        // Calling again does not duplicate history entry
        app.finish_active_track_while_resolving();
        assert_eq!(app.history.len(), 1);
    }

    #[test]
    fn test_prefetch_slot_consumed_on_advance() {
        let mut app = App::new();
        let track = sample_track("Track Next");
        let id = app.enqueue(track.clone()).unwrap();

        let mut resolved = track.clone();
        resolved.stream_url = Some("https://stream/track-next".into());
        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id,
            track: resolved.clone(),
            direct_stream_url: Some("https://direct/track-next".into()),
        });

        let consumed = app.consume_prefetch(id);
        assert_eq!(
            consumed,
            Some(PrefetchSlot {
                entry_id: id,
                track: resolved,
                direct_stream_url: Some("https://direct/track-next".into()),
            })
        );
        assert!(app.prefetch_slot.is_none());

        // Consuming again returns None
        assert_eq!(app.consume_prefetch(id), None);
    }

    #[test]
    fn test_prefetch_slot_ignored_if_entry_id_mismatch() {
        let mut app = App::new();
        let track = sample_track("Track Next");
        let id = app.enqueue(track.clone()).unwrap();

        let mut resolved = track;
        resolved.stream_url = Some("https://stream/track-next".into());
        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id,
            track: resolved,
            direct_stream_url: None,
        });

        // Requesting prefetch for wrong entry_id
        assert_eq!(app.consume_prefetch(id + 999), None);
        // Slot is preserved
        assert!(app.prefetch_slot.is_some());
    }

    #[test]
    fn test_prefetch_invalidated_on_remove() {
        let mut app = App::new();
        let id0 = app.enqueue(sample_track("Track 0")).unwrap();
        let _id1 = app.enqueue(sample_track("Track 1")).unwrap();

        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("Resolved Track 0"),
            direct_stream_url: None,
        });
        app.prefetch_in_flight = Some(id0);
        let generation = app.prefetch_generation;

        // Removing item at index 0 invalidates prefetch
        app.remove_queue_item(0);
        assert!(app.prefetch_slot.is_none());
        assert!(app.prefetch_in_flight.is_none());
        assert_eq!(app.prefetch_generation, generation + 1);
    }

    #[test]
    fn test_prefetch_invalidated_on_push_front() {
        let mut app = App::new();
        let id0 = app.enqueue(sample_track("Track 0")).unwrap();

        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("Resolved Track 0"),
            direct_stream_url: None,
        });
        let generation = app.prefetch_generation;

        app.push_front_queue(sample_track("New Front"));
        assert!(app.prefetch_slot.is_none());
        assert_eq!(app.prefetch_generation, generation + 1);
    }

    #[test]
    fn test_prefetch_invalidated_on_move() {
        let mut app = App::new();
        let id0 = app.enqueue(sample_track("Track 0")).unwrap();
        let _id1 = app.enqueue(sample_track("Track 1")).unwrap();

        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("Resolved Track 0"),
            direct_stream_url: None,
        });
        let generation = app.prefetch_generation;

        // Moving index 0 to 1 invalidates
        app.move_queue_item(0, 1);
        assert!(app.prefetch_slot.is_none());
        assert_eq!(app.prefetch_generation, generation + 1);
    }

    #[test]
    fn test_prefetch_invalidated_on_clear_and_shuffle() {
        let mut app = App::new();
        let id0 = app.enqueue(sample_track("Track 0")).unwrap();
        let _id1 = app.enqueue(sample_track("Track 1")).unwrap();

        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("Resolved Track 0"),
            direct_stream_url: None,
        });
        let generation = app.prefetch_generation;

        app.shuffle_queue();
        assert!(app.prefetch_slot.is_none());
        assert_eq!(app.prefetch_generation, generation + 1);

        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("Resolved Track 0"),
            direct_stream_url: None,
        });
        let generation2 = app.prefetch_generation;

        app.clear_queue();
        assert!(app.prefetch_slot.is_none());
        assert_eq!(app.prefetch_generation, generation2 + 1);
    }

    #[test]
    fn test_handle_lyrics_event_rejects_mismatched_track_and_uses_playback_generation() {
        let mut app = App::new();
        let track_a = sample_track("Song A");
        let track_b = sample_track("Song B");

        app.set_playing(track_a.clone());
        app.playback_generation = 42;
        app.resolve_generation = 999;
        app.current_position = Some(Duration::from_secs(5));

        // Event for Track B should be rejected
        let lyrics_b = Box::new(crate::lyrics::Lyrics::from_plain_text(
            Some("Song B".into()),
            Some("Artist".into()),
            "Words for Song B",
        ));
        app.handle_lyrics_event(crate::lyrics::LyricsEvent::Success {
            generation: 1,
            track: track_b,
            lyrics: lyrics_b,
        });

        assert_eq!(app.lyrics_state.status, crate::lyrics::LyricsStatus::Idle);
        assert!(app.lyrics_state.lyrics.is_none());

        // Event for Track A should be accepted and synced using playback_generation (42), not resolve_generation (999)
        let lyrics_a = Box::new(crate::lyrics::Lyrics {
            source: Some("test".into()),
            sync_type: crate::lyrics::SyncType::Line,
            title: Some("Song A".into()),
            artist: Some("Artist".into()),
            isrc: None,
            lines: vec![crate::lyrics::LyricLine::new(
                "Line",
                Some(4000),
                Some(8000),
            )],
            unavailable_reason: None,
        });
        app.handle_lyrics_event(crate::lyrics::LyricsEvent::Success {
            generation: 1,
            track: track_a,
            lyrics: lyrics_a,
        });

        assert_eq!(
            app.lyrics_state.status,
            crate::lyrics::LyricsStatus::Available
        );
        assert!(app.lyrics_state.lyrics.is_some());
        let sync_point = app.lyrics_synchronizer.current_sync_point();
        assert_eq!(sync_point.generation, 42);
        assert_eq!(sync_point.position_ms, 5000);
        assert_eq!(sync_point.active_line_index, Some(0));
    }

    #[test]
    fn test_limited_js_mode_shows_in_visible_status_when_idle() {
        let mut app = App::new();
        assert_eq!(app.visible_status(), "");

        app.apply_resolver_status(&crate::ytdlp::ResolverStatus {
            version: "2026.11.23".into(),
            bundle_age: None,
            js_runtime: "none".into(),
            js_runtime_path: None,
        });
        assert!(app.limited_js_mode);
        assert_eq!(app.visible_status(), "LIMITED MODE: no JS runtime");

        app.set_status("QUEUED: Track");
        assert_eq!(app.visible_status(), "QUEUED: Track");

        app.apply_resolver_status(&crate::ytdlp::ResolverStatus {
            version: "2026.11.23".into(),
            bundle_age: None,
            js_runtime: "bundled-quickjs".into(),
            js_runtime_path: Some("runtime/qjs.exe".into()),
        });
        assert!(!app.limited_js_mode);
    }

    #[test]
    fn test_update_event_handling_for_ask_off_and_install() {
        let mut app = App::new();
        app.settings.auto_update_ytdlp = crate::config::AutoUpdateMode::Ask;

        let check = crate::ytdlp::UpdateCheckResult {
            checked: true,
            update_available: true,
            current_version: "2026.11.23".into(),
            latest_version: Some("2026.12.01".into()),
        };
        app.handle_update_event(crate::ytdlp::UpdateEvent::Check(Ok(check.clone())), None);
        assert_eq!(app.status, "yt-dlp 2026.12.01 available, run :update-ytdlp");

        app.status.clear();
        app.settings.auto_update_ytdlp = crate::config::AutoUpdateMode::Off;
        app.handle_update_event(crate::ytdlp::UpdateEvent::Check(Ok(check)), None);
        assert_eq!(app.status, "");

        app.handle_update_event(
            crate::ytdlp::UpdateEvent::Install(Ok(crate::ytdlp::UpdateInstallResult {
                updated: true,
                version: "2026.12.01".into(),
                restart_required: true,
                message: "Updated yt-dlp to 2026.12.01. Restart ANSImuz to apply".into(),
            })),
            None,
        );
        assert!(app.status.contains("Restart ANSImuz to apply"));
    }

    #[test]
    fn test_reorder_to_first_place_prefetches_without_extra_load_when_playing_or_paused() {
        let mut app = App::new();
        app.set_playing(sample_track("Now Playing"));

        let id0 = app
            .enqueue(sample_track("T0").with_stream_url("https://cdn.example.com/t0.mp3"))
            .unwrap();
        let _id1 = app
            .enqueue(sample_track("T1").with_stream_url("https://cdn.example.com/t1.mp3"))
            .unwrap();
        let _id2 = app
            .enqueue(sample_track("T2").with_stream_url("https://cdn.example.com/t2.mp3"))
            .unwrap();
        let id3 = app
            .enqueue(sample_track("T3").with_stream_url("https://cdn.example.com/t3.mp3"))
            .unwrap();

        // Populate prefetch slot for T0 (index 0)
        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("T0").with_stream_url("https://cdn.example.com/t0.mp3"),
            direct_stream_url: None,
        });
        let initial_gen = app.prefetch_generation;

        // Intermediate reorders not touching index 0 must leave T0's prefetch untouched
        assert!(app.move_queue_item(3, 2));
        assert!(app.move_queue_item(2, 1));
        assert_eq!(app.prefetch_generation, initial_gen);
        assert_eq!(app.prefetch_slot.as_ref().map(|s| s.entry_id), Some(id0));
        assert!(app.prefetch_due_at.is_none());

        // Even when paused, moving T3 into index 0 invalidates T0 and schedules prefetch for T3
        app.set_paused(true);
        assert!(app.move_queue_item(1, 0));
        assert_eq!(app.queue[0].id, id3);
        assert!(app.prefetch_slot.is_none());
        assert_eq!(app.prefetch_generation, initial_gen + 1);
        assert_eq!(
            app.active_prefetch_gen.load(Ordering::SeqCst),
            app.prefetch_generation
        );
        assert!(app.prefetch_due_at.is_some());

        // Flush once debounce expires: T3 is prefetched into prefetch_slot
        app.prefetch_due_at = Some(Instant::now() - Duration::from_millis(1));
        app.flush_scheduled_prefetch();
        assert!(app.prefetch_due_at.is_none());
        assert_eq!(app.prefetch_slot.as_ref().map(|s| s.entry_id), Some(id3));
    }

    #[test]
    fn test_rapid_reorders_debounce_and_only_prefetch_settled_head() {
        let mut app = App::new();
        let (prefetch_tx, _prefetch_rx) = std::sync::mpsc::channel();
        app.set_playing(sample_track("Now Playing"));

        let s0 = Track::new("S0", "Artist")
            .with_provider("spotify")
            .with_spotify_id("sp_0");
        let s1 = Track::new("S1", "Artist")
            .with_provider("spotify")
            .with_spotify_id("sp_1");
        let s2 = Track::new("S2", "Artist")
            .with_provider("spotify")
            .with_spotify_id("sp_2");

        let _id0 = app.enqueue(s0).unwrap();
        let id1 = app.enqueue(s1).unwrap();
        let id2 = app.enqueue(s2).unwrap();
        app.prefetch_tx = Some(prefetch_tx);

        // Simulate rapid reorders moving S2 then S1 to index 0
        assert!(app.move_queue_item(2, 0));
        assert_eq!(app.queue[0].id, id2);
        assert!(app.prefetch_in_flight.is_none());
        assert!(app.prefetch_due_at.is_some());

        assert!(app.move_queue_item(2, 0));
        assert_eq!(app.queue[0].id, id1);
        assert!(app.prefetch_in_flight.is_none());
        assert!(app.prefetch_due_at.is_some());

        // Once settled, flush triggers prefetch only for the final head (id1)
        app.prefetch_due_at = Some(Instant::now() - Duration::from_millis(1));
        app.flush_scheduled_prefetch();
        assert_eq!(app.prefetch_in_flight, Some(id1));
    }

    #[test]
    fn test_remove_queue_head_schedules_prefetch_for_new_head() {
        let mut app = App::new();
        app.set_playing(sample_track("Now Playing"));

        let id0 = app
            .enqueue(sample_track("Q0").with_stream_url("https://cdn.example.com/q0.mp3"))
            .unwrap();
        let id1 = app
            .enqueue(sample_track("Q1").with_stream_url("https://cdn.example.com/q1.mp3"))
            .unwrap();

        app.prefetch_slot = Some(PrefetchSlot {
            entry_id: id0,
            track: sample_track("Q0").with_stream_url("https://cdn.example.com/q0.mp3"),
            direct_stream_url: None,
        });

        assert!(app.remove_queue_item(0).is_some());
        assert!(app.prefetch_slot.is_none());
        assert!(app.prefetch_due_at.is_some());

        app.prefetch_due_at = Some(Instant::now() - Duration::from_millis(1));
        app.flush_scheduled_prefetch();
        assert_eq!(app.prefetch_slot.as_ref().map(|s| s.entry_id), Some(id1));
    }

    #[test]
    fn test_preview_state_skips_active_track_and_clears_when_disabled() {
        let mut app = App::new();
        app.settings.preview_window = true;

        let track_a = sample_track("Song A")
            .with_stream_url("https://cdn.example.com/a.mp3")
            .with_art_url("https://img.example.com/a.jpg");
        let track_b = sample_track("Song B")
            .with_stream_url("https://cdn.example.com/b.mp3")
            .with_art_url("https://img.example.com/b.jpg");
        app.tracks = vec![track_a.clone(), track_b.clone()];
        app.selected = 0;

        // Idle: preview stays inactive rather than duplicating main panel
        assert_eq!(app.search_preview_state(), SearchPreviewState::Idle);

        // Playing Track A while selecting Track A in search -> SameAsActive message
        app.set_playing(track_a.clone());
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::SameAsActive(&track_a)
        );
        app.sync_preview_artwork(true);
        assert!(app.preview_pending_url.is_none());
        assert!(app.preview_settled_url.is_none());

        // Selecting Track B in search while Track A plays -> Track(Track B)
        app.selected = 1;
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::Track(&track_b)
        );

        // Disabling preview clears all state and disables preview work completely
        app.preview_pending_url = Some("https://img.example.com/b.jpg".into());
        app.preview_settled_url = Some("https://img.example.com/b.jpg".into());
        app.preview_due_at = Some(Instant::now() + PREVIEW_ARTWORK_DEBOUNCE);
        app.toggle_preview_window(true);
        assert!(!app.settings.preview_window);
        assert_eq!(app.status, "PREVIEW: OFF");
        assert_eq!(app.search_preview_state(), SearchPreviewState::Disabled);
        assert!(app.preview_pending_url.is_none());
        assert!(app.preview_settled_url.is_none());
        assert!(app.preview_due_at.is_none());
        assert!(!app.is_preview_artwork_ready("https://img.example.com/b.jpg"));
    }

    #[test]
    fn test_preview_artwork_debounce_and_cache_reuse() {
        let _guard = crate::artwork::ARTWORK_TEST_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        crate::artwork::clear_memory_cache();

        let mut app = App::new();
        app.settings.preview_window = true;

        let active = sample_track("Active").with_stream_url("https://cdn.example.com/active.mp3");
        let t1 = sample_track("Result 1")
            .with_stream_url("https://cdn.example.com/r1.mp3")
            .with_art_url("https://img.example.com/r1_uncached.jpg");
        let t2 = sample_track("Result 2")
            .with_stream_url("https://cdn.example.com/r2.mp3")
            .with_art_url("https://img.example.com/r2_uncached.jpg");
        let cached_url = "https://img.example.com/r3_cached.jpg";
        let t3 = sample_track("Result 3")
            .with_stream_url("https://cdn.example.com/r3.mp3")
            .with_art_url(cached_url);

        app.set_playing(active);
        app.tracks = vec![t1, t2, t3];

        // Scrolling rapidly to t1 then t2 must NOT trigger immediate download before debounce settles
        app.selected = 0;
        app.sync_preview_artwork(true);
        assert_eq!(
            app.preview_pending_url.as_deref(),
            Some("https://img.example.com/r1_uncached.jpg")
        );
        assert!(app.preview_settled_url.is_none());

        app.selected = 1;
        app.sync_preview_artwork(true);
        assert_eq!(
            app.preview_pending_url.as_deref(),
            Some("https://img.example.com/r2_uncached.jpg")
        );
        assert!(!app.is_preview_artwork_ready("https://img.example.com/r2_uncached.jpg"));

        // Settling debounce unlocks fetch for only the final selection
        app.preview_due_at = Some(Instant::now() - Duration::from_millis(1));
        app.sync_preview_artwork(true);
        assert!(app.is_preview_artwork_ready("https://img.example.com/r2_uncached.jpg"));

        // Pre-cached artwork in ART_CACHE becomes ready immediately without waiting on debounce
        {
            let mut cache = crate::artwork::art_cache()
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            cache.insert(
                (
                    cached_url.to_string(),
                    crate::artwork::decode::HQ_SOURCE_SIDE,
                ),
                crate::artwork::CacheEntry::Ready(Arc::new(image::DynamicImage::new_rgb8(32, 32))),
            );
        }
        app.selected = 2;
        app.sync_preview_artwork(true);
        assert!(app.preview_pending_url.is_none());
        assert_eq!(app.preview_settled_url.as_deref(), Some(cached_url));
        assert!(app.is_preview_artwork_ready(cached_url));

        crate::artwork::clear_memory_cache();
    }

    #[test]
    fn test_preview_follows_tab_focus_between_search_and_queue_and_handles_edge_cases() {
        let mut app = App::new();
        app.settings.preview_window = true;

        let track_a = sample_track("Active Track")
            .with_stream_url("https://cdn.example.com/a.mp3")
            .with_art_url("https://img.example.com/a.jpg");
        let track_b = sample_track("Search Track")
            .with_stream_url("https://cdn.example.com/b.mp3")
            .with_art_url("https://img.example.com/b.jpg");
        let track_q = sample_track("Queued Track")
            .with_stream_url("https://cdn.example.com/q.mp3")
            .with_art_url("https://img.example.com/q.jpg");

        app.tracks = vec![track_a.clone(), track_b.clone()];
        app.selected = 1;
        app.set_playing(track_a.clone());

        // Search focus previews Track B
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::Track(&track_b)
        );
        app.sync_preview_artwork(true);
        assert_eq!(
            app.preview_pending_url.as_deref(),
            Some("https://img.example.com/b.jpg")
        );

        // Tab to empty Queue -> QueueEmpty state and clears Search's pending preview debounce
        app.toggle_focus();
        assert_eq!(app.list_focus, ListFocus::Queue);
        assert_eq!(app.search_preview_state(), SearchPreviewState::QueueEmpty);
        app.sync_preview_artwork(true);
        assert!(app.preview_pending_url.is_none());
        assert!(app.preview_settled_url.is_none());

        // Enqueue Track A (same as active) and Track Q
        app.enqueue(track_a.clone());
        let q_id = app.enqueue(track_q.clone()).unwrap();

        app.queue_selected = 0;
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::SameAsActive(&track_a)
        );

        app.queue_selected = 1;
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::Track(&track_q)
        );
        app.sync_preview_artwork(true);
        assert_eq!(
            app.preview_pending_url.as_deref(),
            Some("https://img.example.com/q.jpg")
        );

        // If Track Q becomes the resolving track while still in queue -> SameAsActive (LOADING IN PLAYER)
        app.set_resolving(track_q.clone(), PlaybackSource::Queue { entry_id: q_id });
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::SameAsActive(&track_q)
        );

        // Tab back to Search restores Search track preview
        app.toggle_focus();
        assert_eq!(app.list_focus, ListFocus::Search);
        assert_eq!(
            app.search_preview_state(),
            SearchPreviewState::Track(&track_b)
        );
    }
}
