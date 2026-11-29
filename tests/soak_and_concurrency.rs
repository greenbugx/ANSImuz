use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use std::thread;
use std::time::{Duration, Instant};

use ansimuz::app::{handle_resolve_response, handle_search_result, play_search_result, state::App};
use ansimuz::lyrics::{LyricLine, Lyrics, LyricsEvent, SyncType};
use ansimuz::music::{PlaybackSource, ResolveResponse, SearchResponse, Track, with_backend};
use ansimuz::playback::AudioPlayer;
use ansimuz::ytdlp::{
    MAX_STREAM_CACHE_ENTRIES, ResolvedStream, StreamResolver, clear_stream_cache, resolve_with,
    stream_cache_len,
};
use pyo3::types::PyAnyMethods;

static SOAK_TEST_LOCK: Mutex<()> = Mutex::new(());

struct SequentialMockResolver {
    calls: AtomicUsize,
}

impl StreamResolver for SequentialMockResolver {
    fn resolve(&self, watch_url: &str, _background: bool) -> Result<ResolvedStream, String> {
        let idx = self.calls.fetch_add(1, Ordering::SeqCst);
        Ok(ResolvedStream {
            url: format!("https://rr1.googlevideo.com/videoplayback?id={idx}&src={watch_url}"),
            headers: vec![("User-Agent".into(), "ANSImuz-Soak/1.0".into())],
            expires_at: None,
            ext: Some("webm".into()),
            acodec: Some("opus".into()),
            abr: Some(128.0),
            duration_s: Some(180.0),
            video_id: Some(format!("soak_vid_{idx:03}")),
            title: Some(format!("Soak Track {idx}")),
            ytdlp_version: "2026.11.23".into(),
            js_runtime: "bundled-quickjs".into(),
        })
    }
}

fn python_active_thread_count() -> Result<usize, String> {
    with_backend(|py, _bridge| {
        let threading = py.import("threading")?;
        threading.getattr("active_count")?.call0()?.extract()
    })
}

#[test]
fn test_soak_100_sequential_resolves_bounded_cache_and_threads() {
    let _guard = SOAK_TEST_LOCK.lock().unwrap();
    clear_stream_cache();

    let baseline_threads = python_active_thread_count().expect("query initial Python threads");
    let resolver = SequentialMockResolver {
        calls: AtomicUsize::new(0),
    };

    for i in 0..100 {
        let watch = format!("https://www.youtube.com/watch?v=soak{i:05}");
        let res = resolve_with(&resolver, &watch, false).expect("sequential resolve succeeds");
        assert!(res.url.contains("googlevideo.com"));
        if i % 25 == 0 {
            with_backend(|_py, bridge| {
                assert!(bridge.hasattr("ytdlp_status")?);
                Ok(())
            })
            .expect("bridge responsive during soak");
        }
    }

    assert_eq!(resolver.calls.load(Ordering::SeqCst), 100);
    assert_eq!(stream_cache_len(), 100);

    // Push past MAX_STREAM_CACHE_ENTRIES to verify cache eviction bounds memory growth
    for i in 100..250 {
        let watch = format!("https://www.youtube.com/watch?v=soak{i:05}");
        let _ = resolve_with(&resolver, &watch, true).expect("overflow soak resolve succeeds");
    }
    assert!(
        stream_cache_len() <= MAX_STREAM_CACHE_ENTRIES,
        "stream cache ({}) must stay bounded by {}",
        stream_cache_len(),
        MAX_STREAM_CACHE_ENTRIES
    );

    let after_threads = python_active_thread_count().expect("query final Python threads");
    assert!(
        after_threads <= baseline_threads + 2,
        "Python thread count leaked: before={baseline_threads}, after={after_threads}"
    );

    clear_stream_cache();
}

#[test]
fn test_concurrent_search_resolve_lyrics_keeps_ui_loop_responsive() {
    let _guard = SOAK_TEST_LOCK.lock().unwrap();
    clear_stream_cache();

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel();
    let (search_tx, search_rx) = mpsc::channel();
    let (resolve_tx, resolve_rx) = mpsc::channel();
    let (lyrics_tx, lyrics_rx) = mpsc::channel();

    let initial_track = Track::new("Active Song", "Artist")
        .with_provider("ytmusic")
        .with_track_id("active_1")
        .with_stream_url("https://music.youtube.com/watch?v=active_1")
        .with_duration_ms(180_000);
    app.tracks = vec![initial_track.clone()];
    app.search_generation = 1;
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    app.resolve_generation = 7;

    let resolver = Arc::new(SequentialMockResolver {
        calls: AtomicUsize::new(0),
    });

    let search_worker = thread::spawn({
        let tx = search_tx;
        move || {
            let _ = with_backend(|py, _bridge| {
                py.detach(|| thread::sleep(Duration::from_millis(25)));
                Ok(())
            });
            let tracks = vec![
                Track::new("Search Result", "Search Artist")
                    .with_provider("ytmusic")
                    .with_track_id("sr_1")
                    .with_stream_url("https://music.youtube.com/watch?v=sr_1"),
            ];
            let _ = tx.send(SearchResponse {
                generation: 1,
                query: "ambient".into(),
                result: Ok(tracks),
            });
        }
    });

    let resolve_worker = thread::spawn({
        let tx = resolve_tx.clone();
        let resolver = Arc::clone(&resolver);
        move || {
            let _ = with_backend(|py, _bridge| {
                py.detach(|| thread::sleep(Duration::from_millis(25)));
                Ok(())
            });
            let stream = resolve_with(
                resolver.as_ref(),
                "https://www.youtube.com/watch?v=conc1",
                false,
            )
            .expect("concurrent mock resolve");
            let resolved_track = Track::new("Resolved Song", "Artist")
                .with_provider("spotify")
                .with_spotify_id("sp_conc")
                .with_stream_url("https://www.youtube.com/watch?v=conc1");
            let _ = tx.send(ResolveResponse {
                generation: 7,
                source: PlaybackSource::Current,
                spotify_id: Some("sp_conc".into()),
                title: "Resolved Song".into(),
                artist: "Artist".into(),
                result: Ok(resolved_track),
                direct: Some(stream),
            });
        }
    });

    let lyrics_worker = thread::spawn({
        let tx = lyrics_tx;
        let track = initial_track.clone();
        move || {
            let _ = with_backend(|py, _bridge| {
                py.detach(|| thread::sleep(Duration::from_millis(25)));
                Ok(())
            });
            let lyrics = Box::new(Lyrics {
                source: Some("test".into()),
                sync_type: SyncType::Line,
                title: Some(track.title.clone()),
                artist: Some(track.artist.clone()),
                isrc: None,
                lines: vec![LyricLine::new("First line", Some(1000), Some(4000))],
                unavailable_reason: None,
            });
            let _ = tx.send(LyricsEvent::Success {
                generation: 0,
                track,
                lyrics,
            });
        }
    });

    let mut got_search = false;
    let mut got_resolve = false;
    let mut got_lyrics = false;
    let mut max_ui_tick = Duration::ZERO;
    let deadline = Instant::now() + Duration::from_secs(5);

    while !(got_search && got_resolve && got_lyrics) && Instant::now() < deadline {
        let tick_start = Instant::now();

        while let Ok(resp) = search_rx.try_recv() {
            handle_search_result(&mut app, resp);
            got_search = true;
        }
        while let Ok(resp) = resolve_rx.try_recv() {
            let _ = handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, resp);
            got_resolve = true;
        }
        while let Ok(ev) = lyrics_rx.try_recv() {
            app.handle_lyrics_event(ev);
            got_lyrics = true;
        }

        let _ = app.visible_status();
        let tick_elapsed = tick_start.elapsed();
        if tick_elapsed > max_ui_tick {
            max_ui_tick = tick_elapsed;
        }
        thread::yield_now();
    }

    search_worker.join().unwrap();
    resolve_worker.join().unwrap();
    lyrics_worker.join().unwrap();

    assert!(
        got_search && got_resolve && got_lyrics,
        "all concurrent workers must deliver results (search={got_search}, resolve={got_resolve}, lyrics={got_lyrics})"
    );
    assert!(
        max_ui_tick < Duration::from_millis(50),
        "UI event loop tick exceeded budget: {max_ui_tick:?}"
    );

    clear_stream_cache();
}

#[test]
#[ignore = "requires live YouTube network access"]
fn test_live_youtube_resolve_and_direct_stream() {
    let stream =
        ansimuz::ytdlp::resolve_stream("https://www.youtube.com/watch?v=Go2MaihKX9o", false)
            .expect("live YouTube resolve should succeed");
    assert!(stream.url.starts_with("https://"));
    assert!(stream.expires_at.is_some());
}
