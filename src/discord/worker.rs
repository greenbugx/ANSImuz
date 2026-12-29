use crate::config::DiscordConfig;
use crate::discord::activity::{ANIMATED_SMALL_IMAGE, PlaybackInfo, build_activity};
use crate::discord::artwork::build_http_client;
use crate::discord::artwork::types::{ArtworkError, ArtworkRequest, ArtworkResult};
use crate::discord::artwork::worker::{ArtworkEvent, ArtworkWorker};
use crate::discord::client::DiscordClient;
use std::collections::VecDeque;
use std::fs::OpenOptions;
use std::io::{Read, Write};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const INITIAL_RECONNECT_INTERVAL: Duration = Duration::from_secs(5);
const MAX_RECONNECT_INTERVAL: Duration = Duration::from_secs(60);
// Wait briefly for initial artwork upload before publishing the fallback asset so Discord
// receives one clean activity payload with album art on cold start instead of flickering
// or getting throttled on back-to-back updates.
const ARTWORK_GRACE_PERIOD: Duration = Duration::from_secs(4);
// Coalesce rapid consecutive seeks so Discord Gateway rate limits never drop the final position.
const SEEK_DEBOUNCE: Duration = Duration::from_millis(600);
const MIN_SEEK_SYNC_INTERVAL: Duration = Duration::from_secs(3);
const RATE_LIMIT_WINDOW: Duration = Duration::from_secs(20);
const MAX_IPC_UPDATES_PER_WINDOW: usize = 4;

#[derive(Default)]
struct SyncScheduler {
    recent_sends: VecDeque<Instant>,
    seek_ready_at: Option<Instant>,
    pending_sync: bool,
}

impl SyncScheduler {
    fn prune(&mut self, now: Instant) {
        while let Some(&front) = self.recent_sends.front() {
            if now.saturating_duration_since(front) >= RATE_LIMIT_WINDOW {
                self.recent_sends.pop_front();
            } else {
                break;
            }
        }
    }

    fn record_send(&mut self, now: Instant) {
        self.prune(now);
        self.recent_sends.push_back(now);
        self.seek_ready_at = None;
        self.pending_sync = false;
    }

    fn schedule_seek(&mut self, now: Instant) {
        self.seek_ready_at = Some(now + SEEK_DEBOUNCE);
        self.pending_sync = true;
    }

    fn mark_pending(&mut self) {
        self.pending_sync = true;
    }

    fn cancel_pending(&mut self) {
        self.seek_ready_at = None;
        self.pending_sync = false;
    }

    fn next_sync_at(&mut self, now: Instant, min_interval: Duration) -> Option<Instant> {
        if !self.pending_sync {
            return None;
        }
        self.prune(now);
        let mut ready_at = self.seek_ready_at.unwrap_or(now);
        if let Some(&last) = self.recent_sends.back() {
            ready_at = ready_at.max(last + min_interval);
        }
        if self.recent_sends.len() >= MAX_IPC_UPDATES_PER_WINDOW
            && let Some(&oldest) = self.recent_sends.front()
        {
            ready_at = ready_at.max(oldest + RATE_LIMIT_WINDOW);
        }
        Some(ready_at)
    }

    fn can_send_now(&mut self, now: Instant, min_interval: Duration) -> bool {
        self.next_sync_at(now, min_interval)
            .is_some_and(|at| now >= at)
    }
}

pub(crate) fn log_discord(msg: &str) {
    let log_dir = crate::config::cache_base_dir();
    let _ = std::fs::create_dir_all(&log_dir);
    let log_path = log_dir.join("discord_rpc.log");
    if let Ok(mut file) = OpenOptions::new().create(true).append(true).open(log_path) {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let _ = writeln!(file, "[{secs}] {msg}");
    }
}

fn is_gif_content_type(value: &str) -> bool {
    let mime = value.split(';').next().unwrap_or("").trim();
    mime.eq_ignore_ascii_case("image/gif")
        || mime.eq_ignore_ascii_case("application/octet-stream")
        || mime.eq_ignore_ascii_case("binary/octet-stream")
}

/// Checks the hosted animation once during Discord worker startup.
/// A successful response must have a GIF-compatible content type and a valid GIF signature.
fn probe_animated_small_image() -> bool {
    let client = match build_http_client(
        Duration::from_secs(2),
        Duration::from_secs(4),
        None,
    ) {
        Ok(client) => client,
        Err(err) => {
            log_discord(&format!(
                "[Discord RPC] Failed to create animated image probe client: {err}"
            ));
            return false;
        }
    };

    let mut response = match client.get(ANIMATED_SMALL_IMAGE).send() {
        Ok(response) if response.status().is_success() => response,
        Ok(response) => {
            log_discord(&format!(
                "[Discord RPC] Animated image probe returned HTTP {}",
                response.status()
            ));
            return false;
        }
        Err(err) => {
            log_discord(&format!(
                "[Discord RPC] Animated image probe failed: {err}"
            ));
            return false;
        }
    };

    let content_type = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok());

    if !content_type.is_some_and(is_gif_content_type) {
        log_discord(&format!(
            "[Discord RPC] Animated image probe returned unexpected content type: {}",
            content_type.unwrap_or("<missing>")
        ));
        return false;
    }

    let mut signature = [0_u8; 6];
    if response.read_exact(&mut signature).is_err() {
        log_discord("[Discord RPC] Animated image probe returned an incomplete GIF");
        return false;
    }

    let valid_signature = signature == *b"GIF87a" || signature == *b"GIF89a";
    if !valid_signature {
        log_discord("[Discord RPC] Animated image probe returned an invalid GIF signature");
    }
    valid_signature
}

/// Applies the animated overlay only when the caller has not supplied a custom image.
fn apply_animated_small_image_if_unset(playback: &mut PlaybackInfo) -> bool {
    let has_custom_image = playback
        .small_image
        .as_deref()
        .is_some_and(|image| !image.trim().is_empty());

    if has_custom_image {
        return false;
    }

    playback.small_image = Some(ANIMATED_SMALL_IMAGE.to_string());
    true
}

#[derive(Debug)]
pub(crate) enum DiscordCommand {
    TrackChanged {
        playback: Box<PlaybackInfo>,
        artwork: Option<ArtworkRequest>,
    },
    PositionChanged {
        position: Duration,
        duration: Option<Duration>,
    },
    Seeked {
        position: Duration,
        duration: Option<Duration>,
    },
    Paused,
    Resumed(Duration),
    Clear,
    Shutdown,
    ArtworkResolved {
        generation: u64,
        result: Result<ArtworkResult, ArtworkError>,
    },
    SmallImageAvailabilityResolved {
        available: bool,
    },
}

pub struct DiscordWorker {
    sender: Sender<DiscordCommand>,
    connected: Arc<AtomicBool>,
    thread_handle: Option<JoinHandle<()>>,
}

impl DiscordWorker {
    pub fn spawn(client_id: impl Into<String>) -> std::io::Result<Self> {
        Self::spawn_with_config(client_id, DiscordConfig::default())
    }

    pub fn spawn_with_config(
        client_id: impl Into<String>,
        config: DiscordConfig,
    ) -> std::io::Result<Self> {
        let (sender, receiver) = channel();
        let client_id = client_id.into();
        let connected = Arc::new(AtomicBool::new(false));
        let connected_flag = Arc::clone(&connected);
        let internal_sender = sender.clone();

        let thread_handle = thread::Builder::new()
            .name("discord-rpc-worker".to_string())
            .spawn(move || {
                run_worker_loop(
                    &client_id,
                    receiver,
                    connected_flag,
                    internal_sender,
                    config,
                );
            })?;

        Ok(Self {
            sender,
            connected,
            thread_handle: Some(thread_handle),
        })
    }

    pub fn is_connected(&self) -> bool {
        self.connected.load(Ordering::Relaxed)
    }

    pub fn track_changed(&self, playback: PlaybackInfo, artwork: Option<ArtworkRequest>) {
        let _ = self.sender.send(DiscordCommand::TrackChanged {
            playback: Box::new(playback),
            artwork,
        });
    }

    pub fn position_changed(&self, pos: Duration) {
        let _ = self.sender.send(DiscordCommand::PositionChanged {
            position: pos,
            duration: None,
        });
    }

    pub fn playback_progress(&self, pos: Duration, duration: Option<Duration>) {
        let _ = self.sender.send(DiscordCommand::PositionChanged {
            position: pos,
            duration,
        });
    }

    pub fn seek(&self, pos: Duration, duration: Option<Duration>) {
        let _ = self.sender.send(DiscordCommand::Seeked {
            position: pos,
            duration,
        });
    }

    pub fn paused(&self) {
        let _ = self.sender.send(DiscordCommand::Paused);
    }

    pub fn resumed(&self, pos: Duration) {
        let _ = self.sender.send(DiscordCommand::Resumed(pos));
    }

    pub fn clear(&self) {
        let _ = self.sender.send(DiscordCommand::Clear);
    }

    #[cfg(test)]
    pub(crate) fn spawn_test_recorder() -> (Self, Receiver<DiscordCommand>) {
        let (sender, receiver) = channel();
        let worker = Self {
            sender,
            connected: Arc::new(AtomicBool::new(false)),
            thread_handle: None,
        };
        (worker, receiver)
    }

    pub fn shutdown(&mut self) {
        let _ = self.sender.send(DiscordCommand::Shutdown);
        if let Some(handle) = self.thread_handle.take() {
            let _ = handle.join();
        }
    }
}

impl Drop for DiscordWorker {
    fn drop(&mut self) {
        self.shutdown();
    }
}

fn run_worker_loop(
    client_id: &str,
    receiver: Receiver<DiscordCommand>,
    connected_flag: Arc<AtomicBool>,
    internal_sender: Sender<DiscordCommand>,
    config: DiscordConfig,
) {
    let mut client = DiscordClient::new(client_id);
    let mut connected = match client.connect() {
        Ok(()) => {
            log_discord("[Discord RPC] Connected");
            true
        }
        Err(err) => {
            log_discord(&format!("[Discord RPC] Initial connection failed: {err}"));
            false
        }
    };
    connected_flag.store(connected, Ordering::Relaxed);
    let mut current_playback: Option<PlaybackInfo> = None;
    let mut current_generation: u64 = 0;
    let mut last_sync: Option<(Instant, Duration)> = None;
    let mut artwork_pending_until: Option<Instant> = None;
    let mut sync_scheduler = SyncScheduler::default();
    let mut animated_small_image_available = false;

    // Probe the hosted GIF off the playback path. If this fails, build_activity()
    // naturally retains the registered "logo" application asset as its fallback.
    let image_probe_sender = internal_sender.clone();
    let image_probe_handle = match thread::Builder::new()
        .name("discord-small-image-probe".to_string())
        .spawn(move || {
            let available = probe_animated_small_image();
            let _ = image_probe_sender.send(
                DiscordCommand::SmallImageAvailabilityResolved { available },
            );
        })
    {
        Ok(handle) => Some(handle),
        Err(err) => {
            log_discord(&format!(
                "[Discord RPC] Failed to start animated image probe: {err}"
            ));
            None
        }
    };

    // Dedicated artwork worker keeping network operations off the playback path
    let mut artwork_worker = if config.artwork_enabled {
        let tx_clone = internal_sender;
        match ArtworkWorker::spawn_with_forwarder(
            config.artwork.clone(),
            move |event| match event {
                ArtworkEvent::Resolved { generation, result } => {
                    let _ = tx_clone.send(DiscordCommand::ArtworkResolved { generation, result });
                }
            },
        ) {
            Ok(w) => Some(w),
            Err(e) => {
                log_discord(&format!(
                    "[Discord RPC] Failed to spawn artwork worker: {e}"
                ));
                None
            }
        }
    } else {
        log_discord("[Discord RPC] Artwork resolution disabled by configuration");
        None
    };

    let mut current_backoff = INITIAL_RECONNECT_INTERVAL;
    let mut next_reconnect_at: Option<Instant> = if connected {
        None
    } else {
        Some(Instant::now() + current_backoff)
    };

    loop {
        let mut timeout = if !connected {
            if let Some(next_at) = next_reconnect_at {
                let now = Instant::now();
                if now >= next_at {
                    Duration::ZERO
                } else {
                    next_at - now
                }
            } else {
                Duration::ZERO
            }
        } else {
            Duration::from_secs(10)
        };

        if connected
            && last_sync.is_none()
            && let Some(deadline) = artwork_pending_until
            && current_playback
                .as_ref()
                .is_some_and(|p| p.position.is_some())
        {
            timeout = timeout.min(deadline.saturating_duration_since(Instant::now()));
        }

        if connected
            && current_playback
                .as_ref()
                .is_some_and(|p| p.position.is_some() && !p.is_paused)
            && (last_sync.is_some() || artwork_pending_until.is_none())
        {
            let now = Instant::now();
            if let Some(sync_at) = sync_scheduler.next_sync_at(now, MIN_SEEK_SYNC_INTERVAL) {
                timeout = timeout.min(sync_at.saturating_duration_since(now));
            }
        }

        match receiver.recv_timeout(timeout) {
            Ok(cmd) => match cmd {
                DiscordCommand::TrackChanged { playback, artwork } => {
                    let mut playback = *playback;
                    if animated_small_image_available {
                        apply_animated_small_image_if_unset(&mut playback);
                    }

                    sync_scheduler.cancel_pending();
                    // Generation tracking
                    current_generation += 1;
                    let generation = current_generation;

                    log_discord(&format!(
                        "[Discord RPC] Track changed (gen {generation}): {} — {}",
                        playback.title, playback.artist
                    ));

                    // Request artwork resolution in parallel without blocking if enabled
                    let requested_artwork = if config.artwork_enabled
                        && let Some(req) = artwork
                        && !req.source_url.trim().is_empty()
                        && let Some(ref aw) = artwork_worker
                    {
                        aw.resolve(generation, req);
                        true
                    } else {
                        false
                    };
                    artwork_pending_until = if requested_artwork && playback.position.is_none() {
                        Some(Instant::now() + ARTWORK_GRACE_PERIOD)
                    } else {
                        None
                    };

                    // Only publish activity immediately if playback position is already established
                    // (e.g. playback was already running or restored at a specific position).
                    // If position is None, the track is loading/buffering in MPV (yt-dlp client negotiation),
                    // so we defer publishing until the first position update arrives when audio actually starts playing.
                    if playback.position.is_some() {
                        publish_playback_and_record(
                            &mut client,
                            &mut connected,
                            &connected_flag,
                            &mut next_reconnect_at,
                            &mut current_backoff,
                            Some(&mut sync_scheduler),
                            &mut last_sync,
                            &playback,
                            playback.position.unwrap_or_default(),
                        );
                    } else if current_playback.is_some() && connected {
                        // Clear previous track's activity from Discord while the new track is buffering
                        if client.clear_activity().is_err() {
                            mark_disconnected(
                                &mut client,
                                &mut connected,
                                &connected_flag,
                                &mut next_reconnect_at,
                                &mut current_backoff,
                            );
                        } else {
                            sync_scheduler.record_send(Instant::now());
                        }
                        last_sync = None;
                    } else {
                        last_sync = None;
                    }

                    current_playback = Some(playback);
                }
                DiscordCommand::SmallImageAvailabilityResolved { available } => {
                    animated_small_image_available = available;

                    if available {
                        log_discord(
                            "[Discord RPC] Animated small-image overlay is available"
                        );

                        if let Some(info) = current_playback.as_mut()
                            && apply_animated_small_image_if_unset(info)
                            && let Some(pos) = info.position
                        {
                            // One-time visual update after startup probing.
                            // Reuse normal publishing so sync bookkeeping stays consistent.
                            publish_playback_and_record(
                                &mut client,
                                &mut connected,
                                &connected_flag,
                                &mut next_reconnect_at,
                                &mut current_backoff,
                                Some(&mut sync_scheduler),
                                &mut last_sync,
                                info,
                                pos,
                            );
                        }
                    } else {
                        log_discord(
                            "[Discord RPC] Using registered application logo as small-image fallback"
                        );
                    }
                }
                DiscordCommand::ArtworkResolved { generation, result } => {
                    // Only apply resolved artwork if generation matches currently playing track
                    if generation != current_generation {
                        log_discord(&format!(
                            "[Discord RPC] Ignoring stale artwork for gen {generation} (current: {current_generation})"
                        ));
                        continue;
                    }

                    handle_artwork_resolved_with_scheduler(
                        &mut client,
                        &mut connected,
                        &connected_flag,
                        &mut next_reconnect_at,
                        &mut current_backoff,
                        &mut current_playback,
                        &mut last_sync,
                        &mut artwork_pending_until,
                        Some(&mut sync_scheduler),
                        generation,
                        result,
                    );
                }
                DiscordCommand::PositionChanged {
                    position: pos,
                    duration: maybe_dur,
                } => {
                    handle_position_update(
                        &mut client,
                        &mut connected,
                        &connected_flag,
                        &mut next_reconnect_at,
                        &mut current_backoff,
                        &mut current_playback,
                        &mut last_sync,
                        &mut artwork_pending_until,
                        Some(&mut sync_scheduler),
                        pos,
                        maybe_dur,
                        false,
                    );
                }
                DiscordCommand::Seeked {
                    position: pos,
                    duration: maybe_dur,
                } => {
                    handle_position_update(
                        &mut client,
                        &mut connected,
                        &connected_flag,
                        &mut next_reconnect_at,
                        &mut current_backoff,
                        &mut current_playback,
                        &mut last_sync,
                        &mut artwork_pending_until,
                        Some(&mut sync_scheduler),
                        pos,
                        maybe_dur,
                        true,
                    );
                }
                DiscordCommand::Paused => {
                    artwork_pending_until = None;
                    sync_scheduler.cancel_pending();
                    if let Some(info) = &mut current_playback
                        && !info.is_paused
                    {
                        info.is_paused = true;
                        last_sync = None;
                        if apply_playback(
                            &mut client,
                            &mut connected,
                            &connected_flag,
                            &mut next_reconnect_at,
                            &mut current_backoff,
                            info,
                        ) {
                            sync_scheduler.record_send(Instant::now());
                        }
                    }
                }
                DiscordCommand::Resumed(pos) => {
                    artwork_pending_until = None;
                    sync_scheduler.cancel_pending();
                    if let Some(info) = &mut current_playback {
                        info.is_paused = false;
                        if pos > Duration::ZERO {
                            info.position = Some(pos);
                        }
                        let synced_pos = info.position.unwrap_or(pos);
                        publish_playback_and_record(
                            &mut client,
                            &mut connected,
                            &connected_flag,
                            &mut next_reconnect_at,
                            &mut current_backoff,
                            Some(&mut sync_scheduler),
                            &mut last_sync,
                            info,
                            synced_pos,
                        );
                    }
                }
                DiscordCommand::Clear => {
                    current_generation += 1;
                    current_playback = None;
                    last_sync = None;
                    artwork_pending_until = None;
                    sync_scheduler.cancel_pending();
                    if connected {
                        if client.clear_activity().is_err() {
                            mark_disconnected(
                                &mut client,
                                &mut connected,
                                &connected_flag,
                                &mut next_reconnect_at,
                                &mut current_backoff,
                            );
                        } else {
                            sync_scheduler.record_send(Instant::now());
                        }
                    }
                }
                DiscordCommand::Shutdown => {
                    if let Some(mut aw) = artwork_worker.take() {
                        aw.shutdown();
                    }
                    if connected {
                        let _ = client.clear_activity();
                    }
                    client.disconnect();
                    connected_flag.store(false, Ordering::Relaxed);
                    break;
                }
            },
            Err(RecvTimeoutError::Timeout) => {
                if !connected {
                    try_reconnect(
                        &mut client,
                        &mut connected,
                        &connected_flag,
                        &mut next_reconnect_at,
                        &mut current_backoff,
                        current_playback.as_ref(),
                    );
                } else {
                    if let Some(deadline) = artwork_pending_until
                        && Instant::now() >= deadline
                    {
                        artwork_pending_until = None;
                        if last_sync.is_none()
                            && let Some(info) = &current_playback
                            && info.position.is_some()
                            && !info.is_paused
                        {
                            publish_playback_and_record(
                                &mut client,
                                &mut connected,
                                &connected_flag,
                                &mut next_reconnect_at,
                                &mut current_backoff,
                                Some(&mut sync_scheduler),
                                &mut last_sync,
                                info,
                                info.position.unwrap_or_default(),
                            );
                        }
                    }

                    if connected
                        && artwork_pending_until.is_none()
                        && sync_scheduler.can_send_now(Instant::now(), MIN_SEEK_SYNC_INTERVAL)
                        && let Some(info) = &current_playback
                        && info.position.is_some()
                        && !info.is_paused
                    {
                        let pos = info.position.unwrap_or_default();
                        publish_playback_and_record(
                            &mut client,
                            &mut connected,
                            &connected_flag,
                            &mut next_reconnect_at,
                            &mut current_backoff,
                            Some(&mut sync_scheduler),
                            &mut last_sync,
                            info,
                            pos,
                        );
                    }
                }
            }
            Err(RecvTimeoutError::Disconnected) => {
                if let Some(mut aw) = artwork_worker.take() {
                    aw.shutdown();
                }
                if connected {
                    let _ = client.clear_activity();
                }
                client.disconnect();
                connected_flag.store(false, Ordering::Relaxed);
                break;
            }
        }
    }

    // The probe has bounded connect/request timeouts, so joining it is safe and
    // prevents leaving a detached background thread during worker shutdown.
    if let Some(handle) = image_probe_handle
        && handle.join().is_err()
    {
        log_discord("[Discord RPC] Animated image probe thread panicked");
    }
}

#[cfg_attr(not(test), allow(dead_code))]
#[allow(clippy::too_many_arguments)]
fn handle_artwork_resolved(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    current_playback: &mut Option<PlaybackInfo>,
    last_sync: &mut Option<(Instant, Duration)>,
    artwork_pending_until: &mut Option<Instant>,
    generation: u64,
    result: Result<ArtworkResult, ArtworkError>,
) {
    handle_artwork_resolved_with_scheduler(
        client,
        connected,
        connected_flag,
        next_reconnect_at,
        current_backoff,
        current_playback,
        last_sync,
        artwork_pending_until,
        None,
        generation,
        result,
    );
}

#[allow(clippy::too_many_arguments)]
fn handle_artwork_resolved_with_scheduler(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    current_playback: &mut Option<PlaybackInfo>,
    last_sync: &mut Option<(Instant, Duration)>,
    artwork_pending_until: &mut Option<Instant>,
    sync_scheduler: Option<&mut SyncScheduler>,
    generation: u64,
    result: Result<ArtworkResult, ArtworkError>,
) {
    *artwork_pending_until = None;
    match result {
        Ok(art_res) => {
            log_discord(&format!(
                "[Discord RPC] Artwork resolved for gen {generation}: {}",
                art_res.hosted_url
            ));
            if let Some(info) = current_playback {
                info.large_image = Some(art_res.hosted_url);
                // Publish immediately if playback has already started (has position)
                // otherwise it will publish with artwork on the first position tick.
                if info.position.is_some() {
                    publish_playback_and_record(
                        client,
                        connected,
                        connected_flag,
                        next_reconnect_at,
                        current_backoff,
                        sync_scheduler,
                        last_sync,
                        info,
                        info.position.unwrap_or_default(),
                    );
                }
            }
        }
        Err(e) => {
            log_discord(&format!(
                "[Discord RPC] Artwork resolution failed for gen {generation}: {e}; keeping default asset"
            ));
            if last_sync.is_none()
                && let Some(info) = current_playback
                && info.position.is_some()
                && !info.is_paused
            {
                publish_playback_and_record(
                    client,
                    connected,
                    connected_flag,
                    next_reconnect_at,
                    current_backoff,
                    sync_scheduler,
                    last_sync,
                    info,
                    info.position.unwrap_or_default(),
                );
            }
        }
    }
}

#[cfg_attr(not(test), allow(dead_code))]
#[allow(clippy::too_many_arguments)]
fn handle_position_changed(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    current_playback: &mut Option<PlaybackInfo>,
    last_sync: &mut Option<(Instant, Duration)>,
    artwork_pending_until: &mut Option<Instant>,
    pos: Duration,
    maybe_dur: Option<Duration>,
) {
    handle_position_update(
        client,
        connected,
        connected_flag,
        next_reconnect_at,
        current_backoff,
        current_playback,
        last_sync,
        artwork_pending_until,
        None,
        pos,
        maybe_dur,
        false,
    );
}

#[allow(clippy::too_many_arguments)]
fn handle_position_update(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    current_playback: &mut Option<PlaybackInfo>,
    last_sync: &mut Option<(Instant, Duration)>,
    artwork_pending_until: &mut Option<Instant>,
    mut sync_scheduler: Option<&mut SyncScheduler>,
    pos: Duration,
    maybe_dur: Option<Duration>,
    force_sync: bool,
) {
    let mut reconnected = false;
    if let Some(info) = current_playback {
        let was_unstarted = info.position.is_none();
        info.position = Some(pos);
        let duration_updated = if info.duration.is_none() && maybe_dur.is_some() {
            info.duration = maybe_dur;
            true
        } else {
            false
        };

        // Check reconnect deadline while processing position updates to prevent
        // rapid 250ms periodic updates from starving the reconnect timeout
        if !*connected
            && let Some(next_at) = *next_reconnect_at
            && Instant::now() >= next_at
        {
            try_reconnect(
                client,
                connected,
                connected_flag,
                next_reconnect_at,
                current_backoff,
                Some(info),
            );
            reconnected = *connected;
            if reconnected && !info.is_paused {
                *last_sync = Some((Instant::now(), pos));
                if let Some(s) = sync_scheduler.as_deref_mut() {
                    s.record_send(Instant::now());
                }
            }
        }

        if force_sync
            && !info.is_paused
            && !reconnected
            && let Some(s) = sync_scheduler.as_deref_mut()
        {
            s.schedule_seek(Instant::now());
        }

        // Wait for pending artwork resolution within the grace window before the very first
        // activity publish so Discord gets the album art in one clean payload.
        if last_sync.is_none()
            && let Some(deadline) = *artwork_pending_until
        {
            if Instant::now() < deadline {
                return;
            }
            *artwork_pending_until = None;
        }

        // Check whether Discord presence needs to be updated or resynced:
        // 1) First position event after track changed or after grace window elapsed
        // 2) Duration was newly discovered from player
        // 3) Significant drift between Discord's client-side interpolated position and actual audio (> 2s)
        let has_pending = sync_scheduler.as_ref().is_some_and(|s| s.pending_sync);
        let needs_sync = if force_sync || has_pending || was_unstarted || duration_updated {
            true
        } else if let Some((last_instant, last_pos)) = *last_sync {
            let elapsed_real = last_instant.elapsed();
            let expected_discord_pos = last_pos + elapsed_real;
            pos.abs_diff(expected_discord_pos) > Duration::from_secs(2)
        } else {
            true
        };

        if needs_sync && !info.is_paused && !reconnected {
            let allow_immediate = match sync_scheduler.as_deref_mut() {
                Some(scheduler) => {
                    if was_unstarted && last_sync.is_none() && !scheduler.pending_sync {
                        true
                    } else {
                        scheduler.mark_pending();
                        scheduler.can_send_now(Instant::now(), MIN_SEEK_SYNC_INTERVAL)
                    }
                }
                None => true,
            };

            if allow_immediate {
                publish_playback_and_record(
                    client,
                    connected,
                    connected_flag,
                    next_reconnect_at,
                    current_backoff,
                    sync_scheduler,
                    last_sync,
                    info,
                    pos,
                );
            }
        }
    } else if !*connected
        && let Some(next_at) = *next_reconnect_at
        && Instant::now() >= next_at
    {
        try_reconnect(
            client,
            connected,
            connected_flag,
            next_reconnect_at,
            current_backoff,
            None,
        );
    }
}

#[allow(clippy::too_many_arguments)]
fn publish_playback_and_record(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    sync_scheduler: Option<&mut SyncScheduler>,
    last_sync: &mut Option<(Instant, Duration)>,
    info: &PlaybackInfo,
    pos: Duration,
) {
    let was_connected = *connected;
    let sent = apply_playback(
        client,
        connected,
        connected_flag,
        next_reconnect_at,
        current_backoff,
        info,
    );
    if sent && let Some(scheduler) = sync_scheduler {
        scheduler.record_send(Instant::now());
    }
    *last_sync = if info.is_paused || (was_connected && !sent) {
        None
    } else {
        Some((Instant::now(), pos))
    };
}

fn apply_playback(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    playback: &PlaybackInfo,
) -> bool {
    if !*connected {
        return false;
    }

    let activity = build_activity(playback);
    if let Err(err) = client.set_activity(&activity) {
        log_discord(&format!("[Discord RPC] Failed to set activity: {err}"));
        mark_disconnected(
            client,
            connected,
            connected_flag,
            next_reconnect_at,
            current_backoff,
        );
        false
    } else {
        let pos_secs = playback.position.map_or(0, |d| d.as_secs());
        let dur_secs = playback.duration.map_or(0, |d| d.as_secs());
        log_discord(&format!(
            "[Discord RPC] Set activity (pos={pos_secs}s/{dur_secs}s, paused={})",
            playback.is_paused
        ));
        true
    }
}

fn try_reconnect(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
    playback: Option<&PlaybackInfo>,
) {
    log_discord("[Discord RPC] Attempting reconnection...");
    match client.connect() {
        Ok(()) => {
            log_discord("[Discord RPC] Reconnected successfully");
            *connected = true;
            connected_flag.store(true, Ordering::Relaxed);
            *next_reconnect_at = None;
            *current_backoff = INITIAL_RECONNECT_INTERVAL;

            if let Some(info) = playback {
                let activity = build_activity(info);
                if let Err(err) = client.set_activity(&activity) {
                    log_discord(&format!(
                        "[Discord RPC] Failed to restore activity on reconnect: {err}"
                    ));
                    mark_disconnected(
                        client,
                        connected,
                        connected_flag,
                        next_reconnect_at,
                        current_backoff,
                    );
                }
            }
        }
        Err(err) => {
            log_discord(&format!("[Discord RPC] Reconnection failed: {err}"));
            mark_disconnected(
                client,
                connected,
                connected_flag,
                next_reconnect_at,
                current_backoff,
            );
        }
    }
}

fn mark_disconnected(
    client: &mut DiscordClient,
    connected: &mut bool,
    connected_flag: &Arc<AtomicBool>,
    next_reconnect_at: &mut Option<Instant>,
    current_backoff: &mut Duration,
) {
    client.disconnect();
    *connected = false;
    connected_flag.store(false, Ordering::Relaxed);
    *next_reconnect_at = Some(Instant::now() + *current_backoff);
    *current_backoff = (*current_backoff * 2).min(MAX_RECONNECT_INTERVAL);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gif_content_type_accepts_octet_stream_and_rejects_other_types() {
        assert!(is_gif_content_type("image/gif"));
        assert!(is_gif_content_type("IMAGE/GIF; charset=binary"));
        assert!(is_gif_content_type("application/octet-stream"));
        assert!(is_gif_content_type("binary/octet-stream"));
        assert!(!is_gif_content_type("text/html"));
        assert!(!is_gif_content_type("image/png"));
        assert!(!is_gif_content_type(""));
    }

    #[test]
    fn animated_small_image_is_applied_only_when_no_custom_image_exists() {
        let mut default_playback = PlaybackInfo::new("Song", "Artist");
        assert!(apply_animated_small_image_if_unset(&mut default_playback));
        assert_eq!(
            default_playback.small_image.as_deref(),
            Some(ANIMATED_SMALL_IMAGE)
        );

        let mut custom_playback =
            PlaybackInfo::new("Song", "Artist").with_small_image("custom_asset");
        assert!(!apply_animated_small_image_if_unset(&mut custom_playback));
        assert_eq!(
            custom_playback.small_image.as_deref(),
            Some("custom_asset")
        );
    }

    #[test]
    fn animated_small_image_treats_blank_override_as_unset() {
        let mut playback = PlaybackInfo::new("Song", "Artist").with_small_image("  ");
        assert!(apply_animated_small_image_if_unset(&mut playback));
        assert_eq!(playback.small_image.as_deref(), Some(ANIMATED_SMALL_IMAGE));
    }

    #[test]
    fn test_worker_lifecycle_and_channel_drain() {
        let mut worker = DiscordWorker::spawn("dummy_id").expect("spawn worker");
        assert!(!worker.is_connected());
        let track = PlaybackInfo::new("Title", "Artist");
        let artwork = ArtworkRequest::new(
            "ytmusic",
            Some("vid1".into()),
            "https://example.com/art.jpg",
        );
        worker.track_changed(track, Some(artwork));
        worker.position_changed(Duration::from_secs(10));
        worker.paused();
        worker.resumed(Duration::from_secs(10));
        worker.clear();
        worker.shutdown();
    }

    #[test]
    fn test_worker_seek_and_pause_resume_commands() {
        let mut worker = DiscordWorker::spawn("dummy_id").expect("spawn worker");
        let track = PlaybackInfo::new("Title", "Artist")
            .with_position(Duration::from_secs(10))
            .with_duration(Duration::from_secs(300));
        worker.track_changed(track, None);

        // Small incremental tick (<= 2s should not trigger redundant seek)
        worker.position_changed(Duration::from_secs(11));

        // Forward seek (> 2s)
        worker.position_changed(Duration::from_secs(50));

        // Backward seek (> 2s)
        worker.position_changed(Duration::from_secs(20));

        // Pause
        worker.paused();

        // Position event while paused
        worker.position_changed(Duration::from_secs(20));

        // Resume at position
        worker.resumed(Duration::from_secs(20));

        worker.clear();
        worker.shutdown();
    }

    #[test]
    fn test_worker_discovers_duration_dynamically() {
        let mut worker = DiscordWorker::spawn("dummy_id").expect("spawn worker");
        // Start track with unknown duration
        let track = PlaybackInfo::new("Stream Title", "Stream Artist");
        assert!(track.duration.is_none());
        worker.track_changed(track, None);

        // First position update delivers newly discovered duration from MPV
        worker.playback_progress(Duration::from_secs(1), Some(Duration::from_secs(210)));

        worker.clear();
        worker.shutdown();
    }

    #[test]
    fn test_step17_playback_state_consistency_lifecycle() {
        let mut worker = DiscordWorker::spawn("dummy_id").expect("spawn worker");

        // Track changed: publish new title and artist, trigger asynchronous artwork resolve
        let track =
            PlaybackInfo::new("Track A", "Artist A").with_duration(Duration::from_secs(180));
        let artwork = ArtworkRequest::new(
            "spotify",
            Some("track_1".into()),
            "https://example.com/art.jpg",
        );
        worker.track_changed(track, Some(artwork));

        // Position changed: update timestamps, never trigger artwork upload
        worker.playback_progress(Duration::from_secs(5), Some(Duration::from_secs(180)));

        // Paused: freeze/remove timestamps, keep existing artwork
        worker.paused();

        // Resumed: recalculate timestamps, keep existing artwork
        worker.resumed(Duration::from_secs(5));

        // Track finished / Playback stopped: clear activity, keep cache entry
        worker.clear();

        worker.shutdown();
    }

    #[test]
    fn test_worker_reconnect_exponential_backoff_and_reset() {
        let mut client = DiscordClient::new("dummy");
        let mut connected = true;
        let flag = Arc::new(AtomicBool::new(true));
        let mut next_at = None;
        let mut backoff = INITIAL_RECONNECT_INTERVAL;

        // Successive disconnections double backoff interval up to MAX_RECONNECT_INTERVAL (60s)
        mark_disconnected(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
        );
        assert_eq!(backoff, Duration::from_secs(10));
        assert!(!connected);
        assert!(!flag.load(Ordering::Relaxed));
        assert!(next_at.is_some());

        mark_disconnected(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
        );
        assert_eq!(backoff, Duration::from_secs(20));

        mark_disconnected(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
        );
        assert_eq!(backoff, Duration::from_secs(40));

        mark_disconnected(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
        );
        assert_eq!(backoff, Duration::from_secs(60));

        // Clamped at MAX_RECONNECT_INTERVAL (60s)
        mark_disconnected(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
        );
        assert_eq!(backoff, Duration::from_secs(60));
    }

    #[test]
    fn test_worker_shutdown_is_idempotent() {
        let mut worker = DiscordWorker::spawn("dummy_id").expect("spawn worker");
        assert!(!worker.is_connected());
        worker.shutdown();
        // Second shutdown must be a safe no-op
        worker.shutdown();
        drop(worker);
    }

    #[test]
    fn test_worker_test_recorder_and_channel_drain() {
        let (worker, rx) = DiscordWorker::spawn_test_recorder();
        let track = PlaybackInfo::new("Track 1", "Artist 1");
        worker.track_changed(track, None);
        worker.paused();
        worker.resumed(Duration::from_secs(10));
        worker.clear();

        assert!(matches!(
            rx.try_recv(),
            Ok(DiscordCommand::TrackChanged { .. })
        ));
        assert!(matches!(rx.try_recv(), Ok(DiscordCommand::Paused)));
        assert!(matches!(rx.try_recv(), Ok(DiscordCommand::Resumed(_))));
        assert!(matches!(rx.try_recv(), Ok(DiscordCommand::Clear)));
    }

    #[test]
    fn test_position_changed_checks_reconnect_deadline_when_disconnected() {
        let mut client = DiscordClient::new("dummy");
        let mut connected = false;
        let flag = Arc::new(AtomicBool::new(false));
        let mut current_playback = Some(
            PlaybackInfo::new("Song", "Artist")
                .with_position(Duration::from_secs(10))
                .with_duration(Duration::from_secs(200)),
        );

        // Case 1: Reconnect deadline has NOT yet arrived (in future)
        let mut next_at = Some(Instant::now() + Duration::from_secs(30));
        let mut backoff = Duration::from_secs(10);
        let mut last_sync = Some((Instant::now(), Duration::from_secs(10)));
        let mut artwork_pending_until = None;
        handle_position_changed(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            Duration::from_secs(11),
            Some(Duration::from_secs(200)),
        );
        // Should NOT attempt reconnect; backoff remains unchanged, position updated
        assert!(!connected);
        assert_eq!(backoff, Duration::from_secs(10));
        assert_eq!(
            current_playback.as_ref().unwrap().position,
            Some(Duration::from_secs(11))
        );

        // Case 2: Reconnect deadline HAS arrived (in the past)
        let mut next_at_past = Some(Instant::now() - Duration::from_secs(1));
        handle_position_changed(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at_past,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            Duration::from_secs(12),
            Some(Duration::from_secs(200)),
        );
        // Attempted reconnection! Since dummy client cannot connect to real Discord,
        // it fails and invokes mark_disconnected, doubling backoff from 10s to 20s
        assert!(!connected);
        assert_eq!(backoff, Duration::from_secs(20));
        assert!(next_at_past.unwrap() > Instant::now());
        assert_eq!(
            current_playback.as_ref().unwrap().position,
            Some(Duration::from_secs(12))
        );
    }

    #[test]
    fn test_track_changed_defers_activity_until_first_position_and_syncs_drift() {
        let mut client = DiscordClient::new("dummy");
        let mut connected = false;
        let flag = Arc::new(AtomicBool::new(false));
        let mut next_at = None;
        let mut backoff = Duration::from_secs(10);
        // When track begins loading in player, position is None
        let track = PlaybackInfo::new("Song", "Artist").with_duration(Duration::from_secs(200));
        assert!(track.position.is_none());
        let mut current_playback = Some(track);
        let mut last_sync = None;
        let mut artwork_pending_until = None;

        // Position event arrives when player actually starts (e.g. at 0.05s)
        handle_position_changed(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            Duration::from_millis(50),
            Some(Duration::from_secs(200)),
        );

        // Player position must be updated and last_sync established
        assert_eq!(
            current_playback.as_ref().unwrap().position,
            Some(Duration::from_millis(50))
        );
        assert!(last_sync.is_some());
    }

    #[test]
    fn test_pending_artwork_defers_initial_publish_and_publishes_once_resolved() {
        let mut client = DiscordClient::new("dummy");
        let mut connected = false;
        let flag = Arc::new(AtomicBool::new(false));
        let mut next_at = None;
        let mut backoff = Duration::from_secs(10);
        let mut current_playback = Some(PlaybackInfo::new("Song", "Artist"));
        let mut last_sync = None;
        let mut artwork_pending_until = Some(Instant::now() + Duration::from_secs(4));

        // First position event arrives while artwork is still resolving: hold initial publish
        handle_position_changed(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            Duration::from_millis(250),
            Some(Duration::from_secs(200)),
        );
        assert_eq!(
            current_playback.as_ref().unwrap().position,
            Some(Duration::from_millis(250))
        );
        assert!(last_sync.is_none());
        assert!(artwork_pending_until.is_some());

        // Artwork finishes resolving: attaches hosted URL and publishes once with live position
        handle_artwork_resolved(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            1,
            Ok(ArtworkResult {
                source_url: "https://i.scdn.co/image/abc".into(),
                hosted_url: "https://imgdb.io/i/abc.jpg".into(),
                local_path: std::path::PathBuf::from("abc.jpg"),
                content_hash: "hash".into(),
            }),
        );
        assert!(artwork_pending_until.is_none());
        assert_eq!(
            current_playback.as_ref().unwrap().large_image.as_deref(),
            Some("https://imgdb.io/i/abc.jpg")
        );
        assert!(last_sync.is_some());
        assert_eq!(last_sync.unwrap().1, Duration::from_millis(250));
    }

    #[test]
    fn test_expired_artwork_grace_period_publishes_fallback_on_next_position() {
        let mut client = DiscordClient::new("dummy");
        let mut connected = false;
        let flag = Arc::new(AtomicBool::new(false));
        let mut next_at = None;
        let mut backoff = Duration::from_secs(10);
        let mut current_playback = Some(PlaybackInfo::new("Song", "Artist"));
        let mut last_sync = None;
        let mut artwork_pending_until = Some(Instant::now() - Duration::from_millis(10));

        handle_position_changed(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            Duration::from_secs(4),
            Some(Duration::from_secs(200)),
        );
        assert!(artwork_pending_until.is_none());
        assert!(last_sync.is_some());
    }

    #[test]
    fn test_worker_explicit_seek_updates_paused_and_small_backward_delta() {
        let (worker, rx) = DiscordWorker::spawn_test_recorder();
        worker.seek(Duration::from_secs(42), Some(Duration::from_secs(200)));
        match rx.try_recv() {
            Ok(DiscordCommand::Seeked { position, duration }) => {
                assert_eq!(position, Duration::from_secs(42));
                assert_eq!(duration, Some(Duration::from_secs(200)));
            }
            other => panic!("Expected Seeked command, got {other:?}"),
        }

        let mut client = DiscordClient::new("dummy");
        let mut connected = false;
        let flag = Arc::new(AtomicBool::new(false));
        let mut next_at = None;
        let mut backoff = Duration::from_secs(10);
        let mut current_playback = Some(
            PlaybackInfo::new("Song", "Artist")
                .with_position(Duration::from_secs(1))
                .with_duration(Duration::from_secs(200))
                .with_paused(true),
        );
        let mut last_sync = None;
        let mut artwork_pending_until = None;

        // While paused, seeking still updates position without starting timestamps
        handle_position_update(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            None,
            Duration::from_secs(30),
            Some(Duration::from_secs(200)),
            true,
        );
        assert_eq!(
            current_playback.as_ref().unwrap().position,
            Some(Duration::from_secs(30))
        );
        assert!(current_playback.as_ref().unwrap().is_paused);
        assert!(last_sync.is_none());

        // Forced seek back to zero also updates position even when delta is under 2s
        if let Some(info) = current_playback.as_mut() {
            info.is_paused = false;
            info.position = Some(Duration::from_secs(1));
        }
        handle_position_update(
            &mut client,
            &mut connected,
            &flag,
            &mut next_at,
            &mut backoff,
            &mut current_playback,
            &mut last_sync,
            &mut artwork_pending_until,
            None,
            Duration::ZERO,
            Some(Duration::from_secs(200)),
            true,
        );
        assert_eq!(
            current_playback.as_ref().unwrap().position,
            Some(Duration::ZERO)
        );
        assert_eq!(last_sync.unwrap().1, Duration::ZERO);
    }

    #[test]
    fn test_sync_scheduler_coalesces_rapid_seeks_and_respects_rate_limit_window() {
        let base = Instant::now();
        let mut scheduler = SyncScheduler::default();
        scheduler.record_send(base);

        // Consecutive seeks within debounce window push out the flush deadline
        scheduler.schedule_seek(base + Duration::from_secs(4));
        assert!(!scheduler.can_send_now(
            base + Duration::from_secs(4) + Duration::from_millis(200),
            MIN_SEEK_SYNC_INTERVAL
        ));
        scheduler.schedule_seek(base + Duration::from_secs(4) + Duration::from_millis(300));
        let expected_ready =
            base + Duration::from_secs(4) + Duration::from_millis(300) + SEEK_DEBOUNCE;
        assert_eq!(
            scheduler.next_sync_at(
                base + Duration::from_secs(4) + Duration::from_millis(300),
                MIN_SEEK_SYNC_INTERVAL
            ),
            Some(expected_ready)
        );
        assert!(scheduler.can_send_now(expected_ready, MIN_SEEK_SYNC_INTERVAL));

        // Exhaust the 20s IPC budget and confirm the 5th seek waits cleanly for the oldest slot
        let mut scheduler2 = SyncScheduler::default();
        for i in 0..MAX_IPC_UPDATES_PER_WINDOW {
            scheduler2.record_send(base + Duration::from_secs(i as u64));
        }
        let burst_time = base + Duration::from_secs(4);
        scheduler2.schedule_seek(burst_time);
        assert_eq!(
            scheduler2.next_sync_at(burst_time, MIN_SEEK_SYNC_INTERVAL),
            Some(base + RATE_LIMIT_WINDOW)
        );
        assert!(!scheduler2.can_send_now(base + Duration::from_secs(19), MIN_SEEK_SYNC_INTERVAL));
        assert!(scheduler2.can_send_now(base + RATE_LIMIT_WINDOW, MIN_SEEK_SYNC_INTERVAL));
    }
}
