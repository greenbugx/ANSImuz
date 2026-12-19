use std::sync::mpsc::Sender;
use std::time::{Duration, Instant};

use super::state::{App, QueueFailureFallback};
use crate::music::{PlaybackSource, ResolveResponse, Track};
use crate::playback::{AudioPlayer, PlayerEvent, Repeat};

pub fn play_search_result(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
    index: usize,
) -> bool {
    let Some(mut track) = app.tracks.get(index).cloned() else {
        return false;
    };

    if let Some(cached) = crate::music::get_cached_track(&track) {
        track = cached.clone();
        if let Some(slot) = app.tracks.get_mut(index) {
            *slot = cached;
        }
    }
    play_track(
        app,
        player,
        player_tx,
        resolve_tx,
        track,
        PlaybackSource::SearchResult { index },
    )
}

pub fn play_queue_item(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
    index: usize,
) -> bool {
    let Some(mut entry) = app.queue.get(index).cloned() else {
        return false;
    };

    if let Some(cached) = crate::music::get_cached_track(&entry.track) {
        entry.track = cached.clone();
        if let Some(slot) = app.queue.get_mut(index) {
            slot.track = cached;
        }
    }

    let prefetched_slot = if index == 0 {
        app.consume_prefetch(entry.id)
    } else {
        None
    };

    let (track_to_play, direct_url) = if let Some(slot) = prefetched_slot {
        (slot.track, slot.direct_stream_url)
    } else {
        (entry.track, None)
    };

    let (resolved_direct, needs_youtube_resolve) =
        check_youtube_stream_resolve(app, player, &track_to_play, direct_url);

    if !track_to_play.has_stream_url() || needs_youtube_resolve {
        play_track_with_direct(
            app,
            player,
            player_tx,
            resolve_tx,
            track_to_play,
            PlaybackSource::Queue { entry_id: entry.id },
            resolved_direct,
        )
    } else {
        let next_entry_id = app.queue.get(index + 1).map(|e| e.id);
        let Some(removed) = app.remove_queue_item(index) else {
            return false;
        };
        let mut final_track = track_to_play;
        if final_track.spotify_id.is_none() {
            final_track.spotify_id = removed.track.spotify_id;
        }
        app.queue_failure_fallback = Some(QueueFailureFallback {
            pos: index,
            next_entry_id,
        });
        play_track_with_direct(
            app,
            player,
            player_tx,
            resolve_tx,
            final_track,
            PlaybackSource::Queue {
                entry_id: removed.id,
            },
            resolved_direct,
        )
    }
}

fn check_youtube_stream_resolve(
    app: &App,
    player: &AudioPlayer,
    track: &Track,
    direct_url: Option<String>,
) -> (Option<String>, bool) {
    let use_system_legacy = cfg!(feature = "legacy-ytdl")
        && app.settings.resolver == crate::config::ResolverMode::System;

    if !use_system_legacy
        && direct_url.is_none()
        && let Some(watch_url) = track.stream_url.as_deref()
        && crate::ytdlp::is_youtube_watch_url(watch_url)
        && AudioPlayer::cached_audio(watch_url).is_none()
    {
        if let Some(cached_stream) = crate::ytdlp::get_cached_stream(watch_url) {
            return (Some(cached_stream.url), false);
        }
        return (None, !player.is_mock());
    }

    (direct_url, false)
}

pub fn refill_queue_from_repeat_all(app: &mut App) -> bool {
    if app.repeat != Repeat::All {
        return false;
    }
    if app.history.is_empty() && app.current_track().is_none() {
        return false;
    }
    if let Some(current) = app.current_track().cloned() {
        app.push_history(current);
    }
    app.set_stopped();
    let history = std::mem::take(&mut app.history);
    for track in history {
        app.enqueue(track);
    }
    if app.shuffle {
        app.shuffle_queue();
    }
    !app.queue.is_empty()
}

pub fn play_next_queued(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
) -> bool {
    let can_refill = player.error().is_none() && refill_queue_from_repeat_all(app);
    if !app.queue.is_empty() || can_refill {
        return play_queue_item(app, player, player_tx, resolve_tx, 0);
    }
    false
}

pub fn play_next(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
) -> bool {
    if app.queue.is_empty() && !refill_queue_from_repeat_all(app) {
        app.set_status("QUEUE IS EMPTY");
        return false;
    }

    play_queue_item(app, player, player_tx, resolve_tx, 0)
}

pub fn play_previous(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
) -> bool {
    if let Some(prev) = app.history.pop_back() {
        if let Some(current) = app.current_track().cloned() {
            app.push_front_queue(current);
            app.set_stopped();
        }
        play_track(
            app,
            player,
            player_tx,
            resolve_tx,
            prev,
            PlaybackSource::History,
        );
        true
    } else if let Some(current) = app.current_track().cloned() {
        play_track(
            app,
            player,
            player_tx,
            resolve_tx,
            current,
            PlaybackSource::Current,
        );
        app.set_status("REPLAYING TRACK");
        true
    } else {
        app.set_status("NO PREVIOUS TRACK");
        false
    }
}

fn next_queue_index_on_failure(app: &mut App) -> Option<usize> {
    if app.queue.is_empty() {
        app.queue_failure_fallback = None;
        return None;
    }

    match app.queue_failure_fallback.take() {
        Some(QueueFailureFallback { pos, next_entry_id }) => {
            if let Some(id) = next_entry_id
                && let Some(idx) = app.queue.iter().position(|e| e.id == id)
            {
                return Some(idx);
            }
            (pos < app.queue.len()).then_some(pos)
        }
        None => Some(0),
    }
}

pub fn recover_queue_failure(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
) -> bool {
    // If a subsequent queued item exists after the failed position, try it.
    if let Some(next_idx) = next_queue_index_on_failure(app) {
        return play_queue_item(app, player, player_tx, resolve_tx, next_idx);
    }

    // If the previous track is still playing in the audio player, preserve it!
    if player.is_playing() && app.current_track().is_some() {
        return false;
    }

    // Queue is exhausted after failures: do NOT refill from Repeat::All to avoid endless retries!
    // Idle/stopped: push any ended track to history and clear playback state
    if let Some(current) = app.current_track().cloned() {
        app.push_history(current);
    }
    app.set_stopped();
    clear_discord_presence(app);
    false
}

pub fn seek_playback(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: &Sender<PlayerEvent>,
    delta_secs: f64,
) {
    if !delta_secs.is_finite() {
        return;
    }
    let Some(duration_secs) = app.current_track().map(|t| {
        t.duration_ms
            .filter(|&ms| ms > 0)
            .map(|ms| ms as f64 / 1000.0)
    }) else {
        return;
    };

    let current_secs = app.current_position.map_or(0.0, |d| d.as_secs_f64());
    let mut target_secs = (current_secs + delta_secs).max(0.0);
    if let Some(dur) = duration_secs {
        target_secs = target_secs.min(dur);
    }
    if (target_secs - current_secs).abs() < 0.05
        && app
            .seek_sync
            .is_none_or(|(_, _, prev_target)| (target_secs - prev_target).abs() < 0.05)
    {
        return;
    }

    if let Err(error) = player.seek(target_secs) {
        app.set_status(format!("SEEK ERROR: {error}"));
        return;
    }

    // Preserve earlier origin only when stepping further in the same direction
    let origin_secs = match app.seek_sync {
        Some((_, prev, prev_target))
            if (target_secs - current_secs) * (prev_target - prev) > 0.0 =>
        {
            prev
        }
        _ => current_secs,
    };
    if (target_secs - origin_secs).abs() >= 0.1 {
        app.seek_sync = Some((
            Instant::now() + Duration::from_millis(1500),
            origin_secs,
            target_secs,
        ));
    } else {
        app.seek_sync = None;
    }

    let generation = player.generation();
    app.playback_generation = generation;
    let pos_dur = Duration::from_secs_f64(target_secs);
    let dur_opt = duration_secs.map(Duration::from_secs_f64);
    app.current_position = Some(pos_dur);

    if let Some(lyrics) = &app.lyrics_state.lyrics {
        app.lyrics_synchronizer
            .sync_position(generation, target_secs, duration_secs, lyrics);
    }

    if let Some(worker) = &app.discord_worker {
        worker.seek(pos_dur, dur_opt);
    }

    let _ = player_tx.send(PlayerEvent::Position {
        generation,
        elapsed: target_secs,
        duration: duration_secs,
    });
}

pub fn handle_player_event(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: &Sender<PlayerEvent>,
    resolve_tx: &Sender<ResolveResponse>,
    event: PlayerEvent,
    playback: &mut Option<(f64, Option<f64>)>,
) -> bool {
    let current = player.generation();
    match event {
        PlayerEvent::Position {
            generation,
            elapsed,
            duration,
        } => {
            if generation != current {
                return false;
            }
            if let Some((until, prev_secs, target_secs)) = app.seek_sync {
                if Instant::now() >= until {
                    app.seek_sync = None;
                } else {
                    let jump = (target_secs - prev_secs).abs();
                    let target_dist = (elapsed - target_secs).abs();
                    let prev_dist = (elapsed - prev_secs).abs();
                    if jump > 0.1 && target_dist > (jump * 0.4).min(1.5) && prev_dist < target_dist
                    {
                        return false;
                    }
                }
            }
            app.playback_generation = generation;
            let pos_dur = Duration::from_secs_f64(elapsed);
            let dur_opt = duration.filter(|&d| d > 0.0).map(Duration::from_secs_f64);
            if let Some(track) = app.current_track_mut()
                && track.duration_ms.is_none()
                && let Some(dur_sec) = duration
                && dur_sec > 0.0
            {
                track.duration_ms = Some((dur_sec * 1000.0) as u64);
            }
            app.current_position = Some(pos_dur);
            *playback = Some((elapsed, duration));
            if let Some(worker) = &app.discord_worker {
                worker.playback_progress(pos_dur, dur_opt);
            }
            if let Some(lyrics) = &app.lyrics_state.lyrics {
                app.lyrics_synchronizer
                    .sync_position(generation, elapsed, duration, lyrics);
            }
            true
        }
        PlayerEvent::Ended { generation } => {
            if generation != current {
                return false;
            }
            app.current_position = None;
            *playback = None;
            if let Some(lyrics) = &app.lyrics_state.lyrics {
                app.lyrics_synchronizer.sync_ended(generation, lyrics);
            }
            if app.is_resolving() {
                retire_active_track_while_resolving(app);
            } else {
                handle_playback_ended(app, player, player_tx.clone(), resolve_tx.clone());
            }
            true
        }
        PlayerEvent::Failed {
            generation,
            message,
        } => {
            if generation != current {
                return false;
            }
            app.current_position = None;
            *playback = None;
            app.lyrics_synchronizer.reset();
            if app.is_resolving() {
                player.record_error(message.to_string());
                retire_active_track_while_resolving(app);
            } else {
                handle_playback_failed(
                    app,
                    player,
                    player_tx.clone(),
                    resolve_tx.clone(),
                    &message,
                );
            }
            true
        }
    }
}

fn clear_discord_presence(app: &App) {
    if let Some(worker) = &app.discord_worker {
        worker.clear();
    }
    if let Some(worker) = &app.lyrics_worker {
        worker.clear();
    }
}

fn retire_active_track_while_resolving(app: &mut App) {
    if app.current_track().is_some() {
        clear_discord_presence(app);
    }
    app.finish_active_track_while_resolving();
}

pub fn handle_playback_ended(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
) -> bool {
    if app.is_resolving() {
        retire_active_track_while_resolving(app);
        return true;
    }

    if app.repeat == Repeat::One
        && let Some(track) = app.current_track().cloned()
    {
        play_track(
            app,
            player,
            player_tx,
            resolve_tx,
            track,
            PlaybackSource::Current,
        );
        return true;
    }

    if play_next_queued(app, player, player_tx, resolve_tx) {
        return true;
    }

    if let Some(current) = app.current_track().cloned() {
        app.push_history(current);
    }
    app.set_stopped();
    app.queue_failure_fallback = None;
    app.set_status("PLAYBACK ENDED");
    clear_discord_presence(app);
    false
}

fn is_expired_or_forbidden_error(message: &str) -> bool {
    let low = message.to_ascii_lowercase();
    low.contains("403")
        || low.contains("410")
        || low.contains("loading failed")
        || low.contains("-13")
}

pub fn handle_playback_failed(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
    message: &str,
) -> bool {
    player.record_error(message.to_string());
    if app.is_resolving() {
        retire_active_track_while_resolving(app);
        return true;
    }

    if !app.active_direct_retried
        && is_expired_or_forbidden_error(message)
        && let Some(current) = app.current_track().cloned()
        && let Some(watch_url) = current.stream_url.as_deref()
        && crate::ytdlp::is_youtube_watch_url(watch_url)
        && AudioPlayer::cached_audio(watch_url).is_none()
    {
        crate::ytdlp::evict_cached_stream(watch_url);
        app.active_direct_retried = true;
        return play_track_with_direct(
            app,
            player,
            player_tx,
            resolve_tx,
            current,
            PlaybackSource::Current,
            None,
        );
    }

    app.active_direct_retried = false;
    app.set_status(format!("PLAYER ERROR: {}", message));
    if let Some(current) = app.current_track().cloned() {
        app.push_history(current);
    }
    app.set_stopped();

    if let Some(next_idx) = next_queue_index_on_failure(app) {
        play_queue_item(app, player, player_tx, resolve_tx, next_idx)
    } else {
        clear_discord_presence(app);
        false
    }
}

pub fn advance_playback(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
) -> bool {
    if app.is_resolving() {
        retire_active_track_while_resolving(app);
        return true;
    }

    if player.error().is_some() {
        let err = player.error().unwrap().to_string();
        handle_playback_failed(app, player, player_tx, resolve_tx, &err)
    } else {
        handle_playback_ended(app, player, player_tx, resolve_tx)
    }
}

pub fn play_track(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
    track: Track,
    source: PlaybackSource,
) -> bool {
    play_track_with_direct(app, player, player_tx, resolve_tx, track, source, None)
}

pub fn play_track_with_direct(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: Sender<PlayerEvent>,
    resolve_tx: Sender<ResolveResponse>,
    mut track: Track,
    source: PlaybackSource,
    direct_url: Option<String>,
) -> bool {
    if let Some(cached) = crate::music::get_cached_track(&track) {
        track = cached.clone();
        if let PlaybackSource::SearchResult { index } = source
            && let Some(slot) = app.tracks.get_mut(index)
        {
            *slot = cached;
        }
    }

    let (resolved_direct, needs_youtube_resolve) =
        check_youtube_stream_resolve(app, player, &track, direct_url);

    if !track.has_stream_url() || needs_youtube_resolve {
        app.cancel_pending_resolution();
        let generation = app.resolve_generation;
        app.set_resolving(track.clone(), source);
        match source {
            PlaybackSource::SearchResult { index } => {
                app.selected = index;
                app.pending_queue_entry_id = None;
            }
            PlaybackSource::Queue { entry_id } => {
                app.pending_queue_entry_id = Some(entry_id);
            }
            PlaybackSource::History | PlaybackSource::Current => {
                app.pending_queue_entry_id = None;
            }
        }
        app.set_status(format!("RESOLVING: {} — {}…", track.title, track.artist));
        if !player.is_mock() {
            crate::music::spawn_resolve(track, source, generation, resolve_tx);
        }
        return true;
    }

    app.cancel_pending_resolution();
    match start_playback_with_direct(
        app,
        player,
        player_tx.clone(),
        track,
        source,
        resolved_direct,
    ) {
        Ok(()) => true,
        Err(error) => {
            if let PlaybackSource::Queue { .. } = source {
                app.set_status(format!("PLAYER ERROR: {error}"));
                recover_queue_failure(app, player, player_tx, resolve_tx)
            } else {
                false
            }
        }
    }
}

pub fn start_playback(
    app: &mut App,
    player: &mut AudioPlayer,
    events: Sender<PlayerEvent>,
    track: Track,
    source: PlaybackSource,
) -> Result<(), String> {
    start_playback_with_direct(app, player, events, track, source, None)
}

pub fn start_playback_with_direct(
    app: &mut App,
    player: &mut AudioPlayer,
    events: Sender<PlayerEvent>,
    track: Track,
    source: PlaybackSource,
    direct_url: Option<String>,
) -> Result<(), String> {
    let raw_stream = track.stream_url.as_deref().unwrap_or_default();
    let disk_cached = AudioPlayer::cached_audio(raw_stream);
    let headers = if disk_cached.is_none() {
        crate::ytdlp::get_cached_stream(raw_stream)
            .map(|s| s.headers)
            .unwrap_or_default()
    } else {
        Vec::new()
    };
    let audio_source = disk_cached
        .map(|path| path.to_string_lossy().into_owned())
        .or(direct_url)
        .unwrap_or_else(|| raw_stream.to_string());

    if app
        .current_track()
        .is_none_or(|cur| !cur.same_identity(&track))
    {
        app.active_direct_retried = false;
    }

    let play_res = if cfg!(feature = "legacy-ytdl")
        && app.settings.resolver == crate::config::ResolverMode::System
        && crate::ytdlp::is_youtube_watch_url(&audio_source)
    {
        player.play(&audio_source, app.volume, events)
    } else {
        player.play_direct(&audio_source, &headers, app.volume, events)
    };

    match play_res {
        Ok(()) => {
            if let Some(old) = app.current_track().cloned()
                && !old.same_identity(&track)
            {
                app.push_history(old);
            }
            app.set_playing(track.clone());
            app.set_status(format!("PLAYING: {} — {}", track.title, track.artist));

            match source {
                PlaybackSource::SearchResult { index } => {
                    app.playing = Some(index);
                    app.selected = index;
                    app.queue_failure_fallback = None;
                }
                PlaybackSource::History => {
                    app.playing = None;
                    app.queue_failure_fallback = None;
                }
                PlaybackSource::Queue { .. } | PlaybackSource::Current => {
                    app.playing = None;
                }
            }

            if let Some(next_queue) = app.queue.first()
                && let Some(art_url) = &next_queue.track.art_url
            {
                let _ = crate::artwork::prefetch(art_url);
            }

            maybe_prefetch_next(app);

            if app.settings.audio_cache
                && let Some(stream_url) = &track.stream_url
            {
                player.prefetch_later(stream_url, 15);
            }

            if let Some(worker) = &app.discord_worker {
                let info = crate::discord::PlaybackInfo::from(&track);
                let artwork = crate::discord::artwork::ArtworkRequest::from_track(&track);
                worker.track_changed(info, artwork);
            }
            if let Some(worker) = &app.lyrics_worker {
                worker.fetch(track.clone());
            }
            app.playback_generation = player.generation();
            app.lyrics_synchronizer.reset();
            app.lyrics_scroll_offset = 0;
            app.lyrics_auto_scroll = true;
            Ok(())
        }
        Err(error) => {
            if let Some(old) = app.current_track().cloned()
                && !old.same_identity(&track)
            {
                app.push_history(old);
            }
            app.set_stopped();
            if !matches!(
                source,
                PlaybackSource::Queue { .. } | PlaybackSource::Current
            ) {
                app.queue_failure_fallback = None;
            }
            app.set_status(format!("PLAYER ERROR: {}", error));
            if let Some(worker) = &app.discord_worker {
                worker.clear();
            }
            if let Some(worker) = &app.lyrics_worker {
                worker.clear();
            }
            Err(error)
        }
    }
}

pub fn maybe_prefetch_next(app: &mut App) {
    app.maybe_prefetch_next();
}

pub fn handle_prefetch_response(
    app: &mut App,
    player: &AudioPlayer,
    resp: crate::music::PrefetchResolveResponse,
) {
    if resp.prefetch_generation != app.prefetch_generation {
        return;
    }

    if app.prefetch_in_flight == Some(resp.entry_id) {
        app.prefetch_in_flight = None;
    }

    match resp.result {
        Ok((resolved, direct_url)) => {
            if app.queue.first().map(|e| e.id) == Some(resp.entry_id) {
                if app.settings.audio_cache
                    && let Some(watch_url) = &resolved.stream_url
                {
                    player.prefetch_later(watch_url, 0);
                }
                app.prefetch_slot = Some(crate::app::state::PrefetchSlot {
                    entry_id: resp.entry_id,
                    track: resolved,
                    direct_stream_url: direct_url,
                });
            }
        }
        Err(_) => {
            // Silently ignore prefetch failures; normal resolve path handles fallbacks.
        }
    }
}

pub fn now_playing(app: &App) -> String {
    app.current_track()
        .map(|t| format!("PLAYING: {} — {}", t.title, t.artist))
        .unwrap_or_else(|| "PLAYING".into())
}

pub fn handle_resolve_response(
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: &Sender<PlayerEvent>,
    resolve_tx: &Sender<ResolveResponse>,
    response: ResolveResponse,
) -> bool {
    if response.generation != app.resolve_generation {
        return false;
    }

    match response.result {
        Ok(resolved) => {
            app.consecutive_resolve_failures = 0;
            crate::music::cache_resolved_track(&resolved);
            let direct_url = response.direct.map(|d| d.url);

            match response.source {
                PlaybackSource::SearchResult { index } => {
                    let Some(slot) = app.tracks.get_mut(index) else {
                        app.cancel_pending_resolution();
                        app.set_status(if app.current_track().is_some() && player.is_playing() {
                            now_playing(app)
                        } else {
                            "RESOLVE CANCELLED".to_string()
                        });
                        return false;
                    };

                    let is_same = slot.matches_identity(
                        response.spotify_id.as_deref(),
                        &response.title,
                        &response.artist,
                    );

                    if !is_same {
                        app.cancel_pending_resolution();
                        app.set_status(if app.current_track().is_some() && player.is_playing() {
                            now_playing(app)
                        } else {
                            "RESOLVE CANCELLED".to_string()
                        });
                        return false;
                    }

                    *slot = resolved.clone();

                    if let Err(error) = start_playback_with_direct(
                        app,
                        player,
                        player_tx.clone(),
                        resolved,
                        PlaybackSource::SearchResult { index },
                        direct_url,
                    ) {
                        app.set_status(format!("PLAYER ERROR: {error}"));
                        return false;
                    }

                    true
                }
                PlaybackSource::Queue { entry_id } => {
                    if let Some(pos) = app.queue.iter().position(|e| e.id == entry_id) {
                        let next_entry_id = app.queue.get(pos + 1).map(|e| e.id);
                        let entry = app.remove_queue_item(pos).expect("valid queue item");
                        let mut track = resolved;
                        track.spotify_id = entry.track.spotify_id;
                        app.queue_failure_fallback =
                            Some(QueueFailureFallback { pos, next_entry_id });
                        if let Err(error) = start_playback_with_direct(
                            app,
                            player,
                            player_tx.clone(),
                            track,
                            PlaybackSource::Queue { entry_id },
                            direct_url,
                        ) {
                            app.set_status(format!("PLAYER ERROR: {error}"));
                            return recover_queue_failure(
                                app,
                                player,
                                player_tx.clone(),
                                resolve_tx.clone(),
                            );
                        }
                        true
                    } else {
                        app.cancel_pending_resolution();
                        false
                    }
                }
                PlaybackSource::History | PlaybackSource::Current => {
                    if let Err(error) = start_playback_with_direct(
                        app,
                        player,
                        player_tx.clone(),
                        resolved,
                        response.source,
                        direct_url,
                    ) {
                        app.set_status(format!("PLAYER ERROR: {error}"));
                        return false;
                    }
                    true
                }
            }
        }
        Err(error) => {
            let is_local_setup_error = error.contains("No module named")
                || error.contains("Backend directory does not exist")
                || error.contains("Backend bridge script not found")
                || error.contains("Missing JavaScript runtime");
            if is_local_setup_error {
                app.consecutive_resolve_failures = 0;
            } else {
                app.consecutive_resolve_failures =
                    app.consecutive_resolve_failures.saturating_add(1);
            }
            let display_error = if !is_local_setup_error
                && (error.contains("YouTube changed")
                    || error.contains(":update-ytdlp")
                    || (app.consecutive_resolve_failures >= 3 && !error.contains("cooldown")))
            {
                "YouTube changed, run :update-ytdlp".to_string()
            } else {
                format!("RESOLVE ERROR: {error}")
            };
            app.set_status(display_error);
            app.cancel_pending_resolution();

            if let PlaybackSource::Queue { entry_id } = response.source {
                let fallback = app.queue.iter().position(|e| e.id == entry_id).map(|pos| {
                    let next_entry_id = app.queue.get(pos + 1).map(|e| e.id);
                    app.remove_queue_item(pos);
                    QueueFailureFallback { pos, next_entry_id }
                });
                if fallback.is_some() || app.queue.is_empty() {
                    app.queue_failure_fallback = fallback;
                    recover_queue_failure(app, player, player_tx.clone(), resolve_tx.clone());
                }
            }

            false
        }
    }
}

#[cfg(test)]
mod tests {
    use std::sync::mpsc::{Receiver, Sender, TryRecvError, channel};

    use super::*;
    use crate::discord::worker::{DiscordCommand, DiscordWorker};

    struct TestHarness {
        app: App,
        player: AudioPlayer,
        player_tx: Sender<PlayerEvent>,
        _player_rx: Receiver<PlayerEvent>,
        resolve_tx: Sender<ResolveResponse>,
        _resolve_rx: Receiver<ResolveResponse>,
        discord_rx: Receiver<DiscordCommand>,
        playback: Option<(f64, Option<f64>)>,
    }

    impl TestHarness {
        fn new_with_active_and_resolving() -> (Self, u64) {
            let mut app = App::new();
            let mut player = AudioPlayer::new_mock();
            let (player_tx, player_rx) = channel();
            let (resolve_tx, resolve_rx) = channel();
            let (discord_worker, discord_rx) = DiscordWorker::spawn_test_recorder();
            app.discord_worker = Some(discord_worker);

            let track_a = Track::new("Song A", "Artist A")
                .with_provider("ytmusic")
                .with_stream_url("https://example.com/a")
                .with_duration_ms(180_000);
            let track_b = Track::new("Song B", "Artist B")
                .with_provider("spotify")
                .with_spotify_id("sp_b");
            app.tracks = vec![track_a.clone(), track_b.clone()];

            play_track(
                &mut app,
                &mut player,
                player_tx.clone(),
                resolve_tx.clone(),
                track_a,
                PlaybackSource::SearchResult { index: 0 },
            );
            assert!(
                matches!(
                    discord_rx.try_recv(),
                    Ok(DiscordCommand::TrackChanged { .. })
                ),
                "starting Track A must publish Discord presence"
            );

            let active_gen = player.generation();
            app.set_resolving(track_b, PlaybackSource::SearchResult { index: 1 });
            assert!(app.is_resolving());
            assert_eq!(
                app.current_track().map(|t| t.title.as_str()),
                Some("Song A")
            );

            (
                Self {
                    app,
                    player,
                    player_tx,
                    _player_rx: player_rx,
                    resolve_tx,
                    _resolve_rx: resolve_rx,
                    discord_rx,
                    playback: Some((42.0, Some(180.0))),
                },
                active_gen,
            )
        }
    }

    #[test]
    fn test_player_ended_while_resolving_clears_discord_and_resolve_failure_stays_stopped() {
        let (mut h, active_gen) = TestHarness::new_with_active_and_resolving();

        let handled = handle_player_event(
            &mut h.app,
            &mut h.player,
            &h.player_tx,
            &h.resolve_tx,
            PlayerEvent::Ended {
                generation: active_gen,
            },
            &mut h.playback,
        );
        assert!(handled);
        assert!(h.playback.is_none());
        assert!(h.app.is_resolving());
        assert!(h.app.current_track().is_none());
        assert!(h.app.playing.is_none());
        assert_eq!(h.app.history.len(), 1);
        assert_eq!(h.app.history[0].title, "Song A");
        assert!(
            matches!(h.discord_rx.try_recv(), Ok(DiscordCommand::Clear)),
            "retiring active playback during resolution must clear Discord presence"
        );
        assert!(matches!(h.discord_rx.try_recv(), Err(TryRecvError::Empty)));

        let response = ResolveResponse {
            generation: h.app.resolve_generation,
            source: PlaybackSource::SearchResult { index: 1 },
            spotify_id: Some("sp_b".into()),
            title: "Song B".into(),
            artist: "Artist B".into(),
            result: Err("resolve failed".into()),
            direct: None,
        };
        assert!(!handle_resolve_response(
            &mut h.app,
            &mut h.player,
            &h.player_tx,
            &h.resolve_tx,
            response,
        ));
        assert!(h.app.playback_state.is_stopped());
        assert!(h.app.current_track().is_none());
        assert!(matches!(h.discord_rx.try_recv(), Err(TryRecvError::Empty)));
    }

    #[test]
    fn test_player_failed_while_resolving_clears_discord_and_cancel_leaves_stopped() {
        let (mut h, active_gen) = TestHarness::new_with_active_and_resolving();

        let handled = handle_player_event(
            &mut h.app,
            &mut h.player,
            &h.player_tx,
            &h.resolve_tx,
            PlayerEvent::Failed {
                generation: active_gen,
                message: "stream error".into(),
            },
            &mut h.playback,
        );
        assert!(handled);
        assert!(h.playback.is_none());
        assert!(h.app.is_resolving());
        assert!(h.app.current_track().is_none());
        assert_eq!(h.player.error(), Some("stream error"));
        assert!(
            matches!(h.discord_rx.try_recv(), Ok(DiscordCommand::Clear)),
            "failing active playback during resolution must clear Discord presence"
        );
        assert!(matches!(h.discord_rx.try_recv(), Err(TryRecvError::Empty)));

        // Calling again after active track already retired must not spam duplicate clears.
        assert!(advance_playback(
            &mut h.app,
            &mut h.player,
            h.player_tx.clone(),
            h.resolve_tx.clone(),
        ));
        assert!(matches!(h.discord_rx.try_recv(), Err(TryRecvError::Empty)));

        h.app.cancel_pending_resolution();
        assert!(h.app.playback_state.is_stopped());
        assert!(h.app.current_track().is_none());
        assert!(matches!(h.discord_rx.try_recv(), Err(TryRecvError::Empty)));
    }

    #[test]
    fn test_direct_playback_retirement_helpers_clear_discord_while_resolving() {
        let (mut h_end, _) = TestHarness::new_with_active_and_resolving();
        assert!(handle_playback_ended(
            &mut h_end.app,
            &mut h_end.player,
            h_end.player_tx.clone(),
            h_end.resolve_tx.clone(),
        ));
        assert!(h_end.app.current_track().is_none());
        assert!(matches!(
            h_end.discord_rx.try_recv(),
            Ok(DiscordCommand::Clear)
        ));

        let (mut h_fail, _) = TestHarness::new_with_active_and_resolving();
        assert!(handle_playback_failed(
            &mut h_fail.app,
            &mut h_fail.player,
            h_fail.player_tx.clone(),
            h_fail.resolve_tx.clone(),
            "fatal err",
        ));
        assert!(h_fail.app.current_track().is_none());
        assert_eq!(h_fail.player.error(), Some("fatal err"));
        assert!(matches!(
            h_fail.discord_rx.try_recv(),
            Ok(DiscordCommand::Clear)
        ));

        let (mut h_adv, _) = TestHarness::new_with_active_and_resolving();
        assert!(advance_playback(
            &mut h_adv.app,
            &mut h_adv.player,
            h_adv.player_tx.clone(),
            h_adv.resolve_tx.clone(),
        ));
        assert!(h_adv.app.current_track().is_none());
        assert!(matches!(
            h_adv.discord_rx.try_recv(),
            Ok(DiscordCommand::Clear)
        ));
    }

    #[test]
    fn test_resolve_failure_with_active_track_still_playing_keeps_discord_presence() {
        let (mut h, _) = TestHarness::new_with_active_and_resolving();

        let response = ResolveResponse {
            generation: h.app.resolve_generation,
            source: PlaybackSource::SearchResult { index: 1 },
            spotify_id: Some("sp_b".into()),
            title: "Song B".into(),
            artist: "Artist B".into(),
            result: Err("resolve failed".into()),
            direct: None,
        };
        assert!(!handle_resolve_response(
            &mut h.app,
            &mut h.player,
            &h.player_tx,
            &h.resolve_tx,
            response,
        ));
        assert!(!h.app.is_resolving());
        assert!(h.app.is_playing());
        assert_eq!(
            h.app.current_track().map(|t| t.title.as_str()),
            Some("Song A")
        );
        assert!(
            matches!(h.discord_rx.try_recv(), Err(TryRecvError::Empty)),
            "Discord presence must not be cleared when Track A keeps playing"
        );
    }

    #[test]
    fn test_discord_playback_lifecycle_position_switching_and_stale_rejection() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        let (discord_worker, discord_rx) = DiscordWorker::spawn_test_recorder();
        app.discord_worker = Some(discord_worker);

        let t1 = Track::new("Song 1", "Artist 1")
            .with_provider("ytmusic")
            .with_stream_url("https://example.com/1")
            .with_duration_ms(200_000);
        let t2 = Track::new("Song 2", "Artist 2")
            .with_provider("ytmusic")
            .with_stream_url("https://example.com/2")
            .with_duration_ms(200_000);
        app.tracks = vec![t1.clone(), t2.clone()];

        // Starting a track sends Discord activity
        play_track(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
            t1,
            PlaybackSource::SearchResult { index: 0 },
        );
        let gen1 = player.generation();
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::TrackChanged { .. })
        ));

        // Playback progress reaches Discord worker
        let mut playback_pos = None;
        let handled_pos = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation: gen1,
                elapsed: 15.0,
                duration: Some(200.0),
            },
            &mut playback_pos,
        );
        assert!(handled_pos);
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::PositionChanged { .. })
        ));

        // Stale playback events cannot update Discord presence
        let handled_stale = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation: gen1 - 1, // Stale generation
                elapsed: 30.0,
                duration: Some(200.0),
            },
            &mut playback_pos,
        );
        assert!(!handled_stale);
        assert!(matches!(discord_rx.try_recv(), Err(TryRecvError::Empty)));

        // Switching tracks updates Discord activity
        play_track(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
            t2,
            PlaybackSource::SearchResult { index: 1 },
        );
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::TrackChanged { .. })
        ));

        // Track completion clears Discord activity
        assert!(!handle_playback_ended(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
        ));
        assert!(matches!(discord_rx.try_recv(), Ok(DiscordCommand::Clear)));

        // Recover queue failure clears Discord activity
        recover_queue_failure(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
        assert!(matches!(discord_rx.try_recv(), Ok(DiscordCommand::Clear)));
    }

    #[test]
    fn test_playback_continues_smoothly_when_discord_worker_absent() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        app.discord_worker = None; // Worker disconnected or disabled

        let track = Track::new("Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url("https://example.com/audio");

        // Discord disconnection does not interrupt playback operations
        assert!(play_track(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
            track,
            PlaybackSource::SearchResult { index: 0 },
        ));
        assert!(app.is_playing());

        let mut playback = None;
        let current_gen = player.generation();
        assert!(handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation: current_gen,
                elapsed: 10.0,
                duration: Some(180.0),
            },
            &mut playback,
        ));

        assert!(!handle_playback_ended(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
        ));
        assert!(app.playback_state.is_stopped());
    }

    #[test]
    fn test_handle_prefetch_response_stores_slot() {
        let mut app = App::new();
        let player = AudioPlayer::new_mock();
        let track = Track::new("Queued Song", "Artist").with_provider("ytmusic");
        let entry_id = app.enqueue(track).unwrap();

        let resolved = Track::new("Queued Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url("https://example.com/stream");

        let response = crate::music::PrefetchResolveResponse {
            prefetch_generation: app.prefetch_generation,
            entry_id,
            result: Ok((resolved.clone(), Some("https://example.com/direct".into()))),
        };

        handle_prefetch_response(&mut app, &player, response);

        assert_eq!(
            app.prefetch_slot,
            Some(crate::app::state::PrefetchSlot {
                entry_id,
                track: resolved,
                direct_stream_url: Some("https://example.com/direct".into()),
            })
        );
    }

    #[test]
    fn test_handle_prefetch_response_discards_stale_generation() {
        let mut app = App::new();
        let player = AudioPlayer::new_mock();
        let track = Track::new("Queued Song", "Artist").with_provider("ytmusic");
        let entry_id = app.enqueue(track).unwrap();

        let resolved = Track::new("Queued Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url("https://example.com/stream");

        let stale_gen = app.prefetch_generation;
        app.invalidate_prefetch(); // bumps generation

        let response = crate::music::PrefetchResolveResponse {
            prefetch_generation: stale_gen,
            entry_id,
            result: Ok((resolved, None)),
        };

        handle_prefetch_response(&mut app, &player, response);
        assert!(app.prefetch_slot.is_none());
    }

    #[test]
    fn test_handle_prefetch_response_discards_if_queue_entry_mismatch() {
        let mut app = App::new();
        let player = AudioPlayer::new_mock();
        let track = Track::new("Queued Song", "Artist").with_provider("ytmusic");
        let entry_id = app.enqueue(track).unwrap();

        let resolved = Track::new("Queued Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url("https://example.com/stream");

        let response = crate::music::PrefetchResolveResponse {
            prefetch_generation: app.prefetch_generation,
            entry_id: entry_id + 999,
            result: Ok((resolved, None)),
        };

        handle_prefetch_response(&mut app, &player, response);
        assert!(app.prefetch_slot.is_none());
    }

    #[test]
    fn test_play_queue_item_consumes_prefetch_slot_starts_immediately() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        let track = Track::new("Queue 1", "Artist 1").with_provider("spotify");
        let entry_id = app.enqueue(track).unwrap();
        assert!(!app.queue[0].track.has_stream_url());

        let resolved = Track::new("Queue 1", "Artist 1")
            .with_provider("spotify")
            .with_stream_url("https://example.com/stream1");

        app.prefetch_slot = Some(crate::app::state::PrefetchSlot {
            entry_id,
            track: resolved.clone(),
            direct_stream_url: Some("https://example.com/direct1".into()),
        });

        // Playing queue item should consume prefetch slot, remove item, and start playing immediately
        let played = play_queue_item(&mut app, &mut player, player_tx, resolve_tx, 0);
        assert!(played);
        assert!(app.prefetch_slot.is_none());
        assert!(app.queue.is_empty());
        assert!(app.is_playing());
        assert!(!app.is_resolving());
        assert_eq!(
            app.current_track().and_then(|t| t.stream_url.as_deref()),
            Some("https://example.com/stream1")
        );
    }

    #[test]
    fn test_play_queue_item_ytmusic_consumes_prefetch_slot() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        let track = Track::new("YT Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url("https://youtube.com/watch?v=123");
        let entry_id = app.enqueue(track.clone()).unwrap();

        app.prefetch_slot = Some(crate::app::state::PrefetchSlot {
            entry_id,
            track: track.clone(),
            direct_stream_url: Some("https://rr1.googlevideo.com/videoplayback?expire=999".into()),
        });

        let played = play_queue_item(&mut app, &mut player, player_tx, resolve_tx, 0);
        assert!(played);
        assert!(app.prefetch_slot.is_none());
        assert!(app.queue.is_empty());
        assert!(app.is_playing());
        assert_eq!(
            app.current_track().and_then(|t| t.stream_url.as_deref()),
            Some("https://youtube.com/watch?v=123")
        );
    }

    #[test]
    fn test_expired_direct_url_evicts_cache_and_retries_once() {
        let _guard = crate::paths::ENV_LOCK.lock().unwrap();
        crate::ytdlp::clear_stream_cache();

        let watch = "https://www.youtube.com/watch?v=retry123";
        crate::ytdlp::cache_stream(
            watch,
            &crate::ytdlp::ResolvedStream {
                url: "https://rr1.googlevideo.com/expired".into(),
                headers: Vec::new(),
                expires_at: None,
                ext: Some("webm".into()),
                acodec: Some("opus".into()),
                abr: Some(128.0),
                duration_s: Some(200.0),
                video_id: Some("retry123".into()),
                title: Some("Retry Song".into()),
                ytdlp_version: "2026.11.23".into(),
                js_runtime: "system-node".into(),
            },
        );
        assert!(crate::ytdlp::get_cached_stream(watch).is_some());

        let mut app = App::new();
        let mut player = AudioPlayer::new();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        let track = Track::new("Retry Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url(watch);
        app.set_playing(track);

        let retrying = handle_playback_failed(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
            "loading failed",
        );
        assert!(retrying);
        assert!(app.active_direct_retried);
        assert!(app.is_resolving());
        assert!(crate::ytdlp::get_cached_stream(watch).is_none());

        app.cancel_pending_resolution();
        let track_after = Track::new("Retry Song", "Artist")
            .with_provider("ytmusic")
            .with_stream_url(watch);
        app.set_playing(track_after);

        // Second failure after single retry must stop and surface error instead of looping
        let retried_again = handle_playback_failed(
            &mut app,
            &mut player,
            player_tx,
            resolve_tx,
            "loading failed",
        );
        assert!(!retried_again);
        assert!(app.playback_state.is_stopped());
        assert!(app.status.contains("PLAYER ERROR"));
        assert!(!app.active_direct_retried);
    }

    #[test]
    fn test_repeated_or_outdated_resolve_error_shows_update_hint() {
        let mut h = TestHarness::new_with_active_and_resolving().0;
        let send_err = |h: &mut TestHarness, msg: &str| {
            h.app.resolve_generation += 1;
            let generation = h.app.resolve_generation;
            handle_resolve_response(
                &mut h.app,
                &mut h.player,
                &h.player_tx,
                &h.resolve_tx,
                ResolveResponse {
                    generation,
                    source: PlaybackSource::SearchResult { index: 1 },
                    spotify_id: None,
                    title: "Song B".into(),
                    artist: "Artist B".into(),
                    result: Err(msg.into()),
                    direct: None,
                },
            );
        };

        send_err(&mut h, "temporary failure 1");
        assert_eq!(h.app.consecutive_resolve_failures, 1);
        assert_eq!(h.app.status, "RESOLVE ERROR: temporary failure 1");

        send_err(&mut h, "temporary failure 2");
        assert_eq!(h.app.consecutive_resolve_failures, 2);

        send_err(&mut h, "temporary failure 3");
        assert_eq!(h.app.consecutive_resolve_failures, 3);
        assert_eq!(h.app.status, "YouTube changed, run :update-ytdlp");

        h.app.consecutive_resolve_failures = 0;
        send_err(&mut h, "YouTube changed, run :update-ytdlp");
        assert_eq!(h.app.status, "YouTube changed, run :update-ytdlp");

        send_err(&mut h, "No module named 'yt_dlp'");
        assert_eq!(h.app.consecutive_resolve_failures, 0);
        assert_eq!(h.app.status, "RESOLVE ERROR: No module named 'yt_dlp'");
    }

    #[test]
    fn test_queued_youtube_resolve_keeps_entry_until_resolved() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        let watch_url = "https://music.youtube.com/watch?v=queueTest123";
        let track = Track::new("Queued YT", "Artist")
            .with_provider("youtube")
            .with_stream_url(watch_url)
            .with_duration_ms(190_000);
        app.enqueue(track.clone());
        let entry_id = app.queue[0].id;

        // Simulate async resolution waiting on Queue item
        app.resolve_generation += 1;
        let generation = app.resolve_generation;
        app.set_resolving(track.clone(), PlaybackSource::Queue { entry_id });
        app.pending_queue_entry_id = Some(entry_id);

        assert_eq!(app.queue.len(), 1);
        let started = handle_resolve_response(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            ResolveResponse {
                generation,
                source: PlaybackSource::Queue { entry_id },
                spotify_id: None,
                title: track.title.clone(),
                artist: track.artist.clone(),
                result: Ok(track.clone()),
                direct: None,
            },
        );

        assert!(started);
        assert!(app.queue.is_empty());
        assert!(matches!(
            app.playback_state,
            crate::app::state::PlaybackState::Playing { .. }
        ));
        assert_eq!(
            app.current_track().map(|t| t.title.as_str()),
            Some("Queued YT")
        );
    }

    #[test]
    fn test_seek_playback_clamps_to_duration_and_drops_stale_pre_seek_position() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        let (worker, discord_rx) = crate::discord::DiscordWorker::spawn_test_recorder();
        app.discord_worker = Some(worker);

        let track = Track::new("Bounded", "Artist")
            .with_stream_url("https://stream.example.com/bounded")
            .with_duration_ms(100_000);
        player
            .play("https://stream.example.com/bounded", 70, player_tx.clone())
            .expect("mock play");
        let generation = player.generation();
        app.set_playing(track);
        app.playback_generation = generation;
        app.current_position = Some(Duration::from_secs(95));

        seek_playback(&mut app, &mut player, &player_tx, 10.0);

        assert_eq!(app.current_position, Some(Duration::from_secs(100)));
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(crate::discord::worker::DiscordCommand::Seeked { position, duration })
                if position == Duration::from_secs(100)
                    && duration == Some(Duration::from_secs(100))
        ));

        let emitted = player_rx.try_recv().expect("optimistic position event");
        assert!(matches!(
            emitted,
            PlayerEvent::Position { elapsed, .. } if (elapsed - 100.0).abs() < 0.01
        ));

        let active_seek_sync = app.seek_sync;
        seek_playback(&mut app, &mut player, &player_tx, 5.0);
        assert_eq!(app.seek_sync, active_seek_sync);
        assert!(matches!(
            discord_rx.try_recv(),
            Err(std::sync::mpsc::TryRecvError::Empty)
        ));
        assert!(matches!(
            player_rx.try_recv(),
            Err(std::sync::mpsc::TryRecvError::Empty)
        ));

        // Stale pre-seek tick from before seek landed must be ignored
        let mut playback = Some((95.0, Some(100.0)));
        let stale_handled = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation,
                elapsed: 95.2,
                duration: Some(100.0),
            },
            &mut playback,
        );
        assert!(!stale_handled);
        assert_eq!(app.current_position, Some(Duration::from_secs(100)));
        assert_eq!(playback, Some((95.0, Some(100.0))));

        // Post-seek event near target updates playback cleanly
        let fresh_handled = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            emitted,
            &mut playback,
        );
        assert!(fresh_handled);
        assert_eq!(playback, Some((100.0, Some(100.0))));

        // Reversing seek direction resets origin to current position and accepts return ticks
        seek_playback(&mut app, &mut player, &player_tx, -10.0);
        assert_eq!(app.current_position, Some(Duration::from_secs(90)));
        assert!(matches!(
            app.seek_sync,
            Some((_, prev, target)) if (prev - 100.0).abs() < 0.01 && (target - 90.0).abs() < 0.01
        ));
        let rev_stale = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation,
                elapsed: 99.8,
                duration: Some(100.0),
            },
            &mut playback,
        );
        assert!(!rev_stale);
        let rev_fresh = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation,
                elapsed: 90.2,
                duration: Some(100.0),
            },
            &mut playback,
        );
        assert!(rev_fresh);

        // Seeking backward at 0s must not engage seek_sync lockout or emit redundant Discord sync
        while discord_rx.try_recv().is_ok() {}
        app.current_position = Some(Duration::ZERO);
        app.seek_sync = None;
        seek_playback(&mut app, &mut player, &player_tx, -10.0);
        assert!(app.seek_sync.is_none());
        assert!(matches!(
            discord_rx.try_recv(),
            Err(std::sync::mpsc::TryRecvError::Empty)
        ));
        let tick_after_zero = handle_player_event(
            &mut app,
            &mut player,
            &player_tx,
            &resolve_tx,
            PlayerEvent::Position {
                generation,
                elapsed: 0.5,
                duration: Some(100.0),
            },
            &mut playback,
        );
        assert!(tick_after_zero);
        assert_eq!(playback, Some((0.5, Some(100.0))));
    }
}
