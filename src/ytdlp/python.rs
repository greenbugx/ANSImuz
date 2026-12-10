use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant, UNIX_EPOCH};

use pyo3::prelude::*;
use pyo3::types::PyDict;

use super::{
    cache::{cache_stream, get_cached_stream},
    types::{
        ResolveFailure, ResolvedStream, ResolverStatus, SelfTestReport, StreamResolver,
        UpdateCheckResult, UpdateEvent, UpdateInstallResult, is_resolver_or_service_error,
    },
};
use crate::music::search::{format_py_error, initialize_backend, with_backend};

const CIRCUIT_FAILURE_THRESHOLD: u32 = 3;
const CIRCUIT_FAILURE_WINDOW: Duration = Duration::from_secs(120);
const CIRCUIT_COOLDOWN: Duration = Duration::from_secs(60);

struct CircuitState {
    consecutive_failures: u32,
    last_failure_at: Option<Instant>,
    open_until: Option<Instant>,
}

pub struct ResolverCircuitBreaker {
    state: Mutex<CircuitState>,
    threshold: u32,
    window: Duration,
    cooldown: Duration,
}

impl ResolverCircuitBreaker {
    pub const fn new(threshold: u32, window: Duration, cooldown: Duration) -> Self {
        Self {
            state: Mutex::new(CircuitState {
                consecutive_failures: 0,
                last_failure_at: None,
                open_until: None,
            }),
            threshold,
            window,
            cooldown,
        }
    }

    pub fn check_allowed(&self, now: Instant) -> Result<(), String> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(until) = guard.open_until {
            if now < until {
                let remaining = until.saturating_duration_since(now).as_secs().max(1);
                return Err(format!(
                    "YouTube resolution paused for {remaining}s cooldown after repeated failures. Run :update-ytdlp if needed."
                ));
            }
            guard.open_until = None;
            guard.consecutive_failures = 0;
        }
        Ok(())
    }

    pub fn record_success(&self) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.consecutive_failures = 0;
        guard.last_failure_at = None;
        guard.open_until = None;
    }

    pub fn record_failure(&self, now: Instant) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let within_window = guard
            .last_failure_at
            .is_some_and(|prev| now.saturating_duration_since(prev) <= self.window);
        if within_window {
            guard.consecutive_failures = guard.consecutive_failures.saturating_add(1);
        } else {
            guard.consecutive_failures = 1;
        }
        guard.last_failure_at = Some(now);
        if guard.consecutive_failures >= self.threshold {
            guard.open_until = Some(now + self.cooldown);
        }
    }

    pub fn reset(&self) {
        self.record_success();
    }
}

static CIRCUIT_BREAKER: LazyLock<ResolverCircuitBreaker> = LazyLock::new(|| {
    ResolverCircuitBreaker::new(
        CIRCUIT_FAILURE_THRESHOLD,
        CIRCUIT_FAILURE_WINDOW,
        CIRCUIT_COOLDOWN,
    )
});

pub fn reset_circuit_breaker() {
    CIRCUIT_BREAKER.reset();
}

fn is_track_specific_py_error(py: Python<'_>, err: &PyErr) -> bool {
    let type_name = err
        .get_type(py)
        .name()
        .map(|n| n.to_string())
        .unwrap_or_default();
    matches!(
        type_name.as_str(),
        "TrackNotFoundError" | "GeoBlockedError" | "StreamUnavailableError" | "ValueError"
    )
}

fn classify_py_resolve_error(py: Python<'_>, err: PyErr) -> ResolveFailure {
    let track_specific = is_track_specific_py_error(py, &err);
    let message = format_py_error(py, err);
    let trips_breaker = !track_specific && is_resolver_or_service_error(&message);
    ResolveFailure {
        message,
        trips_breaker,
    }
}

pub struct PyResolver;

impl StreamResolver for PyResolver {
    fn resolve(&self, watch_url: &str, background: bool) -> Result<ResolvedStream, String> {
        self.resolve_classified(watch_url, background)
            .map_err(|failure| failure.message)
    }

    fn resolve_classified(
        &self,
        watch_url: &str,
        background: bool,
    ) -> Result<ResolvedStream, ResolveFailure> {
        Python::attach(|py| {
            let resolve_py = || -> PyResult<ResolvedStream> {
                let bridge = initialize_backend(py)?;
                let obj = bridge
                    .getattr("resolve_stream")?
                    .call1((watch_url, background))?;
                let dict = obj.cast_into::<PyDict>()?;

                let url: String = dict
                    .get_item("url")?
                    .ok_or_else(|| pyo3::exceptions::PyKeyError::new_err("missing url"))?
                    .extract()?;

                let headers = match dict.get_item("headers")? {
                    Some(h) if !h.is_none() => h
                        .cast_into::<PyDict>()?
                        .iter()
                        .filter_map(|(k, v)| Some((k.extract().ok()?, v.extract().ok()?)))
                        .collect(),
                    _ => Vec::new(),
                };

                let expires_at = dict
                    .get_item("expires_at")?
                    .and_then(|v| v.extract::<u64>().ok())
                    .map(|secs| UNIX_EPOCH + Duration::from_secs(secs));

                Ok(ResolvedStream {
                    url,
                    headers,
                    expires_at,
                    ext: dict.get_item("ext")?.and_then(|v| v.extract().ok()),
                    acodec: dict.get_item("acodec")?.and_then(|v| v.extract().ok()),
                    abr: dict.get_item("abr")?.and_then(|v| v.extract().ok()),
                    duration_s: dict.get_item("duration_s")?.and_then(|v| v.extract().ok()),
                    video_id: dict.get_item("video_id")?.and_then(|v| v.extract().ok()),
                    title: dict.get_item("title")?.and_then(|v| v.extract().ok()),
                    ytdlp_version: dict
                        .get_item("ytdlp_version")?
                        .and_then(|v| v.extract().ok())
                        .unwrap_or_default(),
                    js_runtime: dict
                        .get_item("js_runtime")?
                        .and_then(|v| v.extract().ok())
                        .unwrap_or_default(),
                })
            };

            resolve_py().map_err(|err| classify_py_resolve_error(py, err))
        })
    }
}

fn parse_status(dict: &Bound<'_, PyDict>) -> PyResult<ResolverStatus> {
    Ok(ResolverStatus {
        version: dict
            .get_item("version")?
            .and_then(|v| v.extract().ok())
            .unwrap_or_default(),
        bundle_age: dict.get_item("bundle_age")?.and_then(|v| v.extract().ok()),
        js_runtime: dict
            .get_item("js_runtime")?
            .and_then(|v| v.extract().ok())
            .unwrap_or_default(),
        js_runtime_path: dict
            .get_item("js_runtime_path")?
            .and_then(|v| v.extract().ok()),
    })
}

pub fn warmup() -> Result<ResolverStatus, String> {
    with_backend(|_py, bridge| {
        let obj = bridge.getattr("ytdlp_warmup")?.call0()?;
        let dict = obj.cast_into::<PyDict>()?;
        parse_status(&dict)
    })
}

pub fn spawn_warmup() -> std::sync::mpsc::Receiver<Result<ResolverStatus, String>> {
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let _ = tx.send(warmup());
    });
    rx
}

pub fn status() -> Result<ResolverStatus, String> {
    with_backend(|_py, bridge| {
        let obj = bridge.getattr("ytdlp_status")?.call0()?;
        let dict = obj.cast_into::<PyDict>()?;
        parse_status(&dict)
    })
}

pub fn run_self_test() -> Result<SelfTestReport, String> {
    with_backend(|_py, bridge| {
        let data_dir = crate::paths::data_dir();
        let obj = bridge
            .getattr("self_test")?
            .call1((data_dir.to_string_lossy().as_ref(),))?;
        let dict = obj.cast_into::<PyDict>()?;
        let extract_str = |key: &str| -> PyResult<String> {
            Ok(dict
                .get_item(key)?
                .and_then(|v| v.extract().ok())
                .unwrap_or_default())
        };
        Ok(SelfTestReport {
            ytdlp_version: extract_str("ytdlp_version")?,
            ejs_version: extract_str("ejs_version")?,
            js_runtime: extract_str("js_runtime")?,
            js_runtime_path: extract_str("js_runtime_path")?,
            solver_output: extract_str("solver_output")?,
            ytdlp_binary_needed: dict
                .get_item("ytdlp_binary_needed")?
                .and_then(|v| v.extract().ok())
                .unwrap_or(false),
        })
    })
}

pub fn check_for_update(force: bool) -> Result<UpdateCheckResult, String> {
    with_backend(|_py, bridge| {
        let overlay = crate::paths::overlay_base_dir();
        let obj = bridge
            .getattr("check_ytdlp_update")?
            .call1((overlay.to_string_lossy().as_ref(), force))?;
        let dict = obj.cast_into::<PyDict>()?;
        Ok(UpdateCheckResult {
            checked: dict
                .get_item("checked")?
                .and_then(|v| v.extract().ok())
                .unwrap_or(false),
            update_available: dict
                .get_item("update_available")?
                .and_then(|v| v.extract().ok())
                .unwrap_or(false),
            current_version: dict
                .get_item("current_version")?
                .and_then(|v| v.extract().ok())
                .unwrap_or_default(),
            latest_version: dict
                .get_item("latest_version")?
                .and_then(|v| v.extract().ok()),
        })
    })
}

pub fn install_update() -> Result<UpdateInstallResult, String> {
    with_backend(|_py, bridge| {
        let overlay = crate::paths::overlay_base_dir();
        let data = crate::paths::data_dir();
        let obj = bridge.getattr("update_ytdlp")?.call1((
            overlay.to_string_lossy().as_ref(),
            data.to_string_lossy().as_ref(),
        ))?;
        let dict = obj.cast_into::<PyDict>()?;
        Ok(UpdateInstallResult {
            updated: dict
                .get_item("updated")?
                .and_then(|v| v.extract().ok())
                .unwrap_or(false),
            version: dict
                .get_item("version")?
                .and_then(|v| v.extract().ok())
                .unwrap_or_default(),
            restart_required: dict
                .get_item("restart_required")?
                .and_then(|v| v.extract().ok())
                .unwrap_or(false),
            message: dict
                .get_item("message")?
                .and_then(|v| v.extract().ok())
                .unwrap_or_default(),
        })
    })
}

pub fn spawn_update_check(tx: std::sync::mpsc::Sender<UpdateEvent>) {
    std::thread::spawn(move || {
        let _ = tx.send(UpdateEvent::Check(check_for_update(false)));
    });
}

pub fn spawn_install_update(tx: std::sync::mpsc::Sender<UpdateEvent>) {
    std::thread::spawn(move || {
        let _ = tx.send(UpdateEvent::Install(install_update()));
    });
}

pub fn resolve_with_breaker(
    resolver: &dyn StreamResolver,
    breaker: &ResolverCircuitBreaker,
    watch_url: &str,
    background: bool,
) -> Result<ResolvedStream, String> {
    if let Some(cached) = get_cached_stream(watch_url) {
        return Ok(cached);
    }

    breaker.check_allowed(Instant::now())?;

    match resolver.resolve_classified(watch_url, background) {
        Ok(resolved) => {
            breaker.record_success();
            cache_stream(watch_url, &resolved);
            Ok(resolved)
        }
        Err(failure) => {
            if failure.trips_breaker {
                breaker.record_failure(Instant::now());
            }
            Err(failure.message)
        }
    }
}

pub fn resolve_with(
    resolver: &dyn StreamResolver,
    watch_url: &str,
    background: bool,
) -> Result<ResolvedStream, String> {
    resolve_with_breaker(resolver, &CIRCUIT_BREAKER, watch_url, background)
}

pub fn resolve_stream(watch_url: &str, background: bool) -> Result<ResolvedStream, String> {
    resolve_with(&PyResolver, watch_url, background)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ytdlp::cache::clear_stream_cache;
    use std::sync::atomic::{AtomicUsize, Ordering};

    struct MockResolver {
        calls: AtomicUsize,
        result: Result<ResolvedStream, String>,
    }

    impl StreamResolver for MockResolver {
        fn resolve(&self, _watch_url: &str, _background: bool) -> Result<ResolvedStream, String> {
            self.calls.fetch_add(1, Ordering::SeqCst);
            self.result.clone()
        }
    }

    fn sample_stream(video_id: &str) -> ResolvedStream {
        ResolvedStream {
            url: format!("https://rr1.googlevideo.com/videoplayback?id={video_id}"),
            headers: vec![("User-Agent".into(), "ANSImuz".into())],
            expires_at: None,
            ext: Some("webm".into()),
            acodec: Some("opus".into()),
            abr: Some(128.0),
            duration_s: Some(180.0),
            video_id: Some(video_id.into()),
            title: Some("Track".into()),
            ytdlp_version: "2026.11.23".into(),
            js_runtime: "bundled-quickjs".into(),
        }
    }

    #[test]
    fn test_resolve_with_uses_mock_and_populates_cache() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        clear_stream_cache();

        let stream = sample_stream("mock_vid_1");

        let mock = MockResolver {
            calls: AtomicUsize::new(0),
            result: Ok(stream.clone()),
        };

        let watch = "https://www.youtube.com/watch?v=mock_vid_1";
        let first = resolve_with(&mock, watch, false).expect("first resolve");
        let second = resolve_with(&mock, watch, true).expect("cached resolve");

        assert_eq!(first, stream);
        assert_eq!(second, stream);
        assert_eq!(mock.calls.load(Ordering::SeqCst), 1);

        clear_stream_cache();
    }

    #[test]
    fn test_resolve_with_propagates_errors_without_caching() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        clear_stream_cache();

        let mock = MockResolver {
            calls: AtomicUsize::new(0),
            result: Err("This track is not available in your region.".into()),
        };

        let watch = "https://www.youtube.com/watch?v=mock_vid_err";
        assert!(resolve_with(&mock, watch, false).is_err());
        assert!(resolve_with(&mock, watch, false).is_err());
        assert_eq!(mock.calls.load(Ordering::SeqCst), 2);
        reset_circuit_breaker();
    }

    #[test]
    fn test_circuit_breaker_opens_blocks_during_cooldown_and_resets() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        clear_stream_cache();

        let breaker =
            ResolverCircuitBreaker::new(3, Duration::from_secs(60), Duration::from_millis(50));
        let failing = MockResolver {
            calls: AtomicUsize::new(0),
            result: Err("extraction failed".into()),
        };

        let watch = "https://www.youtube.com/watch?v=breaker_vid";
        for _ in 0..3 {
            assert!(resolve_with_breaker(&failing, &breaker, watch, false).is_err());
        }
        assert_eq!(failing.calls.load(Ordering::SeqCst), 3);

        // 4th attempt should short-circuit before calling resolver
        let blocked = resolve_with_breaker(&failing, &breaker, watch, false).unwrap_err();
        assert!(blocked.contains("cooldown"), "unexpected error: {blocked}");
        assert_eq!(failing.calls.load(Ordering::SeqCst), 3);

        std::thread::sleep(Duration::from_millis(65));
        let succeeding = MockResolver {
            calls: AtomicUsize::new(0),
            result: Ok(sample_stream("breaker_vid")),
        };
        assert!(resolve_with_breaker(&succeeding, &breaker, watch, false).is_ok());
        assert!(breaker.check_allowed(Instant::now()).is_ok());
        clear_stream_cache();
    }

    #[test]
    fn test_track_specific_failures_do_not_open_circuit_breaker() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        clear_stream_cache();

        let breaker =
            ResolverCircuitBreaker::new(3, Duration::from_secs(60), Duration::from_secs(60));
        let track_errors = [
            "Track is unavailable on YouTube.",
            "This track is not available in your region.",
            "No playable audio format is available for this track.",
            "Video has been removed by the uploader.",
        ];
        for (idx, msg) in track_errors.iter().enumerate() {
            let failing = MockResolver {
                calls: AtomicUsize::new(0),
                result: Err((*msg).to_string()),
            };
            let watch = format!("https://www.youtube.com/watch?v=track_err_{idx}");
            assert!(resolve_with_breaker(&failing, &breaker, &watch, false).is_err());
        }

        // Unrelated playable track must still resolve cleanly without cooldown block
        let succeeding = MockResolver {
            calls: AtomicUsize::new(0),
            result: Ok(sample_stream("playable_ok")),
        };
        assert!(
            resolve_with_breaker(
                &succeeding,
                &breaker,
                "https://www.youtube.com/watch?v=playable_ok",
                false
            )
            .is_ok()
        );
        assert_eq!(succeeding.calls.load(Ordering::SeqCst), 1);
        clear_stream_cache();
    }

    #[test]
    fn test_py_resolve_error_classification() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        Python::attach(|py| {
            let bridge = initialize_backend(py).expect("initialize backend");

            for (attr, msg, expected_trip) in [
                ("TrackNotFoundError", "Removed by uploader", false),
                ("GeoBlockedError", "Region locked", false),
                ("StreamUnavailableError", "No matching audio", false),
                ("ResolverOutdatedError", "", true),
                ("JsRuntimeError", "", true),
                ("RateLimitError", "", true),
                ("NetworkError", "timed out", true),
                ("ProviderError", "internal failure", true),
            ] {
                let cls = bridge.getattr(attr).unwrap();
                let py_err = PyErr::from_value(cls.call1((msg,)).unwrap());
                let classified = classify_py_resolve_error(py, py_err);
                assert_eq!(
                    classified.trips_breaker, expected_trip,
                    "unexpected classification for {attr}({msg}): {classified:?}"
                );
            }
        });
    }
}
