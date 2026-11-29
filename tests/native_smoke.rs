#![cfg(feature = "native-mpv")]

use std::fs;
use std::path::Path;
use std::time::{Duration, Instant};

use ansimuz::playback::native_mpv::{NativeEndReason, NativeEventData, NativeEventType, NativeMpv};

fn silence_wav_bytes(secs: u32) -> Vec<u8> {
    let rate: u32 = 44_100;
    let data_len = rate * secs * 2;
    let mut b = Vec::with_capacity(44 + data_len as usize);
    b.extend_from_slice(b"RIFF");
    b.extend_from_slice(&(36 + data_len).to_le_bytes());
    b.extend_from_slice(b"WAVEfmt ");
    b.extend_from_slice(&16u32.to_le_bytes());
    b.extend_from_slice(&1u16.to_le_bytes());
    b.extend_from_slice(&1u16.to_le_bytes());
    b.extend_from_slice(&rate.to_le_bytes());
    b.extend_from_slice(&(rate * 2).to_le_bytes());
    b.extend_from_slice(&2u16.to_le_bytes());
    b.extend_from_slice(&16u16.to_le_bytes());
    b.extend_from_slice(b"data");
    b.extend_from_slice(&data_len.to_le_bytes());
    b.resize(44 + data_len as usize, 0);
    b
}

// Writes a valid mono 16-bit 44.1 kHz PCM WAV file of silence
fn write_silence_wav(path: &Path, secs: u32) {
    fs::write(path, silence_wav_bytes(secs)).expect("write silence wav");
}

fn new_player() -> Option<NativeMpv> {
    if std::env::var_os("ANSIMUZ_MPV_AO").is_none() {
        unsafe {
            std::env::set_var("ANSIMUZ_MPV_AO", "null");
        }
    }

    match NativeMpv::new() {
        Ok(m) => Some(m),
        Err(e) if std::env::var_os("ANSIMUZ_REQUIRE_MPV").is_none() => {
            eprintln!("skipping native mpv test: {e}");
            None
        }
        Err(e) => panic!("libmpv required but unavailable: {e}"),
    }
}

#[test]
fn plays_a_short_file_to_eof() {
    let dir = std::env::temp_dir().join("ansimuz-native-smoke");
    let _ = fs::create_dir_all(&dir);
    let wav = dir.join("silence_1s.wav");
    write_silence_wav(&wav, 1);

    let Some(mut mpv) = new_player() else { return };
    let id = mpv
        .loadfile(wav.to_str().expect("valid path"))
        .expect("loadfile");

    let deadline = Instant::now() + Duration::from_secs(10);
    let (mut loaded, mut ended, mut saw_pos) = (false, false, false);
    while Instant::now() < deadline && !ended {
        while let Ok(Some(ev)) = mpv.poll_event() {
            if ev.load_id != id {
                continue;
            }
            match ev.event_type {
                NativeEventType::FileLoaded => loaded = true,
                NativeEventType::PropertyChange
                    if ev.property == ansimuz::playback::native_mpv::NativeProperty::TimePos =>
                {
                    saw_pos = true;
                }
                NativeEventType::EndFile => {
                    assert_eq!(
                        ev.end_reason,
                        NativeEndReason::Eof,
                        "EndFile error code: {}",
                        ev.error_code
                    );
                    ended = true;
                }
                _ => {}
            }
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    assert!(loaded, "never saw FileLoaded");
    assert!(saw_pos, "never saw TimePos property change");
    assert!(ended, "never saw EndFile");
}

#[test]
fn rapid_replace_does_not_emit_eof_for_first_track() {
    let dir = std::env::temp_dir().join("ansimuz-native-smoke");
    let _ = fs::create_dir_all(&dir);
    let wav_a = dir.join("silence_5s.wav");
    let wav_b = dir.join("silence_1s_b.wav");
    write_silence_wav(&wav_a, 5);
    write_silence_wav(&wav_b, 1);

    let Some(mut mpv) = new_player() else { return };
    let first = mpv
        .loadfile(wav_a.to_str().expect("valid path"))
        .expect("loadfile a");
    let second = mpv
        .loadfile(wav_b.to_str().expect("valid path"))
        .expect("loadfile b");

    let mut events: Vec<NativeEventData> = Vec::new();
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut second_ended = false;

    while Instant::now() < deadline && !second_ended {
        while let Ok(Some(ev)) = mpv.poll_event() {
            if ev.load_id == second
                && ev.event_type == NativeEventType::EndFile
                && ev.end_reason == NativeEndReason::Eof
            {
                second_ended = true;
            }
            events.push(ev);
        }
        std::thread::sleep(Duration::from_millis(20));
    }

    assert!(
        second_ended,
        "second track never reached EOF (events: {:?})",
        events
            .iter()
            .filter(|e| e.load_id == second)
            .map(|e| (e.event_type, e.end_reason, e.error_code))
            .collect::<Vec<_>>()
    );
    assert!(
        !events.iter().any(|e| e.load_id == first
            && e.event_type == NativeEventType::EndFile
            && e.end_reason == NativeEndReason::Eof),
        "first track incorrectly reported EOF after being replaced"
    );
}

#[test]
fn native_dump_stream_dumps_file() {
    let dir = std::env::temp_dir().join("ansimuz-native-smoke-dump");
    let _ = fs::create_dir_all(&dir);
    let wav_src = dir.join("src_silence.wav");
    let wav_dst = dir.join("dst_silence.wav");
    write_silence_wav(&wav_src, 1);
    if wav_dst.exists() {
        let _ = fs::remove_file(&wav_dst);
    }

    if std::env::var_os("ANSIMUZ_MPV_AO").is_none() {
        unsafe {
            std::env::set_var("ANSIMUZ_MPV_AO", "null");
        }
    }

    let res = NativeMpv::dump_stream(wav_src.to_str().expect("valid src"), &wav_dst, None);
    assert!(res.is_ok(), "dump_stream failed: {res:?}");
    assert!(wav_dst.exists(), "dump destination file does not exist");
    let meta = fs::metadata(&wav_dst).expect("read metadata");
    assert!(meta.len() > 0, "dump destination file is empty");
    let _ = fs::remove_file(&wav_src);
    let _ = fs::remove_file(&wav_dst);
}

#[test]
fn native_dump_stream_cancelled() {
    let dir = std::env::temp_dir().join("ansimuz-native-smoke-cancel");
    let _ = fs::create_dir_all(&dir);
    let wav_src = dir.join("src_long.wav");
    let wav_dst = dir.join("dst_long.wav");
    write_silence_wav(&wav_src, 5);
    if wav_dst.exists() {
        let _ = fs::remove_file(&wav_dst);
    }

    let cancel = std::sync::atomic::AtomicBool::new(true);
    let res = NativeMpv::dump_stream(
        wav_src.to_str().expect("valid src"),
        &wav_dst,
        Some(&cancel),
    );
    assert!(res.is_err(), "expected cancelled error");
    let _ = fs::remove_file(&wav_src);
    let _ = fs::remove_file(&wav_dst);
}

#[test]
fn play_while_paused_unpauses_replacement_track() {
    use ansimuz::playback::{NativeBackend, PlayerEvent};
    use std::sync::mpsc;

    if std::env::var_os("ANSIMUZ_MPV_AO").is_none() {
        unsafe {
            std::env::set_var("ANSIMUZ_MPV_AO", "null");
        }
    }

    let mut backend = match NativeBackend::new() {
        Ok(b) => b,
        Err(e) if std::env::var_os("ANSIMUZ_REQUIRE_MPV").is_none() => {
            eprintln!("skipping native backend pause test: {e}");
            return;
        }
        Err(e) => panic!("libmpv required but unavailable: {e}"),
    };

    let dir = std::env::temp_dir().join("ansimuz-native-smoke-unpause");
    let _ = fs::create_dir_all(&dir);
    let wav_a = dir.join("paused_a.wav");
    let wav_b = dir.join("replaced_b.wav");
    write_silence_wav(&wav_a, 5);
    write_silence_wav(&wav_b, 1);

    let (tx, rx) = mpsc::channel();
    backend
        .play(wav_a.to_str().expect("valid path"), 80, tx.clone())
        .expect("play first track");

    // Wait briefly so track A is active, then pause playback
    let start_deadline = Instant::now() + Duration::from_secs(3);
    while Instant::now() < start_deadline {
        let _ = backend.poll_events();
        if let Ok(PlayerEvent::Position { .. }) = rx.try_recv() {
            break;
        }
        std::thread::sleep(Duration::from_millis(20));
    }

    backend.toggle_pause().expect("pause track A");
    assert!(!backend.is_playing(), "backend should be paused");

    // Replace with track B while paused
    backend
        .play(wav_b.to_str().expect("valid path"), 80, tx.clone())
        .expect("play replacement track");
    assert!(
        backend.is_playing(),
        "replacement track must start unpaused"
    );

    // Toggling pause on replacement track must pause it immediately, not keep it unpaused
    backend.toggle_pause().expect("pause track B");
    assert!(
        !backend.is_playing(),
        "first toggle_pause after replacement must pause"
    );
    backend.toggle_pause().expect("resume track B");
    assert!(backend.is_playing(), "second toggle_pause must resume");

    // Track B must advance to natural EOF without stalling in a paused engine state
    let gen_b = backend.generation();
    let eof_deadline = Instant::now() + Duration::from_secs(10);
    let mut reached_eof = false;
    while Instant::now() < eof_deadline && !reached_eof {
        for ev in backend.poll_events().expect("poll_events") {
            if let PlayerEvent::Ended { generation } = ev
                && generation == gen_b
            {
                reached_eof = true;
            }
        }
        std::thread::sleep(Duration::from_millis(20));
    }

    assert!(
        reached_eof,
        "replacement track started while paused never reached EOF"
    );

    let _ = fs::remove_file(&wav_a);
    let _ = fs::remove_file(&wav_b);
}

#[test]
fn native_dump_stream_enforces_size_limit() {
    let dir = std::env::temp_dir().join("ansimuz-native-smoke-size-limit");
    let _ = fs::create_dir_all(&dir);
    let wav_src = dir.join("src_large.wav");
    let wav_dst = dir.join("dst_limited.wav");
    write_silence_wav(&wav_src, 5);
    let _ = fs::remove_file(&wav_dst);

    let res = NativeMpv::dump_stream_with_limits(
        wav_src.to_str().expect("valid src"),
        &wav_dst,
        16 * 1024,
        30,
        None,
    );
    let err = res.expect_err("expected size limit error");
    assert!(
        err.contains("exceeded maximum size"),
        "unexpected error: {err}"
    );

    let _ = fs::remove_file(&wav_src);
    let _ = fs::remove_file(&wav_dst);
}

#[test]
fn native_dump_stream_enforces_timeout() {
    use std::io::Write;
    use std::net::TcpListener;
    use std::sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    };

    let listener = TcpListener::bind("127.0.0.1:0").expect("bind localhost");
    let port = listener.local_addr().expect("local addr").port();
    let stop_server = Arc::new(AtomicBool::new(false));
    let stop_clone = Arc::clone(&stop_server);

    let server = std::thread::spawn(move || {
        if let Ok((mut stream, _)) = listener.accept() {
            // Stream continuous PCM silence chunks to simulate a live non-terminating audio feed
            let mut body = Vec::with_capacity(44);
            let data_len: u32 = u32::MAX - 44;
            body.extend_from_slice(b"RIFF");
            body.extend_from_slice(&u32::MAX.to_le_bytes());
            body.extend_from_slice(b"WAVEfmt ");
            body.extend_from_slice(&16u32.to_le_bytes());
            body.extend_from_slice(&1u16.to_le_bytes());
            body.extend_from_slice(&1u16.to_le_bytes());
            body.extend_from_slice(&44_100u32.to_le_bytes());
            body.extend_from_slice(&(44_100u32 * 2).to_le_bytes());
            body.extend_from_slice(&2u16.to_le_bytes());
            body.extend_from_slice(&16u16.to_le_bytes());
            body.extend_from_slice(b"data");
            body.extend_from_slice(&data_len.to_le_bytes());

            let header = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n";
            let _ = stream.write_all(header.as_bytes());
            let _ = stream.write_all(&body);
            let chunk = [0u8; 2048];
            let deadline = Instant::now() + Duration::from_secs(10);
            while !stop_clone.load(Ordering::Relaxed) && Instant::now() < deadline {
                if stream.write_all(&chunk).is_err() {
                    break;
                }
                let _ = stream.flush();
                std::thread::sleep(Duration::from_millis(25));
            }
        }
    });

    let dir = std::env::temp_dir().join("ansimuz-native-smoke-timeout");
    let _ = fs::create_dir_all(&dir);
    let wav_dst = dir.join("dst_timeout.wav");
    let _ = fs::remove_file(&wav_dst);

    let url = format!("http://127.0.0.1:{port}/live.wav");
    let started = Instant::now();
    let res = NativeMpv::dump_stream_with_limits(&url, &wav_dst, 64 * 1024 * 1024, 1, None);
    let elapsed = started.elapsed();

    stop_server.store(true, Ordering::Relaxed);
    let _ = server.join();
    let _ = fs::remove_file(&wav_dst);

    let err = res.expect_err("expected timeout error");
    assert!(err.contains("timed out"), "unexpected error: {err}");
    assert!(
        elapsed < Duration::from_secs(4),
        "timeout took too long: {elapsed:?}"
    );
}

#[test]
fn native_loadfile_direct_plays_file_url_with_ytdl_no() {
    let Some(mut mpv) = new_player() else {
        return;
    };

    assert_eq!(mpv.ytdl_property().as_deref(), Ok("no"));

    let dir = std::env::temp_dir().join("ansimuz-native-smoke-direct");
    let _ = fs::create_dir_all(&dir);
    let wav = dir.join("direct.wav");
    write_silence_wav(&wav, 1);

    let url = format!("file:///{}", wav.to_string_lossy().replace('\\', "/"));
    let load_id = mpv
        .loadfile_direct(&url, &[("User-Agent".into(), "ANSImuz-Test/1.0".into())])
        .expect("loadfile_direct failed");
    assert!(load_id >= 1);
    assert_eq!(mpv.ytdl_property().as_deref(), Ok("no"));

    let deadline = Instant::now() + Duration::from_secs(3);
    let mut loaded = false;
    while Instant::now() < deadline {
        if let Ok(Some(ev)) = mpv.poll_event()
            && ev.load_id == load_id
            && matches!(
                ev.event_type,
                NativeEventType::FileLoaded | NativeEventType::PlaybackRestart
            )
        {
            loaded = true;
            break;
        }
        std::thread::sleep(Duration::from_millis(20));
    }

    let _ = fs::remove_file(&wav);
    let _ = fs::remove_dir(&dir);
    assert!(
        loaded,
        "expected FileLoaded/PlaybackRestart for file:// direct load"
    );
}

#[test]
fn native_dump_stream_with_headers_dumps_file() {
    if new_player().is_none() {
        return;
    }

    let dir = std::env::temp_dir().join("ansimuz-native-smoke-dump-headers");
    let _ = fs::create_dir_all(&dir);
    let wav_src = dir.join("src.wav");
    let wav_dst = dir.join("dst.audio");
    let _ = fs::remove_file(&wav_dst);
    write_silence_wav(&wav_src, 1);

    let url = format!("file:///{}", wav_src.to_string_lossy().replace('\\', "/"));
    let headers = vec![
        ("User-Agent".into(), "ANSImuz-DumpTest/1.0".into()),
        ("Origin".into(), "https://music.youtube.com".into()),
    ];
    let res = NativeMpv::dump_stream_with_headers(&url, &headers, &wav_dst, None);
    assert!(res.is_ok(), "dump_stream_with_headers failed: {res:?}");
    let dumped_len = fs::metadata(&wav_dst).map(|m| m.len()).unwrap_or(0);
    assert!(dumped_len > 0, "expected non-empty dumped audio file");

    let _ = fs::remove_file(&wav_src);
    let _ = fs::remove_file(&wav_dst);
    let _ = fs::remove_dir(&dir);
}

#[test]
fn native_loadfile_direct_clears_headers_between_tracks() {
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;
    use std::sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    };

    let Some(mut mpv) = new_player() else {
        return;
    };

    let listener = TcpListener::bind("127.0.0.1:0").expect("bind localhost");
    listener.set_nonblocking(true).expect("nonblocking");
    let port = listener.local_addr().expect("local addr").port();

    let recorded: Arc<Mutex<Vec<(String, String)>>> = Arc::new(Mutex::new(Vec::new()));
    let recorded_srv = Arc::clone(&recorded);
    let stop = Arc::new(AtomicBool::new(false));
    let stop_srv = Arc::clone(&stop);
    let wav = silence_wav_bytes(1);

    let server = std::thread::spawn(move || {
        while !stop_srv.load(Ordering::Relaxed) {
            match listener.accept() {
                Ok((mut stream, _)) => {
                    let _ = stream.set_nonblocking(false);
                    let mut reader = BufReader::new(stream.try_clone().expect("clone stream"));
                    let mut req_line = String::new();
                    if reader.read_line(&mut req_line).is_err() {
                        continue;
                    }
                    let path = req_line
                        .split_whitespace()
                        .nth(1)
                        .unwrap_or_default()
                        .to_string();
                    let mut raw_headers = String::new();
                    let mut line = String::new();
                    while reader.read_line(&mut line).is_ok() {
                        if line == "\r\n" || line == "\n" || line.is_empty() {
                            break;
                        }
                        raw_headers.push_str(&line);
                        line.clear();
                    }
                    recorded_srv
                        .lock()
                        .unwrap()
                        .push((path, raw_headers.to_ascii_lowercase()));

                    let resp = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        wav.len()
                    );
                    let _ = stream.write_all(resp.as_bytes());
                    if !req_line.starts_with("HEAD ") {
                        let _ = stream.write_all(&wav);
                    }
                    let _ = stream.flush();
                }
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(15));
                }
                Err(_) => break,
            }
        }
    });

    let wait_for_path =
        |mpv: &mut NativeMpv, target_path: &str, min_index: usize| -> Option<String> {
            let deadline = Instant::now() + Duration::from_secs(5);
            while Instant::now() < deadline {
                if let Ok(reqs) = recorded.lock()
                    && let Some((_, hdrs)) =
                        reqs.iter().skip(min_index).find(|(p, _)| p == target_path)
                {
                    return Some(hdrs.clone());
                }
                let _ = mpv.poll_event();
                std::thread::sleep(Duration::from_millis(20));
            }
            None
        };

    let url1 = format!("http://127.0.0.1:{port}/track1.wav");
    mpv.loadfile_direct(
        &url1,
        &[
            ("User-Agent".into(), "ANSImuz-LeakCheck/1.0".into()),
            ("Origin".into(), "https://music.youtube.com".into()),
            ("X-Track-Token".into(), "yt-only".into()),
        ],
    )
    .expect("load track 1");
    let hdrs1 = wait_for_path(&mut mpv, "/track1.wav", 0).expect("track 1 HTTP request");
    assert!(
        hdrs1.contains("user-agent: ansimuz-leakcheck/1.0"),
        "{hdrs1}"
    );
    assert!(
        hdrs1.contains("origin: https://music.youtube.com"),
        "{hdrs1}"
    );
    assert!(hdrs1.contains("x-track-token: yt-only"), "{hdrs1}");

    let idx_after_1 = recorded.lock().unwrap().len();
    let url2 = format!("http://127.0.0.1:{port}/track2.wav");
    mpv.loadfile_direct(&url2, &[]).expect("load track 2");
    let hdrs2 = wait_for_path(&mut mpv, "/track2.wav", idx_after_1).expect("track 2 HTTP request");
    assert!(!hdrs2.contains("ansimuz-leakcheck/1.0"), "{hdrs2}");
    assert!(!hdrs2.contains("origin:"), "{hdrs2}");
    assert!(!hdrs2.contains("x-track-token:"), "{hdrs2}");

    let idx_after_2 = recorded.lock().unwrap().len();
    let url3 = format!("http://127.0.0.1:{port}/track3.wav");
    mpv.loadfile_direct(
        &url3,
        &[
            ("User-Agent".into(), "ANSImuz-LeakCheck/2.0".into()),
            ("X-Track-Token".into(), "second".into()),
        ],
    )
    .expect("load track 3");
    let hdrs3 = wait_for_path(&mut mpv, "/track3.wav", idx_after_2).expect("track 3 HTTP request");
    assert!(
        hdrs3.contains("user-agent: ansimuz-leakcheck/2.0"),
        "{hdrs3}"
    );
    assert!(hdrs3.contains("x-track-token: second"), "{hdrs3}");

    let idx_after_3 = recorded.lock().unwrap().len();
    let url4 = format!("http://127.0.0.1:{port}/track4.wav");
    mpv.loadfile(&url4).expect("load track 4 via loadfile");
    let hdrs4 = wait_for_path(&mut mpv, "/track4.wav", idx_after_3).expect("track 4 HTTP request");
    assert!(!hdrs4.contains("ansimuz-leakcheck/2.0"), "{hdrs4}");
    assert!(!hdrs4.contains("x-track-token:"), "{hdrs4}");

    stop.store(true, Ordering::Relaxed);
    let _ = server.join();
}
