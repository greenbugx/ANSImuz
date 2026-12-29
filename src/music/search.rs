use std::{
    collections::HashMap,
    sync::{LazyLock, Mutex},
};

use pyo3::prelude::*;
use pyo3::types::{PyDict, PyList, PyModule};

use super::track::{PlaybackSource, Track};
use crate::config::Provider;

pub type SearchResult = (String, Result<Vec<Track>, String>);

#[derive(Clone, Debug)]
pub struct SearchResponse {
    pub generation: u64,
    pub query: String,
    pub result: Result<Vec<Track>, String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PlaylistKind {
    YouTube,
    Spotify,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TrackUrlKind {
    YouTube,
    Spotify,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum MediaUrlKind {
    Playlist(PlaylistKind),
    Track(TrackUrlKind),
}

#[derive(Clone, Debug)]
pub struct PlaylistImport {
    pub title: String,
    pub tracks: Vec<Track>,
}

#[derive(Clone, Debug)]
pub struct PlaylistResponse {
    pub generation: u64,
    pub url: String,
    pub result: Result<PlaylistImport, String>,
}
#[derive(Debug)]
pub struct ResolveResponse {
    pub generation: u64,
    pub source: PlaybackSource,
    pub spotify_id: Option<String>,
    pub title: String,
    pub artist: String,
    pub result: Result<Track, String>,
    pub direct: Option<crate::ytdlp::ResolvedStream>,
}

#[derive(Debug)]
pub struct PrefetchResolveResponse {
    pub prefetch_generation: u64,
    pub entry_id: u64,
    pub result: Result<(Track, Option<String>), String>,
}

pub const MAX_RESOLVED_CACHE_ENTRIES: usize = 200;

struct ResolvedCache {
    entries: HashMap<String, Track>,
    order: Vec<String>,
    capacity: usize,
}

impl ResolvedCache {
    fn new(capacity: usize) -> Self {
        Self {
            entries: HashMap::new(),
            order: Vec::new(),
            capacity: capacity.max(1),
        }
    }

    fn get(&mut self, key: &str) -> Option<Track> {
        let track = self.entries.get(key)?.clone();
        if let Some(pos) = self.order.iter().position(|k| k == key) {
            let k = self.order.remove(pos);
            self.order.push(k);
        }
        Some(track)
    }

    fn insert(&mut self, key: String, track: Track) {
        if self.entries.contains_key(&key) {
            self.entries.insert(key.clone(), track);
            if let Some(pos) = self.order.iter().position(|k| k == &key) {
                let k = self.order.remove(pos);
                self.order.push(k);
            }
            return;
        }

        while self.entries.len() >= self.capacity {
            if !self.order.is_empty() {
                let oldest = self.order.remove(0);
                self.entries.remove(&oldest);
            } else {
                break;
            }
        }

        self.order.push(key.clone());
        self.entries.insert(key, track);
    }

    fn len(&self) -> usize {
        self.entries.len()
    }

    fn clear(&mut self) {
        self.entries.clear();
        self.order.clear();
    }
}

static RESOLVED_CACHE: LazyLock<Mutex<ResolvedCache>> =
    LazyLock::new(|| Mutex::new(ResolvedCache::new(MAX_RESOLVED_CACHE_ENTRIES)));

pub fn get_cached_track(track: &Track) -> Option<Track> {
    if track.has_stream_url() {
        return Some(track.clone());
    }

    let mut guard = match RESOLVED_CACHE.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };

    if let Some(id) = &track.track_id
        && let Some(cached) = guard.get(id)
    {
        return Some(cached);
    }
    if let Some(id) = &track.spotify_id
        && let Some(cached) = guard.get(id)
    {
        return Some(cached);
    }
    guard.get(&track.cache_key())
}

pub fn cache_resolved_track(track: &Track) {
    if !track.has_stream_url() {
        return;
    }

    let mut guard = match RESOLVED_CACHE.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };

    if let Some(id) = &track.track_id {
        guard.insert(id.clone(), track.clone());
    }
    if let Some(id) = &track.spotify_id {
        guard.insert(id.clone(), track.clone());
    }
    guard.insert(track.cache_key(), track.clone());
}

pub fn clear_resolved_cache() {
    let mut guard = match RESOLVED_CACHE.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    guard.clear();
}

pub fn resolved_cache_len() -> usize {
    let guard = match RESOLVED_CACHE.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    guard.len()
}

static LAST_YTDLP_CONFIG: LazyLock<
    Mutex<Option<(std::path::PathBuf, std::path::PathBuf, std::path::PathBuf)>>,
> = LazyLock::new(|| Mutex::new(None));

static STARTUP_OVERLAY_VERIFIED: std::sync::OnceLock<()> = std::sync::OnceLock::new();

const PENDING_OVERLAY_CHECK_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(30);

fn should_skip_pending_overlay_check() -> bool {
    cfg!(test)
        || std::env::var_os("ANSIMUZ_SKIP_OVERLAY_CHECK").is_some()
        || std::env::args_os()
            .nth(1)
            .is_some_and(|arg| arg.as_os_str() == std::ffi::OsStr::new("--self-test"))
}

fn build_pending_overlay_check_cmd(exe: &std::path::Path) -> std::process::Command {
    let mut cmd = std::process::Command::new(exe);
    cmd.arg("--self-test")
        .env("ANSIMUZ_SKIP_OVERLAY_CHECK", "1")
        .env_remove("ANSIMUZ_OVERLAY_TEST_DIR")
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null());
    cmd
}

fn wait_for_pending_overlay_check(
    child: &mut std::process::Child,
    timeout: std::time::Duration,
) -> bool {
    let deadline = std::time::Instant::now() + timeout;
    loop {
        match child.try_wait() {
            Ok(Some(status)) => return status.success(),
            Ok(None) => {
                let now = std::time::Instant::now();
                if now >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    return false;
                }
                let sleep_for = deadline
                    .saturating_duration_since(now)
                    .min(std::time::Duration::from_millis(50));
                std::thread::sleep(sleep_for);
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                return false;
            }
        }
    }
}

fn verify_pending_overlay_once() {
    if should_skip_pending_overlay_check() {
        return;
    }
    STARTUP_OVERLAY_VERIFIED.get_or_init(|| {
        let pending = crate::paths::overlay_base_dir().join("pending");
        if !pending.is_file() || crate::paths::active_overlay_dir().is_none() {
            return;
        }
        let Ok(exe) = std::env::current_exe() else {
            return;
        };
        let ok = build_pending_overlay_check_cmd(&exe)
            .spawn()
            .map(|mut child| {
                wait_for_pending_overlay_check(&mut child, PENDING_OVERLAY_CHECK_TIMEOUT)
            })
            .unwrap_or(false);
        if ok {
            let _ = std::fs::remove_file(pending);
        } else {
            let _ = crate::paths::rollback_overlay_dir();
        }
    });
}

fn prepend_unique_dir(path: &Bound<'_, PyList>, dir: &std::path::Path) -> PyResult<()> {
    if !dir.is_dir() {
        return Ok(());
    }
    let dir_str = dir.to_string_lossy();
    let already_present = path.iter().any(|item| {
        item.extract::<String>()
            .map(|s| s == dir_str.as_ref())
            .unwrap_or(false)
    });
    if !already_present {
        path.insert(0, dir_str.as_ref())?;
    }
    Ok(())
}

fn venv_site_packages(
    sys: &Bound<'_, PyModule>,
    venv_path: &std::path::Path,
) -> PyResult<std::path::PathBuf> {
    #[cfg(windows)]
    {
        let _ = sys;
        Ok(venv_path.join("Lib").join("site-packages"))
    }
    #[cfg(not(windows))]
    {
        let ver = sys.getattr("version_info")?;
        let major: u32 = ver.getattr("major")?.extract()?;
        let minor: u32 = ver.getattr("minor")?.extract()?;
        Ok(venv_path
            .join("lib")
            .join(format!("python{major}.{minor}"))
            .join("site-packages"))
    }
}

pub fn initialize_backend<'py>(py: Python<'py>) -> PyResult<Bound<'py, PyModule>> {
    let backend_dir = crate::paths::backend_dir();
    if !backend_dir.is_dir() {
        return Err(pyo3::exceptions::PyFileNotFoundError::new_err(format!(
            "Backend directory does not exist: {}",
            backend_dir.display()
        )));
    }

    let bridge_file = backend_dir.join("bridge.py");
    if !bridge_file.is_file() {
        return Err(pyo3::exceptions::PyFileNotFoundError::new_err(format!(
            "Backend bridge script not found: {}",
            bridge_file.display()
        )));
    }

    let sys = PyModule::import(py, "sys")?;
    let path = sys.getattr("path")?.cast_into::<PyList>()?;

    if let Ok(venv) = std::env::var("VIRTUAL_ENV") {
        let venv_site = venv_site_packages(&sys, std::path::Path::new(&venv))?;
        prepend_unique_dir(&path, &venv_site)?;
    } else {
        let repo_venv = crate::paths::data_dir().join(".venv");
        if repo_venv.is_dir() {
            let venv_site = venv_site_packages(&sys, &repo_venv)?;
            prepend_unique_dir(&path, &venv_site)?;
        }
    }

    verify_pending_overlay_once();

    // Order from index 0: active overlay -> vendor -> Lib/site-packages -> backend -> venv -> system
    prepend_unique_dir(&path, &backend_dir)?;
    prepend_unique_dir(&path, &crate::paths::site_packages_dir())?;
    prepend_unique_dir(&path, &crate::paths::vendor_dir())?;
    if let Some(overlay_dir) = crate::paths::active_overlay_dir() {
        prepend_unique_dir(&path, &overlay_dir)?;
    }

    let bridge = PyModule::import(py, "bridge")?;

    let cache_base = crate::config::cache_base_dir();
    let cfg = (
        cache_base.join("ytdlp"),
        crate::paths::data_dir(),
        cache_base.join("ytdlp.log"),
    );
    let mut last_cfg = match LAST_YTDLP_CONFIG.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    if last_cfg.as_ref() != Some(&cfg) {
        if let Ok(configure) = bridge.getattr("configure_ytdlp") {
            let _ = configure.call1((
                cfg.0.to_string_lossy().as_ref(),
                cfg.1.to_string_lossy().as_ref(),
                cfg.2.to_string_lossy().as_ref(),
            ));
        }
        *last_cfg = Some(cfg);
    }

    Ok(bridge)
}

pub fn format_py_error(py: Python<'_>, err: PyErr) -> String {
    let type_name = err
        .get_type(py)
        .name()
        .map(|n| n.to_string())
        .unwrap_or_default();
    let message = err.value(py).to_string();

    match type_name.as_str() {
        "NetworkError" => {
            if message.is_empty() {
                "Network connection failed. Please check your internet connection.".to_string()
            } else {
                format!("Network error: {message}")
            }
        }
        "RateLimitError" => {
            if message.is_empty() {
                "Rate limit exceeded. Please wait a moment before retrying.".to_string()
            } else {
                format!("Rate limit exceeded: {message}")
            }
        }
        "AuthenticationError" => {
            if message.is_empty() {
                "Authentication failed. Please check provider credentials.".to_string()
            } else {
                format!("Authentication error: {message}")
            }
        }
        "TrackNotFoundError" => {
            if message.is_empty() {
                "Track not found on provider.".to_string()
            } else {
                message
            }
        }
        "GeoBlockedError" => {
            if message.is_empty() {
                "This track is not available in your region.".to_string()
            } else {
                message
            }
        }
        "BotCheckError" => {
            if message.is_empty() {
                "YouTube requested sign-in or bot verification. Try again later.".to_string()
            } else {
                message
            }
        }
        "StreamUnavailableError" => {
            if message.is_empty() {
                "No playable audio stream found for this track.".to_string()
            } else {
                message
            }
        }
        "ResolverOutdatedError" => {
            if message.is_empty() {
                "YouTube changed, run :update-ytdlp".to_string()
            } else {
                message
            }
        }
        "JsRuntimeError" => {
            if message.is_empty() {
                "JavaScript runtime missing or failed for YouTube extraction.".to_string()
            } else {
                message
            }
        }
        "ProviderError" => {
            if message.is_empty() {
                "Provider error occurred.".to_string()
            } else {
                message
            }
        }
        _ => {
            if !message.is_empty() {
                message
            } else {
                err.to_string()
            }
        }
    }
}

pub fn with_backend<T>(
    f: impl for<'py> FnOnce(Python<'py>, &Bound<'py, PyModule>) -> PyResult<T>,
) -> Result<T, String> {
    Python::attach(|py| {
        let bridge = initialize_backend(py).map_err(|err| format_py_error(py, err))?;
        f(py, &bridge).map_err(|err| format_py_error(py, err))
    })
}

pub fn search_music(query: String, provider: Provider) -> SearchResult {
    let result = with_backend(|_py, bridge| {
        let results = bridge
            .getattr("search_music")?
            .call1((query.clone(), provider.as_str()))?
            .cast_into::<PyList>()?;

        let mut tracks = Vec::with_capacity(results.len());
        for item in results.iter() {
            tracks.push(Track::from_py(&item)?);
        }
        Ok(tracks)
    });

    (query, result)
}

fn classify_media_url(input: &str) -> Option<MediaUrlKind> {
    let trimmed = input.trim();
    if trimmed.is_empty() || trimmed.chars().any(char::is_whitespace) {
        return None;
    }

    if let Some(rest) = trimmed.strip_prefix("spotify:") {
        let mut parts = rest.split(':');
        let kind = parts.next()?;
        let id = parts.next()?;
        if id.is_empty() || parts.next().is_some() {
            return None;
        }
        return match kind {
            "playlist" | "album" => Some(MediaUrlKind::Playlist(PlaylistKind::Spotify)),
            "track" => Some(MediaUrlKind::Track(TrackUrlKind::Spotify)),
            _ => None,
        };
    }

    let candidate = if trimmed.contains("://") {
        trimmed.to_string()
    } else if [
        "open.spotify.com/",
        "play.spotify.com/",
        "youtube.com/",
        "www.youtube.com/",
        "m.youtube.com/",
        "music.youtube.com/",
        "youtu.be/",
    ]
    .iter()
    .any(|prefix| trimmed.to_ascii_lowercase().starts_with(prefix))
    {
        format!("https://{trimmed}")
    } else {
        return None;
    };

    let parsed = reqwest::Url::parse(&candidate).ok()?;
    if !matches!(parsed.scheme(), "http" | "https")
        || !parsed.username().is_empty()
        || parsed.password().is_some()
    {
        return None;
    }

    let host = parsed
        .host_str()?
        .trim_end_matches('.')
        .to_ascii_lowercase();

    match host.as_str() {
        "open.spotify.com" | "play.spotify.com" => {
            let mut segments: Vec<&str> = parsed
                .path_segments()?
                .filter(|seg| !seg.is_empty())
                .collect();
            if segments.first().copied() == Some("embed") {
                segments.remove(0);
            }
            if segments.first().is_some_and(|seg| seg.starts_with("intl-")) {
                segments.remove(0);
            }
            if segments.first().copied() == Some("collection") {
                return Some(MediaUrlKind::Playlist(PlaylistKind::Spotify));
            }
            if segments.len() == 4
                && segments[0] == "user"
                && segments[2] == "playlist"
                && !segments[3].is_empty()
            {
                return Some(MediaUrlKind::Playlist(PlaylistKind::Spotify));
            }
            if segments.len() == 2 && !segments[1].is_empty() {
                return match segments[0] {
                    "playlist" | "album" => Some(MediaUrlKind::Playlist(PlaylistKind::Spotify)),
                    "track" => Some(MediaUrlKind::Track(TrackUrlKind::Spotify)),
                    _ => None,
                };
            }
            None
        }
        "youtube.com" | "www.youtube.com" | "m.youtube.com" | "music.youtube.com" => {
            let has_list_param = parsed
                .query_pairs()
                .any(|(k, v)| k == "list" && !v.trim().is_empty());
            if has_list_param {
                return Some(MediaUrlKind::Playlist(PlaylistKind::YouTube));
            }

            let segments: Vec<&str> = parsed
                .path_segments()
                .map(|segs| segs.filter(|s| !s.is_empty()).collect())
                .unwrap_or_default();
            let is_watch = (segments.is_empty() || segments[0] == "watch")
                && parsed
                    .query_pairs()
                    .any(|(k, v)| k == "v" && !v.trim().is_empty());
            let is_short_or_live = segments.len() >= 2
                && matches!(segments[0], "shorts" | "live" | "embed")
                && !segments[1].trim().is_empty();

            (is_watch || is_short_or_live).then_some(MediaUrlKind::Track(TrackUrlKind::YouTube))
        }
        "youtu.be" => {
            let has_list_param = parsed
                .query_pairs()
                .any(|(k, v)| k == "list" && !v.trim().is_empty());
            if has_list_param {
                return Some(MediaUrlKind::Playlist(PlaylistKind::YouTube));
            }
            let has_video_id = parsed
                .path_segments()
                .and_then(|mut segs| segs.find(|s| !s.trim().is_empty()))
                .is_some();
            has_video_id.then_some(MediaUrlKind::Track(TrackUrlKind::YouTube))
        }
        _ => None,
    }
}

pub fn detect_playlist_kind(input: &str) -> Option<PlaylistKind> {
    match classify_media_url(input) {
        Some(MediaUrlKind::Playlist(kind)) => Some(kind),
        _ => None,
    }
}

pub fn detect_track_kind(input: &str) -> Option<TrackUrlKind> {
    match classify_media_url(input) {
        Some(MediaUrlKind::Track(kind)) => Some(kind),
        _ => None,
    }
}

pub fn is_supported_media_url(input: &str) -> bool {
    classify_media_url(input).is_some()
}

pub fn fetch_playlist(url: &str) -> Result<PlaylistImport, String> {
    with_backend(|_py, bridge| {
        let obj = bridge.getattr("fetch_playlist")?.call1((url,))?;
        let dict = obj.cast_into::<PyDict>()?;
        let title = dict
            .get_item("title")?
            .and_then(|v| v.extract::<String>().ok())
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "Playlist".to_string());
        let raw_tracks = dict
            .get_item("tracks")?
            .ok_or_else(|| pyo3::exceptions::PyKeyError::new_err("missing tracks"))?
            .cast_into::<PyList>()?;

        let mut tracks = Vec::with_capacity(raw_tracks.len());
        for item in raw_tracks.iter() {
            tracks.push(Track::from_py(&item)?);
        }

        Ok(PlaylistImport { title, tracks })
    })
}

pub fn spawn_playlist_import(
    url: String,
    generation: u64,
    tx: std::sync::mpsc::Sender<PlaylistResponse>,
) {
    std::thread::spawn(move || {
        let result = fetch_playlist(&url);
        let _ = tx.send(PlaylistResponse {
            generation,
            url,
            result,
        });
    });
}

pub fn spawn_search(
    query: String,
    provider: Provider,
    generation: u64,
    tx: std::sync::mpsc::Sender<SearchResponse>,
) {
    std::thread::spawn(move || {
        let (q, result) = search_music(query, provider);
        let _ = tx.send(SearchResponse {
            generation,
            query: q,
            result,
        });
    });
}

pub fn spawn_resolve(
    track: Track,
    source: PlaybackSource,
    generation: u64,
    tx: std::sync::mpsc::Sender<ResolveResponse>,
) {
    let spotify_id = track.spotify_id.clone();
    let title = track.title.clone();
    let artist = track.artist.clone();

    std::thread::spawn(move || {
        let mut direct = None;
        let result = match resolve_playable(&track) {
            Ok(resolved) => {
                if let Some(watch_url) = resolved.stream_url.as_deref()
                    && crate::ytdlp::is_youtube_watch_url(watch_url)
                    && crate::playback::AudioPlayer::cached_audio(watch_url).is_none()
                {
                    match crate::ytdlp::resolve_stream(watch_url, false) {
                        Ok(stream) => {
                            direct = Some(stream);
                            Ok(resolved)
                        }
                        Err(err) => Err(err),
                    }
                } else {
                    Ok(resolved)
                }
            }
            Err(err) => Err(err),
        };
        let _ = tx.send(ResolveResponse {
            generation,
            source,
            spotify_id,
            title,
            artist,
            result,
            direct,
        });
    });
}

pub fn resolve_playable(track: &Track) -> Result<Track, String> {
    if let Some(cached) = get_cached_track(track) {
        return Ok(cached);
    }
    let resolved_track = with_backend(|py, bridge| {
        let dict = PyDict::new(py);
        dict.set_item("provider", &track.provider)?;
        if let Some(id) = &track.track_id {
            dict.set_item("track_id", id)?;
        }
        dict.set_item("title", &track.title)?;
        dict.set_item("artist", &track.artist)?;
        if let Some(stream_url) = &track.stream_url {
            dict.set_item("stream_url", stream_url)?;
        } else {
            dict.set_item("stream_url", py.None())?;
        }
        if let Some(art_url) = &track.art_url {
            dict.set_item("art_url", art_url)?;
        } else {
            dict.set_item("art_url", py.None())?;
        }
        if let Some(id) = &track.spotify_id {
            dict.set_item("spotify_id", id)?;
        }
        dict.set_item("artists", track.artists.clone())?;
        if let Some(album) = &track.album {
            dict.set_item("album", album)?;
        }
        if let Some(ms) = track.duration_ms {
            dict.set_item("duration_ms", ms)?;
        }
        let resolved = bridge.getattr("resolve_playable")?.call1((dict,))?;

        let mut resolved_track = Track::from_py(&resolved)?;
        if !resolved_track.has_stream_url() {
            resolved_track.stream_url = track.stream_url.clone();
        }
        if resolved_track.art_url.is_none() {
            resolved_track.art_url = track.art_url.clone();
        }
        if resolved_track.track_id.is_none() {
            resolved_track.track_id = track.track_id.clone();
        }
        if resolved_track.spotify_id.is_none() {
            resolved_track.spotify_id = track.spotify_id.clone();
        }
        if resolved_track.artists.is_empty() {
            resolved_track.artists = track.artists.clone();
        }
        if resolved_track.album.is_none() {
            resolved_track.album = track.album.clone();
        }
        if resolved_track.duration_ms.is_none() {
            resolved_track.duration_ms = track.duration_ms;
        }

        Ok(resolved_track)
    })?;

    cache_resolved_track(&resolved_track);
    Ok(resolved_track)
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_initialize_backend_loads_bridge_and_functions() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let res = with_backend(|_py, bridge| {
            assert!(bridge.hasattr("search_music").unwrap());
            assert!(bridge.hasattr("resolve_playable").unwrap());
            Ok(())
        });
        assert!(
            res.is_ok(),
            "Backend initialization must succeed: {:?}",
            res.err()
        );
    }

    #[test]
    fn test_sys_path_no_redundant_entries() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        Python::attach(|py| {
            // First call
            let _ = initialize_backend(py).unwrap();
            // Second call
            let _ = initialize_backend(py).unwrap();

            let sys = PyModule::import(py, "sys").unwrap();
            let path = sys.getattr("path").unwrap().cast_into::<PyList>().unwrap();
            let backend_str = crate::paths::backend_dir().to_string_lossy().to_string();

            let count = path
                .iter()
                .filter(|item| {
                    item.extract::<String>()
                        .map(|s| s == backend_str)
                        .unwrap_or(false)
                })
                .count();

            assert_eq!(
                count, 1,
                "backend directory must appear exactly once in sys.path"
            );
        });
    }

    #[test]
    fn test_sys_path_precedence_overlay_vendor_site_packages_backend() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let base = std::env::temp_dir().join("ansimuz-syspath-order-test");
        let _ = std::fs::remove_dir_all(&base);

        let data = base.join("data");
        let user_data = base.join("user_data");
        let overlay = user_data.join("ytdlp-overlay").join("2026.12.01");
        let vendor = data.join("vendor");
        let site_packages = data.join("Lib").join("site-packages");
        let backend = data.join("backend");
        let assets = data.join("assets");

        std::fs::create_dir_all(&overlay).unwrap();
        std::fs::create_dir_all(&vendor).unwrap();
        std::fs::create_dir_all(&site_packages).unwrap();
        std::fs::create_dir_all(&backend).unwrap();
        std::fs::create_dir_all(&assets).unwrap();
        std::fs::copy(
            crate::paths::backend_dir().join("bridge.py"),
            backend.join("bridge.py"),
        )
        .ok();
        std::fs::write(
            user_data.join("ytdlp-overlay").join("current"),
            "2026.12.01\n",
        )
        .unwrap();

        unsafe {
            std::env::set_var("ANSIMUZ_DATA_DIR", &data);
            std::env::set_var("ANSIMUZ_USER_DATA_DIR", &user_data);
        }

        Python::attach(|py| {
            let sys = PyModule::import(py, "sys").unwrap();
            let path = sys.getattr("path").unwrap().cast_into::<PyList>().unwrap();
            prepend_unique_dir(&path, &backend).unwrap();
            prepend_unique_dir(&path, &site_packages).unwrap();
            prepend_unique_dir(&path, &vendor).unwrap();
            if let Some(active) = crate::paths::active_overlay_dir() {
                prepend_unique_dir(&path, &active).unwrap();
            }

            let entries: Vec<String> = path
                .iter()
                .filter_map(|item| item.extract::<String>().ok())
                .collect();
            let idx = |p: &std::path::Path| {
                let s = p.to_string_lossy().to_string();
                entries.iter().position(|e| e == &s).unwrap()
            };
            assert!(idx(&overlay) < idx(&vendor));
            assert!(idx(&vendor) < idx(&site_packages));
            assert!(idx(&site_packages) < idx(&backend));
        });

        unsafe {
            std::env::remove_var("ANSIMUZ_DATA_DIR");
            std::env::remove_var("ANSIMUZ_USER_DATA_DIR");
        }
        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_missing_backend_directory_produces_useful_error() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        unsafe {
            std::env::set_var("ANSIMUZ_DATA_DIR", "/tmp/nonexistent_ansimuz_dir_12345");
        }

        let res = with_backend(|_py, _bridge| Ok(()));
        assert!(
            res.is_err(),
            "Missing backend directory must produce an error"
        );
        let err = res.unwrap_err();
        assert!(
            err.contains("Backend directory does not exist")
                || err.contains("Backend bridge script not found"),
            "Error must clearly state missing backend, got: {err}"
        );

        unsafe {
            std::env::remove_var("ANSIMUZ_DATA_DIR");
        }
    }
    #[test]
    fn test_format_py_error_converts_custom_exceptions_cleanly() {
        let _guard = crate::paths::ENV_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        Python::attach(|py| {
            let bridge = initialize_backend(py).expect("initialize backend");
            let net_cls = bridge.getattr("NetworkError").unwrap();
            let net_err = net_cls.call1(("Connection timed out",)).unwrap();
            let net_pyerr = PyErr::from_value(net_err);
            let formatted_net = format_py_error(py, net_pyerr);
            assert_eq!(formatted_net, "Network error: Connection timed out");
            assert!(!formatted_net.contains("Traceback"));
            assert!(!formatted_net.contains("<class"));

            let rate_cls = bridge.getattr("RateLimitError").unwrap();
            let rate_err = rate_cls.call1(("HTTP 429 quota exceeded",)).unwrap();
            let rate_pyerr = PyErr::from_value(rate_err);
            let formatted_rate = format_py_error(py, rate_pyerr);
            assert_eq!(
                formatted_rate,
                "Rate limit exceeded: HTTP 429 quota exceeded"
            );

            let auth_cls = bridge.getattr("AuthenticationError").unwrap();
            let auth_err = auth_cls.call1(("HTTP 401 invalid token",)).unwrap();
            let auth_pyerr = PyErr::from_value(auth_err);
            let formatted_auth = format_py_error(py, auth_pyerr);
            assert_eq!(
                formatted_auth,
                "Authentication error: HTTP 401 invalid token"
            );

            let not_found_cls = bridge.getattr("TrackNotFoundError").unwrap();
            let not_found_err = not_found_cls
                .call1(("No confident match for 'Song'",))
                .unwrap();
            let not_found_pyerr = PyErr::from_value(not_found_err);
            let formatted_not_found = format_py_error(py, not_found_pyerr);
            assert_eq!(formatted_not_found, "No confident match for 'Song'");

            for (attr, msg, expected) in [
                (
                    "GeoBlockedError",
                    "",
                    "This track is not available in your region.",
                ),
                ("BotCheckError", "Sign in to confirm", "Sign in to confirm"),
                (
                    "StreamUnavailableError",
                    "",
                    "No playable audio stream found for this track.",
                ),
                (
                    "ResolverOutdatedError",
                    "",
                    "YouTube changed, run :update-ytdlp",
                ),
                (
                    "JsRuntimeError",
                    "",
                    "JavaScript runtime missing or failed for YouTube extraction.",
                ),
            ] {
                let cls = bridge.getattr(attr).unwrap();
                let py_err = PyErr::from_value(cls.call1((msg,)).unwrap());
                assert_eq!(format_py_error(py, py_err), expected);
            }
        });
    }

    #[test]
    fn test_pending_overlay_check_cmd_sets_recursion_guard() {
        let cmd = build_pending_overlay_check_cmd(std::path::Path::new("ansimuz.exe"));
        let args: Vec<&std::ffi::OsStr> = cmd.get_args().collect();
        assert_eq!(args, vec![std::ffi::OsStr::new("--self-test")]);

        let envs: Vec<(&std::ffi::OsStr, Option<&std::ffi::OsStr>)> = cmd.get_envs().collect();
        assert!(envs.contains(&(
            std::ffi::OsStr::new("ANSIMUZ_SKIP_OVERLAY_CHECK"),
            Some(std::ffi::OsStr::new("1")),
        )));
    }

    #[test]
    fn test_detect_playlist_kind_youtube_ytmusic_and_spotify() {
        assert_eq!(
            detect_playlist_kind("https://www.youtube.com/playlist?list=PL12345"),
            Some(PlaylistKind::YouTube)
        );
        assert_eq!(
            detect_playlist_kind("https://music.youtube.com/playlist?list=OLAK5uy_abc"),
            Some(PlaylistKind::YouTube)
        );
        assert_eq!(
            detect_playlist_kind("https://www.youtube.com/watch?v=abc123&list=PL12345"),
            Some(PlaylistKind::YouTube)
        );
        assert_eq!(
            detect_playlist_kind("https://youtu.be/abc123?list=PL12345"),
            Some(PlaylistKind::YouTube)
        );
        assert_eq!(
            detect_playlist_kind("music.youtube.com/playlist?list=PL12345"),
            Some(PlaylistKind::YouTube)
        );

        assert_eq!(
            detect_playlist_kind("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=123"),
            Some(PlaylistKind::Spotify)
        );
        assert_eq!(
            detect_playlist_kind("https://open.spotify.com/intl-en/album/4aawyAB9vmqN3uQ7FjRGTy"),
            Some(PlaylistKind::Spotify)
        );
        assert_eq!(
            detect_playlist_kind(
                "https://open.spotify.com/user/alice/playlist/37i9dQZF1DXcBWIGoYBM5M"
            ),
            Some(PlaylistKind::Spotify)
        );
        assert_eq!(
            detect_playlist_kind("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"),
            Some(PlaylistKind::Spotify)
        );
        assert_eq!(
            detect_playlist_kind("https://open.spotify.com/collection/tracks"),
            Some(PlaylistKind::Spotify)
        );

        assert_eq!(
            detect_playlist_kind("https://www.youtube.com/watch?v=abc123"),
            None
        );
        assert_eq!(
            detect_playlist_kind("https://open.spotify.com/track/12345"),
            None
        );
        assert_eq!(
            detect_playlist_kind("https://soundcloud.com/artist/sets/mix"),
            None
        );
        assert_eq!(detect_playlist_kind("paheli advait"), None);
    }

    #[test]
    fn test_detect_track_kind_youtube_ytmusic_and_spotify() {
        assert_eq!(
            detect_track_kind("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
            Some(TrackUrlKind::YouTube)
        );
        assert_eq!(
            detect_track_kind("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
            Some(TrackUrlKind::YouTube)
        );
        assert_eq!(
            detect_track_kind("https://youtu.be/dQw4w9WgXcQ?si=123"),
            Some(TrackUrlKind::YouTube)
        );
        assert_eq!(
            detect_track_kind("https://www.youtube.com/shorts/shortId123"),
            Some(TrackUrlKind::YouTube)
        );
        assert_eq!(
            detect_track_kind("music.youtube.com/watch?v=dQw4w9WgXcQ"),
            Some(TrackUrlKind::YouTube)
        );

        assert_eq!(
            detect_track_kind("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc"),
            Some(TrackUrlKind::Spotify)
        );
        assert_eq!(
            detect_track_kind("https://open.spotify.com/intl-en/track/4cOdK2wGLETKBW3PvgPWqT"),
            Some(TrackUrlKind::Spotify)
        );
        assert_eq!(
            detect_track_kind("spotify:track:4cOdK2wGLETKBW3PvgPWqT"),
            Some(TrackUrlKind::Spotify)
        );

        // Playlists and raw queries must not classify as single tracks
        assert_eq!(
            detect_track_kind("https://www.youtube.com/watch?v=abc123&list=PL12345"),
            None
        );
        assert_eq!(
            detect_track_kind("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
            None
        );
        assert_eq!(
            detect_track_kind("https://open.spotify.com/collection/tracks"),
            None
        );
        assert_eq!(detect_track_kind("paheli advait"), None);

        assert!(is_supported_media_url("https://youtu.be/dQw4w9WgXcQ"));
        assert!(is_supported_media_url(
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
        ));
        assert!(!is_supported_media_url("paheli advait"));
    }
}
