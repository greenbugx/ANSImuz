use std::sync::mpsc;

use ansimuz::app::{
    advance_playback, handle_resolve_response, handle_search_result, play_next, play_queue_item,
    play_search_result, play_track, state::App,
};
use ansimuz::music::{PlaybackSource, ResolveResponse, SearchResponse, Track};
use ansimuz::playback::{AudioPlayer, PlayerEvent, Repeat};

fn make_test_track(title: &str, artist: &str, stream: &str) -> Track {
    let mut track = Track::new(title, artist)
        .with_album("Album")
        .with_duration_ms(180_000);
    if stream.is_empty() {
        track = track.with_spotify_id(format!("sp_{title}"));
    } else {
        track = track.with_stream_url(stream);
    }
    track
}

#[test]
fn test_manual_next_plays_queue_item_before_search_results() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Search results: [S0, S1]
    app.tracks = vec![
        make_test_track("S0", "Artist", "http://stream/s0"),
        make_test_track("S1", "Artist", "http://stream/s1"),
    ];

    // Start playing S0
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("S0"));
    assert_eq!(app.playing, Some(0));

    // Enqueue Q0
    let q0 = make_test_track("Q0", "Artist", "http://stream/q0");
    app.enqueue(q0);
    assert_eq!(app.queue.len(), 1);

    // Press Next (manual next): must play Q0 first, NOT S1!
    let advanced = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(advanced);
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Q0"));
    assert_eq!(app.playing, None, "Queued track must have playing = None");
    assert_eq!(
        app.queue.len(),
        0,
        "Played queued track must be consumed from queue"
    );
}

#[test]
fn test_automatic_advance_queue_priority_and_exhaustion() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    app.tracks = vec![
        make_test_track("Search 0", "Artist", "http://stream/s0"),
        make_test_track("Search 1", "Artist", "http://stream/s1"),
    ];

    // Start playing Search 0
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );

    // Enqueue Q0 and Q1
    app.enqueue(make_test_track("Q0", "Artist", "http://stream/q0"));
    app.enqueue(make_test_track("Q1", "Artist", "http://stream/q1"));
    assert_eq!(app.queue.len(), 2);

    // Search 0 ends: queue priority plays Q0, Search 0 pushed to history
    let adv1 = advance_playback(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(adv1);
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Q0"));
    assert_eq!(app.queue.len(), 1);
    assert_eq!(app.history.len(), 1);
    assert_eq!(app.history[0].title, "Search 0");

    // Q0 ends: queue priority plays Q1, Q0 pushed to history
    let adv2 = advance_playback(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(adv2);
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Q1"));
    assert_eq!(app.queue.len(), 0);
    assert_eq!(app.history.len(), 2);
    assert_eq!(app.history[1].title, "Q0");

    // Q1 ends: queue is exhausted. MUST NOT play Search 1! Playback ends cleanly.
    let adv3 = advance_playback(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(
        !adv3,
        "Playback must end when queue exhausts without Repeat::All"
    );
    assert!(app.now_playing().is_none());
    assert_eq!(app.history.len(), 3);
    assert_eq!(app.history[2].title, "Q1");
}

#[test]
fn test_repeat_one_overrides_queue_advance() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    app.tracks = vec![make_test_track(
        "Looping Song",
        "Artist",
        "http://stream/loop",
    )];
    app.repeat = Repeat::One;

    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );

    // Enqueue an item
    app.enqueue(make_test_track(
        "Waiting Song",
        "Artist",
        "http://stream/wait",
    ));

    // Track ends: Repeat::One must repeat current song, leaving the queue intact
    let advanced = advance_playback(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(advanced);
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Looping Song")
    );
    assert_eq!(
        app.queue.len(),
        1,
        "Queue must not be consumed when Repeat::One is active"
    );
}

#[test]
fn test_repeat_one_does_not_repeat_on_playback_failure() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    app.tracks = vec![make_test_track(
        "Failing Song",
        "Artist",
        "http://stream/fail",
    )];
    app.repeat = Repeat::One;

    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );

    // Simulate playback error
    player.record_error("Media error: stream closed unexpectedly".to_string());

    // Advance playback: must NOT repeat on playback failure!
    let advanced = advance_playback(&mut app, &mut player, player_tx, resolve_tx);
    assert!(!advanced, "Repeat One must not restart failed playback");
    assert!(app.now_playing().is_none());
    assert_eq!(app.history.len(), 1);
    assert_eq!(app.history[0].title, "Failing Song");
}

#[test]
fn test_playback_error_advances_to_next_queued_track() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Currently playing Song A
    let song_a = make_test_track("Song A", "Artist", "http://stream/a");
    play_track(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        song_a,
        PlaybackSource::SearchResult { index: 0 },
    );
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song A"));
    assert!(player.is_playing());

    // Queue has Song B
    let song_b = make_test_track("Song B", "Artist", "http://stream/b");
    app.enqueue(song_b);
    assert_eq!(app.queue.len(), 1);

    // Simulate playback error on Song A
    player.record_error("MPV exited with error: Connection reset by peer".to_string());

    // Simulate the runner loop logic when playback fails while queued items remain:
    let error = player.error().map(|e| e.to_string());
    assert!(error.is_some());
    if let Some(current) = app.current_track().cloned() {
        app.push_history(current);
        app.set_stopped();
    }
    let advanced = advance_playback(&mut app, &mut player, player_tx, resolve_tx);

    // Must successfully advance to Song B!
    assert!(
        advanced,
        "Must advance to next queued track on playback error"
    );
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song B"));
    assert!(
        app.queue.is_empty(),
        "Queue must be consumed as Song B starts"
    );
    assert_eq!(app.history.len(), 1);
    assert_eq!(
        app.history[0].title, "Song A",
        "Failed track must be in history"
    );
}

#[test]
fn test_previous_track_rewinds_history_and_prepends_to_queue() {
    use ansimuz::app::play_previous;

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // History: [Song 1]. Currently playing: Song 2. Queue: [Song 3].
    app.push_history(make_test_track("Song 1", "Artist", "http://stream/1"));
    app.set_playing(make_test_track("Song 2", "Artist", "http://stream/2"));
    app.enqueue(make_test_track("Song 3", "Artist", "http://stream/3"));

    assert_eq!(app.history.len(), 1);
    assert_eq!(app.queue.len(), 1);

    // User presses Previous
    let prev_ok = play_previous(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(prev_ok);

    // Song 1 must be playing now!
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song 1"));
    assert_eq!(app.history.len(), 0);

    // Song 2 must be prepended to the front of the queue, in front of Song 3!
    assert_eq!(app.queue.len(), 2);
    assert_eq!(app.queue[0].track.title, "Song 2");
    assert_eq!(app.queue[1].track.title, "Song 3");

    // Now user presses Next: Song 1 goes to history, Song 2 is played!
    let next_ok = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(next_ok);
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song 2"));
    assert_eq!(app.history.len(), 1);
    assert_eq!(app.history[0].title, "Song 1");
    assert_eq!(app.queue.len(), 1);
    assert_eq!(app.queue[0].track.title, "Song 3");
}

#[test]
fn test_previous_track_preserves_selected_queue_entry_id() {
    use ansimuz::app::play_previous;

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // History: [Track Prev]
    // Currently playing: Track Current
    // Queue:
    //   0. Track A
    //   1. Track B  <-- selected
    app.push_history(make_test_track(
        "Track Prev",
        "Artist",
        "http://stream/prev",
    ));
    app.set_playing(make_test_track(
        "Track Current",
        "Artist",
        "http://stream/cur",
    ));
    app.enqueue(make_test_track("Track A", "Artist", "http://stream/a"));
    let track_b_id = app
        .enqueue(make_test_track("Track B", "Artist", "http://stream/b"))
        .unwrap();

    app.queue_selected = 1;
    assert_eq!(app.queue[app.queue_selected].id, track_b_id);
    assert_eq!(app.queue[app.queue_selected].track.title, "Track B");

    // User presses Previous
    let prev_ok = play_previous(&mut app, &mut player, player_tx, resolve_tx);
    assert!(prev_ok);

    // Track Current is prepended to queue:
    // Queue:
    //   0. Track Current
    //   1. Track A
    //   2. Track B
    // queue_selected must have shifted to index 2 so Track B remains selected!
    assert_eq!(app.queue.len(), 3);
    assert_eq!(app.queue_selected, 2);
    assert_eq!(
        app.queue[app.queue_selected].id, track_b_id,
        "Selected queue entry ID must be preserved after Previous"
    );
    assert_eq!(
        app.queue[app.queue_selected].track.title, "Track B",
        "Track B must still be the selected entry after Previous"
    );
}

#[test]
fn test_next_and_previous_do_not_operate_on_search_results() {
    use ansimuz::app::play_previous;

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Search results: [S0, S1, S2]
    app.tracks = vec![
        make_test_track("S0", "Artist", "http://stream/s0"),
        make_test_track("S1", "Artist", "http://stream/s1"),
        make_test_track("S2", "Artist", "http://stream/s2"),
    ];

    // Play S1 directly from search
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        1,
    );
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("S1"));
    assert!(app.queue.is_empty());
    assert!(app.history.is_empty());

    // Pressing Next with empty queue MUST NOT play S2 from search results!
    let next_result = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(!next_result);
    assert!(app.status.contains("QUEUE IS EMPTY"));
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("S1"));

    // Pressing Previouswith empty history MUST NOT play S0 from search results!
    let prev_result = play_previous(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(prev_result);
    assert!(app.status.contains("REPLAYING TRACK"));
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("S1"));
}

#[test]
fn test_removed_resolving_queue_entry_does_not_start_playback() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Unresolved queue track
    let track = make_test_track("Unresolved Queue Track", "Artist", "");
    let entry_id = app.enqueue(track).unwrap();

    // Trigger playback of the queue item
    play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    assert!(app.is_resolving());
    let generation = app.resolve_generation;
    assert_eq!(app.pending_queue_entry_id, Some(entry_id));

    // User cancels / removes pending resolution
    app.cancel_pending_resolution();
    assert!(!app.is_resolving());
    assert_eq!(app.pending_queue_entry_id, None);

    // Resolution response arrives
    let mut resolved_track =
        make_test_track("Unresolved Queue Track", "Artist", "http://stream/resolved");
    resolved_track.spotify_id = Some("sp_Unresolved Queue Track".to_string());
    let response = ResolveResponse {
        generation,
        source: PlaybackSource::Queue { entry_id },
        spotify_id: Some("sp_Unresolved Queue Track".to_string()),
        title: "Unresolved Queue Track".to_string(),
        artist: "Artist".to_string(),
        result: Ok(resolved_track),
        direct: None,
    };

    let handled = handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, response);
    assert!(
        !handled,
        "Stale resolution for removed/cancelled queue item must be rejected"
    );
    assert!(
        app.now_playing().is_none(),
        "Removed track must NOT start playing"
    );
}

#[test]
fn test_failed_queue_resolution_skips_to_next_queued_item() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Queue: [Failing Track (unresolved), Working Track (resolved)]
    let failing_track = make_test_track("Failing Track", "Artist", "");
    let entry_id = app.enqueue(failing_track.clone()).unwrap();

    let working_track = make_test_track("Working Track", "Artist", "http://stream/working");
    app.enqueue(working_track);

    // Play failing track from queue
    // Play failing track from queue using play_queue_item (which consumes it from queue)
    play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    let generation = app.resolve_generation;
    let fail_response = ResolveResponse {
        generation,
        source: PlaybackSource::Queue { entry_id },
        spotify_id: Some("sp_Failing Track".to_string()),
        title: "Failing Track".to_string(),
        artist: "Artist".to_string(),
        result: Err("404 Not Found".to_string()),
        direct: None,
    };

    let handled = handle_resolve_response(
        &mut app,
        &mut player,
        &player_tx,
        &resolve_tx,
        fail_response,
    );
    assert!(!handled, "Failed resolution returns false");
    assert!(app.status.contains("PLAYING: Working Track"));
    // Player automatically skips and starts the working track!
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Working Track")
    );
    assert_eq!(app.queue.len(), 0);
}

#[test]
fn test_repeat_one_does_not_interfere_with_failed_queue_resolution() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Song A is playing with Repeat::One enabled and played_once = true
    app.tracks = vec![make_test_track("Song A", "Artist", "http://stream/a")];
    app.repeat = Repeat::One;
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );

    // Queue: [Q_fail (unresolved), Q_good (resolved)]
    let fail_track = make_test_track("Q Fail", "Artist", "");
    let fail_id = app.enqueue(fail_track.clone()).unwrap();
    let good_track = make_test_track("Q Good", "Artist", "http://stream/good");
    app.enqueue(good_track);

    // Manual Next: plays Q_fail
    play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(app.is_resolving());
    let generation = app.resolve_generation;

    // Resolution fails for Q_fail
    let fail_resp = ResolveResponse {
        generation,
        source: PlaybackSource::Queue { entry_id: fail_id },
        spotify_id: Some("sp_Q Fail".to_string()),
        title: "Q Fail".to_string(),
        artist: "Artist".to_string(),
        result: Err("Audio stream unavailable".to_string()),
        direct: None,
    };

    handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, fail_resp);

    // Must NOT restart Song A! Must advance to Q_good!
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Q Good"),
        "Repeat::One on previous song must not restart previous song when a queued track fails"
    );
}

#[test]
fn test_repeat_all_loops_session_history_when_queue_exhausted() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    app.repeat = Repeat::All;
    app.enqueue(make_test_track("Track 1", "Artist", "http://stream/1"));
    app.enqueue(make_test_track("Track 2", "Artist", "http://stream/2"));

    // Play Track 1
    play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Track 1"));

    // Play Track 2 (Track 1 pushed to history)
    play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Track 2"));
    assert_eq!(app.queue.len(), 0);
    assert_eq!(app.history.len(), 1);
    assert_eq!(app.history[0].title, "Track 1");

    // Track 2 ends: Repeat::All re-enqueues History and loops!
    let advanced = advance_playback(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(advanced);
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Track 1"));
}

#[test]
fn test_repeat_all_single_track_manual_next() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Single song played directly from search:
    // Now playing: Song A
    // History: []
    // Queue: []
    // Repeat: All
    app.repeat = Repeat::All;
    let song_a = make_test_track("Song A", "Artist", "http://stream/a");
    app.tracks = vec![song_a.clone()];
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );

    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song A"));
    assert!(app.queue.is_empty());
    assert!(app.history.is_empty());

    // Press Next: must replay Song A and NOT report QUEUE IS EMPTY!
    let next_ok = play_next(&mut app, &mut player, player_tx, resolve_tx);
    assert!(
        next_ok,
        "play_next on Repeat::All with single track must succeed"
    );
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Song A"),
        "Song A must replay under Repeat::All"
    );
    assert!(!app.status.contains("QUEUE IS EMPTY"));
}

#[test]
fn test_new_search_does_not_affect_active_queue_playback() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Playing Q0 with Q1 queued
    app.enqueue(make_test_track("Q0", "Artist", "http://stream/q0"));
    app.enqueue(make_test_track("Q1", "Artist", "http://stream/q1"));
    play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Q0"));

    // User searches for something else
    let new_tracks = vec![
        make_test_track("New Search 0", "Artist", "http://stream/new0"),
        make_test_track("New Search 1", "Artist", "http://stream/new1"),
    ];
    let search_gen = app.search_generation;
    handle_search_result(
        &mut app,
        SearchResponse {
            generation: search_gen,
            query: "new query".to_string(),
            result: Ok(new_tracks),
        },
    );

    // Q0 continues playing unaffected
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Q0"));

    // Next plays Q1 from queue, NOT any of the new search results!
    let next_ok = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(next_ok);
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Q1"));

    // When Q1 ends, playback stops; does NOT play New Search 0!
    let advance_result =
        advance_playback(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(!advance_result);
    assert!(app.now_playing().is_none());
}

#[test]
fn test_failed_queue_resolution_preserves_currently_playing_track_when_player_active() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Song A is currently playing
    let song_a = make_test_track("Song A", "Artist", "http://stream/a");
    play_track(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        song_a,
        PlaybackSource::SearchResult { index: 0 },
    );
    assert!(player.is_playing(), "Player must be active playing Song A");
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song A"));

    // You press Next, selecting an unresolved queued song (Song B)
    let song_b = make_test_track("Song B", "Artist", "");
    let entry_id = app.enqueue(song_b).unwrap();

    let next_ok = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(next_ok);
    assert!(app.is_resolving());
    let generation = app.resolve_generation;

    // Song A continues playing while the new song resolves
    assert!(player.is_playing());
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song A"));
    assert_eq!(app.queue.len(), 1, "Song B stays in queue while resolving");

    // The queued song fails to resolve
    // There are no more queued songs, and Repeat All is disabled
    let fail_resp = ResolveResponse {
        generation,
        source: PlaybackSource::Queue { entry_id },
        spotify_id: Some("sp_Song B".to_string()),
        title: "Song B".to_string(),
        artist: "Artist".to_string(),
        result: Err("YouTube extraction failed".to_string()),
        direct: None,
    };

    let handled =
        handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, fail_resp);
    assert!(!handled);
    assert!(!app.is_resolving());
    assert_eq!(
        app.queue.len(),
        0,
        "Failed Song B is removed on resolve failure"
    );

    // Critical assertions:
    // Audio/app state: Song A must remain now_playing and must NOT be cleared!
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Song A"),
        "Song A must remain now_playing while MPV is still playing it"
    );
    // Song A must not be pushed into history prematurely!
    assert!(
        app.history.is_empty(),
        "Song A must not be pushed to history while still playing"
    );
    // Player is still playing Song A
    assert!(player.is_playing());
    // Status reflects the resolve error
    assert!(app.status.contains("RESOLVE ERROR"));
}

#[test]
fn test_shuffle_once_strategy_predictably_plays_head_of_queue() {
    use ansimuz::app::commands::{Action, dispatch_action};

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (search_tx, _search_rx) = mpsc::channel::<SearchResponse>();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    for i in 0..10 {
        app.enqueue(make_test_track(
            &format!("Track {i}"),
            "Artist",
            &format!("http://stream/{i}"),
        ));
    }
    assert_eq!(app.queue.len(), 10);
    assert_eq!(app.queue[0].track.title, "Track 0");

    // Toggle shuffle ON: shuffles queue once
    dispatch_action(
        Action::ToggleShuffle,
        &mut app,
        &mut player,
        &player_tx,
        &search_tx,
        &resolve_tx,
    );
    assert!(app.shuffle);
    assert!(app.status.contains("SHUFFLE ON"));

    // The top of the queue is visible to the user as index 0
    let expected_first = app.queue[0].track.title.clone();
    let expected_second = app.queue[1].track.title.clone();

    // play_next() must deterministically play index 0 (what user sees at top of queue)
    let next_ok = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(next_ok);
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some(expected_first.as_str()),
        "Shuffle-once must play visible top item (index 0) of queue"
    );
    assert_eq!(app.queue[0].track.title, expected_second);

    // Next track plays the new index 0
    let next_ok_2 = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(next_ok_2);
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some(expected_second.as_str()),
        "Subsequent play must continue consuming index 0"
    );

    // Toggle shuffle OFF: remaining queue order is preserved intact
    let remaining_before: Vec<String> = app.queue.iter().map(|e| e.track.title.clone()).collect();
    dispatch_action(
        Action::ToggleShuffle,
        &mut app,
        &mut player,
        &player_tx,
        &search_tx,
        &resolve_tx,
    );
    assert!(!app.shuffle);
    assert!(app.status.contains("SHUFFLE OFF"));
    let remaining_after: Vec<String> = app.queue.iter().map(|e| e.track.title.clone()).collect();
    assert_eq!(
        remaining_before, remaining_after,
        "Disabling shuffle must leave queue intact"
    );
}

#[test]
fn test_history_capped_at_maximum_size() {
    let mut app = App::new();
    for i in 0..110 {
        app.push_history(make_test_track(
            &format!("Song {i}"),
            "Artist",
            "http://stream",
        ));
    }
    assert_eq!(app.history.len(), ansimuz::app::MAX_HISTORY_SIZE);
    assert_eq!(app.history[0].title, "Song 10");
    assert_eq!(app.history.back().unwrap().title, "Song 109");
}

#[test]
fn test_mpv_startup_failure_preserves_previous_track_in_history() {
    use ansimuz::app::play_previous;

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Song A is currently playing
    let song_a = make_test_track("Song A", "Artist", "http://stream/a");
    play_track(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        song_a,
        PlaybackSource::SearchResult { index: 0 },
    );
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song A"));
    assert!(player.is_playing());
    assert!(app.history.is_empty());

    // Queue has Song B
    let song_b = make_test_track("Song B", "Artist", "http://stream/b");
    app.enqueue(song_b);

    // Configure mock player to fail on next launch (simulate MPV spawn failure)
    player.set_mock_fail(true);

    // Press Next to play queued Song B
    let next_ok = play_next(&mut app, &mut player, player_tx.clone(), resolve_tx.clone());
    assert!(!next_ok, "play_next must fail when MPV startup fails");

    // Song A must have been preserved into history when MPV stopped it during failed launch!
    assert_eq!(
        app.history.len(),
        1,
        "Song A must be preserved in history on MPV startup failure"
    );
    assert_eq!(app.history[0].title, "Song A");
    assert!(app.now_playing().is_none());
    assert!(!player.is_playing());
    assert!(app.status.contains("PLAYER ERROR"));

    // User presses Previous Track: Song A can be recovered from history!
    player.set_mock_fail(false); // Restore normal MPV startup
    let prev_ok = play_previous(&mut app, &mut player, player_tx, resolve_tx);
    assert!(
        prev_ok,
        "Previous Track must be able to restore Song A from history"
    );
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song A"));
}

#[test]
fn test_cancellation_during_resolution_preserves_queue_entry() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Enqueue unresolved song
    let unresolved = make_test_track("Queued Song", "Artist", "");
    let entry_id = app.enqueue(unresolved).unwrap();
    assert_eq!(app.queue.len(), 1);

    // Play queue item -> begins async resolution
    let ok = play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    assert!(ok);
    assert!(app.is_resolving());
    let generation = app.resolve_generation;

    // Track must remain in app.queue while resolution is pending!
    assert_eq!(
        app.queue.len(),
        1,
        "Queued track must remain in queue while resolving"
    );
    assert_eq!(app.queue[0].id, entry_id);
    assert_eq!(app.queue[0].track.title, "Queued Song");

    // User submits a search or changes provider, cancelling the pending resolution
    let new_search_results = vec![make_test_track("Search Song", "Artist", "http://stream/s")];
    let search_gen = app.search_generation;
    handle_search_result(
        &mut app,
        SearchResponse {
            generation: search_gen,
            query: "query".into(),
            result: Ok(new_search_results),
        },
    );
    assert!(!app.is_resolving());
    assert_eq!(app.resolve_generation, generation + 1);

    // Queued track must NOT have been silently dropped!
    assert_eq!(
        app.queue.len(),
        1,
        "Queued track must be preserved on resolution cancellation"
    );
    assert_eq!(app.queue[0].id, entry_id);
    assert_eq!(app.queue[0].track.title, "Queued Song");

    // Stale resolution response arrives from the background thread
    let mut resolved = make_test_track("Queued Song", "Artist", "http://stream/q_resolved");
    resolved.spotify_id = Some("sp_Queued Song".to_string());
    let stale_resp = ResolveResponse {
        generation,
        source: PlaybackSource::Queue { entry_id },
        spotify_id: Some("sp_Queued Song".to_string()),
        title: "Queued Song".to_string(),
        artist: "Artist".to_string(),
        result: Ok(resolved),
        direct: None,
    };

    let handled =
        handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, stale_resp);
    assert!(!handled, "Stale resolution must be rejected");
    assert_eq!(app.queue.len(), 1, "Track must remain safely in queue");
    assert_eq!(app.queue[0].id, entry_id);
}

#[test]
fn test_stale_search_response_rejected_and_search_failure_preserves_results() {
    let mut app = App::new();

    // Initial search: generation 1
    app.search_generation = 1;
    let initial_tracks = vec![make_test_track("Initial Song", "Artist", "http://stream/1")];
    let res1 = handle_search_result(
        &mut app,
        SearchResponse {
            generation: 1,
            query: "query1".into(),
            result: Ok(initial_tracks),
        },
    );
    assert!(res1);
    assert_eq!(app.tracks.len(), 1);
    assert_eq!(app.tracks[0].title, "Initial Song");
    assert_eq!(app.last_query, "query1");

    // Search generation advanced to 2
    app.search_generation = 2;

    // Stale generation 1 response arrives -> rejected!
    let stale_tracks = vec![make_test_track(
        "Stale Song",
        "Artist",
        "http://stream/stale",
    )];
    let res_stale = handle_search_result(
        &mut app,
        SearchResponse {
            generation: 1,
            query: "query_stale".into(),
            result: Ok(stale_tracks),
        },
    );
    assert!(!res_stale, "Stale search response must be rejected");
    assert_eq!(app.tracks[0].title, "Initial Song");
    assert_eq!(app.last_query, "query1");

    // Search generation 2 succeeds -> accepted!
    let fresh_tracks = vec![make_test_track("Fresh Song", "Artist", "http://stream/2")];
    let res2 = handle_search_result(
        &mut app,
        SearchResponse {
            generation: 2,
            query: "query2".into(),
            result: Ok(fresh_tracks),
        },
    );
    assert!(res2);
    assert_eq!(app.tracks[0].title, "Fresh Song");
    assert_eq!(app.last_query, "query2");

    // Search generation 3 fails -> failure must preserve latest valid results!
    app.search_generation = 3;
    let res3 = handle_search_result(
        &mut app,
        SearchResponse {
            generation: 3,
            query: "query3".into(),
            result: Err("Connection refused".into()),
        },
    );
    assert!(!res3);
    assert_eq!(
        app.tracks[0].title, "Fresh Song",
        "Failed search must preserve previous valid tracks"
    );
    assert_eq!(
        app.last_query, "query2",
        "Failed search must preserve previous valid query"
    );
    assert!(app.status.contains("SEARCH ERROR"));
}

#[test]
fn test_queue_failure_does_not_cause_endless_repeat_all_retries() {
    use ansimuz::app::recover_queue_failure;

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    app.repeat = Repeat::All;
    let song = make_test_track("Queue Fail", "Artist", "http://stream/fail");
    app.enqueue(song);

    // Previously played song in history
    app.push_history(make_test_track(
        "History Song",
        "Artist",
        "http://stream/hist",
    ));

    // Attempting to play the queued song fails (simulate startup failure)
    player.set_mock_fail(true);
    let id = app.queue[0].id;
    app.pending_queue_entry_id = Some(id);

    // Call recover_queue_failure when the only queued song fails
    app.remove_queue_item(0);
    let recovered = recover_queue_failure(&mut app, &mut player, player_tx, resolve_tx);

    // Must NOT loop endlessly by refilling history!
    assert!(
        !recovered,
        "Queue failure recovery must not endlessly retry via Repeat::All"
    );
    assert!(
        app.queue.is_empty(),
        "Queue must not be refilled on failure"
    );
    assert!(app.now_playing().is_none());
}

#[test]
fn test_repeat_all_history_to_queue_refill_and_duplicate_handling() {
    use ansimuz::app::refill_queue_from_repeat_all;

    let mut app = App::new();
    app.repeat = Repeat::All;

    let track_a = make_test_track("Track A", "Artist", "http://stream/a");
    let track_b = make_test_track("Track B", "Artist", "http://stream/b");
    let track_c = make_test_track("Track C", "Artist", "http://stream/c");

    // History has duplicates of Track A and Track B
    app.push_history(track_a.clone());
    app.push_history(track_b.clone());
    app.push_history(track_a.clone()); // duplicate
    app.push_history(track_c.clone());
    app.push_history(track_b.clone()); // duplicate

    let current = make_test_track("Current Track", "Artist", "http://stream/cur");
    app.set_playing(current.clone());

    let refilled = refill_queue_from_repeat_all(&mut app);
    assert!(refilled);

    // Queue must contain all distinct tracks without duplicates
    assert_eq!(app.queue.len(), 4);
    let titles: Vec<&str> = app.queue.iter().map(|e| e.track.title.as_str()).collect();
    assert!(titles.contains(&"Track A"));
    assert!(titles.contains(&"Track B"));
    assert!(titles.contains(&"Track C"));
    assert!(titles.contains(&"Current Track"));

    // Now playing should have been cleared
    assert!(app.now_playing().is_none());
    // History should have been consumed
    assert!(app.history.is_empty());
}

#[test]
fn test_resolution_cancellation_switching_removing_and_cancelling() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Switching tracks while resolving
    let track0 = make_test_track("Track 0", "Artist", "");
    let track1 = make_test_track("Track 1", "Artist", "http://stream/1");
    app.tracks = vec![track0.clone(), track1.clone()];

    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    assert!(app.is_resolving());
    let gen_first = app.resolve_generation;

    // Switch to track 1
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        1,
    );
    assert!(!app.is_resolving());
    assert_eq!(app.resolve_generation, gen_first + 1);

    // Late response for track 0 arrives
    let late_resp = ResolveResponse {
        generation: gen_first,
        source: PlaybackSource::SearchResult { index: 0 },
        spotify_id: None,
        title: "Track 0".into(),
        artist: "Artist".into(),
        result: Ok(make_test_track(
            "Track 0",
            "Artist",
            "http://stream/resolved0",
        )),
        direct: None,
    };
    let handled =
        handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, late_resp);
    assert!(!handled, "Late resolution must be rejected on track switch");
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Track 1"));

    // Removing queue entry while resolving
    let unresolved_q = make_test_track("Queued Unresolved", "Artist", "");
    let q_id = app.enqueue(unresolved_q).unwrap();
    play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    assert!(app.is_resolving());
    assert_eq!(app.pending_queue_entry_id, Some(q_id));

    // Remove the queue item being resolved
    let removed = app.remove_queue_item(0);
    assert!(removed.is_some());
    assert!(
        !app.is_resolving(),
        "Resolution must be cancelled on removing queue item"
    );
    assert_eq!(app.status, "RESOLVE CANCELLED");

    // Cancelling resolution via cancel_pending_resolution
    let unresolved2 = make_test_track("Unresolved 2", "Artist", "");
    app.tracks = vec![unresolved2];
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );
    assert!(app.is_resolving());
    let gen_cancel = app.resolve_generation;

    app.cancel_pending_resolution();
    assert!(!app.is_resolving());
    assert_eq!(app.resolve_generation, gen_cancel + 1);
}

#[test]
fn test_non_head_queue_item_resolution_starts_playback() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    // Queue: [Track 0 (resolved), Track 1 (unresolved), Track 2 (resolved)]
    let t0 = make_test_track("Track 0", "Artist 0", "http://stream/0");
    let t1 = make_test_track("Track 1", "Artist 1", "");
    let t2 = make_test_track("Track 2", "Artist 2", "http://stream/2");

    app.enqueue(t0);
    let entry_id_1 = app.enqueue(t1).unwrap();
    app.enqueue(t2);
    assert_eq!(app.queue.len(), 3);

    // User selects and triggers playback of non-head item at index 1
    let started = play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        1,
    );
    assert!(started);
    assert!(app.is_resolving());
    assert_eq!(app.pending_queue_entry_id, Some(entry_id_1));
    let generation = app.resolve_generation;

    // Resolution arrives for Track 1
    let mut resolved_t1 = make_test_track("Track 1", "Artist 1", "http://stream/1_resolved");
    resolved_t1.spotify_id = Some("sp_track_1".to_string());
    let response = ResolveResponse {
        generation,
        source: PlaybackSource::Queue {
            entry_id: entry_id_1,
        },
        spotify_id: Some("sp_track_1".to_string()),
        title: "Track 1".to_string(),
        artist: "Artist 1".to_string(),
        result: Ok(resolved_t1),
        direct: None,
    };

    let handled = handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, response);
    assert!(handled, "Resolution response must be accepted");

    // Track 1 must start playing immediately and be removed from the queue
    assert!(!app.is_resolving());
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Track 1"),
        "Non-head resolved queue item must start playback"
    );
    assert_eq!(
        app.queue.len(),
        2,
        "Resolved item must be removed from queue"
    );
    assert_eq!(app.queue[0].track.title, "Track 0");
    assert_eq!(app.queue[1].track.title, "Track 2");
}

#[test]
fn test_middle_playlist_queue_failure_advances_forward_instead_of_jumping_to_first() {
    use ansimuz::app::handle_playlist_result;
    use ansimuz::music::{PlaylistImport, PlaylistResponse};

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    app.playlist_generation = 1;
    let playlist = PlaylistResponse {
        generation: 1,
        url: "https://open.spotify.com/playlist/test".into(),
        result: Ok(PlaylistImport {
            title: "Mix".into(),
            tracks: vec![
                make_test_track("First Song", "Artist", "http://stream/first"),
                make_test_track("Second Song", "Artist", "http://stream/second"),
                make_test_track("Broken Middle", "Artist", ""),
                make_test_track("After Middle", "Artist", "http://stream/after"),
                make_test_track("Broken Last", "Artist", ""),
            ],
        }),
    };
    assert!(handle_playlist_result(&mut app, playlist));
    assert_eq!(app.queue.len(), 5);

    // User selects the middle track (index 2: "Broken Middle") and tries to play it
    let middle_id = app.queue[2].id;
    assert!(play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        2,
    ));

    let fail_middle = ResolveResponse {
        generation: app.resolve_generation,
        source: PlaybackSource::Queue {
            entry_id: middle_id,
        },
        spotify_id: Some("sp_Broken Middle".into()),
        title: "Broken Middle".into(),
        artist: "Artist".into(),
        result: Err("Unavailable track".into()),
        direct: None,
    };
    assert!(!handle_resolve_response(
        &mut app,
        &mut player,
        &player_tx,
        &resolve_tx,
        fail_middle,
    ));

    // Must advance forward to "After Middle", NEVER jump back to "First Song"!
    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("After Middle")
    );
    assert_eq!(app.queue[0].track.title, "First Song");
    assert_eq!(app.queue[1].track.title, "Second Song");
    assert_eq!(app.queue[2].track.title, "Broken Last");

    // If the last track in the queue fails resolution, stop cleanly without jumping to index 0
    let last_id = app.queue[2].id;
    assert!(play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        2,
    ));
    let fail_last = ResolveResponse {
        generation: app.resolve_generation,
        source: PlaybackSource::Queue { entry_id: last_id },
        spotify_id: Some("sp_Broken Last".into()),
        title: "Broken Last".into(),
        artist: "Artist".into(),
        result: Err("Unavailable last".into()),
        direct: None,
    };
    // Simulate previous song having finished while "Broken Last" was resolving
    app.finish_active_track_while_resolving();
    player = AudioPlayer::new_mock();
    assert!(!handle_resolve_response(
        &mut app,
        &mut player,
        &player_tx,
        &resolve_tx,
        fail_last,
    ));
    assert!(app.now_playing().is_none());
    assert_eq!(app.queue.len(), 2);
    assert_eq!(app.queue[0].track.title, "First Song");
}

#[test]
fn test_middle_queue_player_failure_advances_forward_instead_of_first() {
    use ansimuz::app::handle_playback_failed;

    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    for name in ["Song 0", "Song 1", "Song 2", "Song 3"] {
        app.enqueue(make_test_track(
            name,
            "Artist",
            &format!("http://stream/{name}"),
        ));
    }

    // Play Song 2 from the middle of the queue
    assert!(play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        2,
    ));
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song 2"));

    // Runtime playback fails on Song 2: must advance to Song 3, NOT Song 0!
    assert!(handle_playback_failed(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        "stream read error",
    ));
    assert_eq!(app.now_playing().map(|t| t.title.as_str()), Some("Song 3"));
    assert_eq!(app.queue.len(), 2);
    assert_eq!(app.queue[0].track.title, "Song 0");
    assert_eq!(app.queue[1].track.title, "Song 1");

    // Failing on Song 3 (which was at the end) stops cleanly instead of looping back to Song 0
    assert!(!handle_playback_failed(
        &mut app,
        &mut player,
        player_tx,
        resolve_tx,
        "stream read error 2",
    ));
    assert!(app.now_playing().is_none());
    assert_eq!(app.queue.len(), 2);
}

#[test]
fn test_failed_tail_resolve_preserves_active_playback_instead_of_jumping_to_first() {
    let mut app = App::new();
    let mut player = AudioPlayer::new_mock();
    let (player_tx, _player_rx) = mpsc::channel::<PlayerEvent>();
    let (resolve_tx, _resolve_rx) = mpsc::channel::<ResolveResponse>();

    let active = make_test_track("Active Track", "Artist", "http://stream/active");
    app.tracks = vec![active];
    play_search_result(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        0,
    );

    app.enqueue(make_test_track("Queue 0", "Artist", "http://stream/q0"));
    let bad_id = app
        .enqueue(make_test_track("Queue 1 Broken", "Artist", ""))
        .unwrap();

    assert!(play_queue_item(
        &mut app,
        &mut player,
        player_tx.clone(),
        resolve_tx.clone(),
        1,
    ));

    let resp = ResolveResponse {
        generation: app.resolve_generation,
        source: PlaybackSource::Queue { entry_id: bad_id },
        spotify_id: Some("sp_Queue 1 Broken".into()),
        title: "Queue 1 Broken".into(),
        artist: "Artist".into(),
        result: Err("resolve error".into()),
        direct: None,
    };
    assert!(!handle_resolve_response(
        &mut app,
        &mut player,
        &player_tx,
        &resolve_tx,
        resp,
    ));

    assert_eq!(
        app.now_playing().map(|t| t.title.as_str()),
        Some("Active Track")
    );
    assert!(player.is_playing());
    assert_eq!(app.queue.len(), 1);
    assert_eq!(app.queue[0].track.title, "Queue 0");
}
