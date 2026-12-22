from __future__ import annotations

import itertools
import random
import threading
import time
import urllib.error
import urllib.request
from collections import OrderedDict
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlencode, urlparse

from exceptions import (
    AuthenticationError,
    BotCheckError,
    RateLimitError,
    ResolverOutdatedError,
    StreamUnavailableError,
    TrackNotFoundError,
)
from providers.ytdlp import errors, options, runtime

_locks = {
    "interactive": threading.Lock(),
    "background": threading.Lock(),
}
_semaphores = {
    "interactive": threading.BoundedSemaphore(1),
    "background": threading.BoundedSemaphore(1),
}
_instances: dict[tuple[str, str, str], Any] = {}
_cache_dir: str | None = None
_data_dir: str | None = None
_log_path: Path | None = None

STREAM_CACHE_MAX_ENTRIES = 100
STREAM_EXPIRY_SAFETY_MARGIN_SECONDS = 600
DEFAULT_STREAM_CACHE_TTL_SECONDS = 1800
STREAM_PROBE_TIMEOUT_SECONDS = 6.0
RESOLVE_TOTAL_BUDGET_SECONDS = 12.0

COOLDOWN_BASE_SECONDS = 30.0
COOLDOWN_MAX_SECONDS = 600.0


@dataclass
class _CachedStreamEntry:
    stream: dict[str, Any]
    cached_at_wall: float
    expires_at_wall: float | None


@dataclass
class _StreamFlight:
    event: threading.Event
    stream: dict[str, Any] | None = None
    error: BaseException | None = None


_stream_cache_lock = threading.Lock()
_stream_cache: OrderedDict[tuple[str, str], _CachedStreamEntry] = OrderedDict()
_stream_flight_lock = threading.Lock()
_stream_inflight: dict[tuple[str, str], _StreamFlight] = {}

_cooldown_lock = threading.Lock()
_cooldown_until_mono: float = 0.0
_cooldown_streak: int = 0

_diag_lock = threading.Lock()
_diag_counters: dict[str, int] = {
    "streamCacheHits": 0,
    "streamCacheMisses": 0,
    "streamSingleFlightJoined": 0,
    "probeSuccess": 0,
    "probeFail": 0,
    "cooldownStarts": 0,
    "resolveErrors": 0,
    "resolveFallbackEscalations": 0,
}


def configure(
    cache_dir: str | None = None,
    data_dir: str | None = None,
    log_path: Path | None = None,
    qjs_path: str | None = None,
) -> None:
    """Configures ANSImuz-owned paths and clears cached instances/streams if changed."""
    global _cache_dir, _data_dir, _log_path, _cooldown_until_mono, _cooldown_streak
    with _locks["interactive"], _locks["background"]:
        _cache_dir = cache_dir
        _data_dir = data_dir
        _log_path = Path(log_path) if log_path else None
        runtime.set_explicit_qjs_path(qjs_path)
        _instances.clear()
    with _stream_cache_lock:
        _stream_cache.clear()
    with _stream_flight_lock:
        _stream_inflight.clear()
    with _cooldown_lock:
        _cooldown_until_mono = 0.0
        _cooldown_streak = 0


def _create_ydl(params: dict[str, Any]) -> Any:
    import yt_dlp

    options.apply_hermetic_globals()
    # Skip loading ~1,800 extractors when running real yt-dlp (keeps FakeYdl mocks intact).
    if getattr(yt_dlp.YoutubeDL, "__module__", "").startswith("yt_dlp"):
        try:
            from yt_dlp.extractor.youtube import YoutubeIE

            ydl = yt_dlp.YoutubeDL(params, auto_init=False)
            ydl.add_info_extractor(YoutubeIE())
            return ydl
        except Exception:
            pass
    return yt_dlp.YoutubeDL(params)


def _get_ydl(kind: str, tier: str, quality_tier: str = "standard") -> Any:
    norm_quality = str(quality_tier or "standard").strip().lower()
    key = (kind, tier, norm_quality)
    if key not in _instances:
        clients = options.TIER1_PLAYER_CLIENTS if tier == "tier1" else options.FALLBACK_PLAYER_CLIENTS
        params = options.build_params(
            cache_dir=_cache_dir,
            data_dir=_data_dir,
            player_clients=clients,
            log_path=_log_path,
            format_selector=options.format_for_quality_tier(norm_quality),
        )
        _instances[key] = _create_ydl(params)
    return _instances[key]


def _expires_at(url: str) -> int | None:
    try:
        return int(parse_qs(urlparse(url).query)["expire"][0])
    except (KeyError, IndexError, ValueError):
        return None


def _extract_stream_fields(info: dict[str, Any]) -> dict[str, Any]:
    if not info:
        raise StreamUnavailableError("No playable audio format is available for this track.")

    if info.get("entries"):
        entries = list(info["entries"])
        if not entries:
            raise StreamUnavailableError("No playable audio format is available for this track.")
        info = entries[0]

    stream_url = info.get("url")
    if not stream_url:
        for fmt in info.get("requested_formats") or []:
            if fmt.get("acodec") not in (None, "none") and fmt.get("url"):
                stream_url = fmt["url"]
                info = {**info, **fmt}
                break

    if not stream_url:
        raise StreamUnavailableError("No playable audio format is available for this track.")

    import yt_dlp

    rt_status = runtime.runtime_status(_data_dir)
    return {
        "url": stream_url,
        "headers": dict(info.get("http_headers") or {}),
        "expires_at": _expires_at(stream_url),
        "ext": info.get("ext"),
        "acodec": info.get("acodec"),
        "abr": info.get("abr"),
        "duration_s": info.get("duration"),
        "video_id": info.get("id"),
        "title": info.get("title"),
        "ytdlp_version": yt_dlp.version.__version__,
        "js_runtime": rt_status["mode"],
    }


def _extract_info_with_tier(
    url: str,
    kind: str,
    tier: str,
    quality_tier: str = "standard",
) -> dict[str, Any]:
    try:
        info = _get_ydl(kind, tier, quality_tier=quality_tier).extract_info(url, download=False)
    except Exception as exc:
        raise errors.classify_ytdlp_error(exc) from exc
    if not isinstance(info, dict):
        raise TrackNotFoundError("Track not found or unavailable on YouTube.")
    return info


def _extract_with_tier(
    url: str,
    kind: str,
    tier: str,
    quality_tier: str = "standard",
) -> dict[str, Any]:
    return _extract_stream_fields(_extract_info_with_tier(url, kind, tier, quality_tier=quality_tier))


def _inc_diag(key: str, delta: int = 1) -> None:
    with _diag_lock:
        _diag_counters[key] = _diag_counters.get(key, 0) + delta


def stream_diagnostics() -> dict[str, Any]:
    """Returns redacted stream resolver counters and cooldown status (never logs URLs)."""
    with _stream_cache_lock:
        cache_size = len(_stream_cache)
    with _cooldown_lock:
        rem = max(0.0, _cooldown_until_mono - time.monotonic())
        streak = _cooldown_streak
    with _diag_lock:
        counters = dict(_diag_counters)
    return {
        **counters,
        "streamCacheEntries": cache_size,
        "streamCooldownActive": rem > 0.0,
        "streamCooldownRemainingSeconds": round(rem, 2),
        "streamCooldownStreak": streak,
    }


def _cooldown_remaining_seconds() -> float:
    with _cooldown_lock:
        rem = _cooldown_until_mono - time.monotonic()
        return rem if rem > 0.0 else 0.0


def _trigger_cooldown() -> float:
    global _cooldown_until_mono, _cooldown_streak
    with _cooldown_lock:
        _cooldown_streak += 1
        base = min(COOLDOWN_MAX_SECONDS, COOLDOWN_BASE_SECONDS * (2 ** min(_cooldown_streak - 1, 5)))
        duration = max(COOLDOWN_BASE_SECONDS, min(COOLDOWN_MAX_SECONDS, base * random.uniform(0.9, 1.1)))
        deadline = time.monotonic() + duration
        if deadline > _cooldown_until_mono:
            _cooldown_until_mono = deadline
        rem = max(0.0, _cooldown_until_mono - time.monotonic())
    _inc_diag("cooldownStarts")
    return rem


def _reset_cooldown_streak() -> None:
    global _cooldown_streak
    with _cooldown_lock:
        _cooldown_streak = 0


def _stream_cache_key(url: str, quality_tier: str) -> tuple[str, str]:
    norm_quality = str(quality_tier or "standard").strip().lower() or "standard"
    try:
        _, _, video_id = normalize_youtube_track_url(url)
        return video_id, norm_quality
    except ValueError:
        return url.strip(), norm_quality


def _copy_stream_result(stream: dict[str, Any]) -> dict[str, Any]:
    copied = dict(stream)
    copied["headers"] = dict(stream.get("headers") or {})
    return copied


def _get_cached_stream(key: tuple[str, str]) -> dict[str, Any] | None:
    now_wall = time.time()
    with _stream_cache_lock:
        entry = _stream_cache.get(key)
        if entry is None:
            return None
        expires = entry.expires_at_wall
        if expires is not None:
            is_valid = (expires - STREAM_EXPIRY_SAFETY_MARGIN_SECONDS) > now_wall
        else:
            is_valid = (entry.cached_at_wall + DEFAULT_STREAM_CACHE_TTL_SECONDS) > now_wall
        if not is_valid:
            _stream_cache.pop(key, None)
            return None
        _stream_cache.move_to_end(key)
        return _copy_stream_result(entry.stream)


def _put_cached_stream(key: tuple[str, str], stream: dict[str, Any]) -> None:
    now_wall = time.time()
    raw_exp = stream.get("expires_at")
    exp_wall = float(raw_exp) if isinstance(raw_exp, (int, float)) and not isinstance(raw_exp, bool) else None
    entry = _CachedStreamEntry(
        stream=_copy_stream_result(stream),
        cached_at_wall=now_wall,
        expires_at_wall=exp_wall,
    )
    with _stream_cache_lock:
        _stream_cache[key] = entry
        _stream_cache.move_to_end(key)
        while len(_stream_cache) > STREAM_CACHE_MAX_ENTRIES:
            _stream_cache.popitem(last=False)


def _evict_cached_stream(key: tuple[str, str]) -> None:
    with _stream_cache_lock:
        _stream_cache.pop(key, None)


def probe_stream_url(
    stream_url: str,
    headers: dict[str, Any] | None = None,
    timeout_s: float = STREAM_PROBE_TIMEOUT_SECONDS,
) -> tuple[bool, int | None]:
    """Verifies reachability of a direct audio stream URL with Range: bytes=0-1."""
    req_headers: dict[str, str] = {}
    if isinstance(headers, dict):
        for k, v in headers.items():
            if k is None or v is None:
                continue
            key_str = str(k).strip()
            if key_str.lower() in ("range", "cookie"):
                continue
            req_headers[key_str] = str(v)
    req_headers["Range"] = "bytes=0-1"

    req = urllib.request.Request(stream_url, headers=req_headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout_s) as resp:
            status = int(getattr(resp, "status", None) or resp.getcode() or 200)
            ok = 200 <= status < 300
            _inc_diag("probeSuccess" if ok else "probeFail")
            return ok, status
    except urllib.error.HTTPError as exc:
        _inc_diag("probeFail")
        return False, int(exc.code)
    except Exception:
        _inc_diag("probeFail")
        return False, None


_DEFAULT_PROBE_FN = probe_stream_url


def _should_probe_stream() -> bool:
    if probe_stream_url is not _DEFAULT_PROBE_FN:
        return True
    try:
        import yt_dlp

        return getattr(yt_dlp.YoutubeDL, "__module__", "").startswith("yt_dlp")
    except Exception:
        return False


def _extract_and_probe_with_tier(
    url: str,
    kind: str,
    tier: str,
    quality_tier: str,
) -> tuple[dict[str, Any] | None, int | None]:
    stream = _extract_with_tier(url, kind, tier, quality_tier=quality_tier)
    if not _should_probe_stream():
        return stream, 206
    ok, status = probe_stream_url(stream["url"], stream.get("headers"))
    if ok:
        return stream, status
    return None, status


def _resolve_uncached(
    url: str,
    *,
    background: bool,
    quality_tier: str,
) -> dict[str, Any]:
    kind = "background" if background else "interactive"
    sem = _semaphores[kind]
    lock = _locks[kind]
    started_mono = time.monotonic()

    sem.acquire()
    try:
        with lock:
            probe_status: int | None = None
            try:
                stream, probe_status = _extract_and_probe_with_tier(url, kind, "tier1", quality_tier)
                if stream is not None:
                    return stream
                # Probe failed (e.g. HTTP 403/410): escalate once if within resolve budget.
                if (time.monotonic() - started_mono) < RESOLVE_TOTAL_BUDGET_SECONDS:
                    _inc_diag("resolveFallbackEscalations")
                    fallback_stream, fb_status = _extract_and_probe_with_tier(url, kind, "fallback", quality_tier)
                    if fallback_stream is not None:
                        return fallback_stream
                    probe_status = fb_status if fb_status is not None else probe_status
            except (StreamUnavailableError, ResolverOutdatedError):
                if (time.monotonic() - started_mono) >= RESOLVE_TOTAL_BUDGET_SECONDS:
                    raise
                _inc_diag("resolveFallbackEscalations")
                fallback_stream, fb_status = _extract_and_probe_with_tier(url, kind, "fallback", quality_tier)
                if fallback_stream is not None:
                    return fallback_stream
                probe_status = fb_status

            if probe_status == 429:
                raise RateLimitError("Stream probe returned HTTP 429 Too Many Requests.")
            if probe_status in (401, 403):
                raise AuthenticationError(f"Resolved stream rejected probe with HTTP {probe_status}.")
            raise StreamUnavailableError("Resolved stream failed playback reachability probe.")
    finally:
        sem.release()


def resolve_stream(
    url: str,
    *,
    background: bool = False,
    quality_tier: str = "standard",
    force_refresh: bool = False,
) -> dict[str, Any]:
    """
    Resolves a YouTube URL to a verified direct audio stream URL and HTTP headers.

    Uses a bounded in-memory URL cache (valid until expire - 600s), Range bytes=0-1
    probing before caching, single-flight deduplication per (videoId, qualityTier),
    separate foreground/background semaphores, and exponential cooldown backoff.
    """
    options.assert_allowed_url(url)
    norm_quality = str(quality_tier or "standard").strip().lower() or "standard"
    key = _stream_cache_key(url, norm_quality)

    if force_refresh:
        _evict_cached_stream(key)
    else:
        cached = _get_cached_stream(key)
        if cached is not None:
            _inc_diag("streamCacheHits")
            return cached

    cooldown_rem = _cooldown_remaining_seconds()
    if cooldown_rem > 0.0:
        raise RateLimitError(
            f"Stream resolution cooldown active ({int(cooldown_rem)}s remaining)."
        )

    is_owner = False
    with _stream_flight_lock:
        flight = _stream_inflight.get(key)
        if flight is None:
            flight = _StreamFlight(event=threading.Event())
            _stream_inflight[key] = flight
            is_owner = True
        else:
            _inc_diag("streamSingleFlightJoined")

    if not is_owner:
        flight.event.wait()
        if flight.error is not None:
            raise flight.error
        assert flight.stream is not None
        return _copy_stream_result(flight.stream)

    try:
        _inc_diag("streamCacheMisses")
        stream = _resolve_uncached(url, background=background, quality_tier=norm_quality)
        _put_cached_stream(key, stream)
        _reset_cooldown_streak()
        flight.stream = _copy_stream_result(stream)
        return _copy_stream_result(stream)
    except BaseException as exc:
        _inc_diag("resolveErrors")
        if isinstance(exc, (RateLimitError, BotCheckError, AuthenticationError)):
            _trigger_cooldown()
        flight.error = exc
        raise
    finally:
        with _stream_flight_lock:
            _stream_inflight.pop(key, None)
        flight.event.set()


def refresh_stream(
    url: str,
    *,
    background: bool = False,
    quality_tier: str = "standard",
) -> dict[str, Any]:
    """Invalidates cached URL for this video/tier and resolves + probes a fresh stream."""
    return resolve_stream(
        url,
        background=background,
        quality_tier=quality_tier,
        force_refresh=True,
    )


def _format_bundle_age(module_file: str | None) -> str | None:
    if not module_file:
        return None
    try:
        age_secs = max(0.0, time.time() - Path(module_file).stat().st_mtime)
    except OSError:
        return None
    days = int(age_secs // 86400)
    if days < 1:
        return "<1d"
    if days < 60:
        return f"{days}d"
    return f"{days // 30}mo"


def ytdlp_status() -> dict[str, Any]:
    import yt_dlp

    rt = runtime.runtime_status(_data_dir)
    return {
        "version": yt_dlp.version.__version__,
        "bundle_age": _format_bundle_age(getattr(yt_dlp, "__file__", None)),
        "js_runtime": rt["mode"],
        "js_runtime_path": rt["path"],
    }


def ytdlp_warmup() -> dict[str, Any]:
    options.apply_hermetic_globals()
    with _locks["interactive"]:
        _get_ydl("interactive", "tier1")
    return ytdlp_status()


def _prepare_youtube_url(url: str, *, err_msg: str) -> tuple[Any, str, dict[str, list[str]]]:
    """Normalizes scheme and validates a YouTube or YouTube Music URL."""
    raw = (url or "").strip()
    if not raw or any(ch.isspace() for ch in raw):
        raise ValueError(err_msg)
    if "://" not in raw:
        raw = f"https://{raw}"
    elif raw.lower().startswith("http://"):
        raw = f"https://{raw[7:]}"

    options.assert_allowed_url(raw)
    parsed = urlparse(raw)
    host = (parsed.hostname or "").rstrip(".").lower()
    qs = parse_qs(parsed.query)
    return parsed, host, qs


def normalize_youtube_playlist_url(url: str) -> tuple[str, str]:
    """Validates and normalizes a YouTube or YouTube Music playlist URL."""
    parsed, host, qs = _prepare_youtube_url(url, err_msg="Unsupported YouTube playlist URL")
    list_id = (qs.get("list") or [""])[0].strip()
    if not list_id:
        raise ValueError("URL does not include a playlist ID")

    target_host = "music.youtube.com" if host == "music.youtube.com" else "www.youtube.com"
    if list_id.startswith("RD"):
        video_id = (qs.get("v") or [""])[0].strip()
        if not video_id and host == "youtu.be":
            video_id = parsed.path.strip("/").split("/")[0]
        if video_id:
            query = urlencode({"v": video_id, "list": list_id})
            return f"https://{target_host}/watch?{query}", target_host

    return f"https://{target_host}/playlist?{urlencode({'list': list_id})}", target_host


def _extract_flat_video_id(entry: dict[str, Any]) -> str:
    video_id = str(entry.get("id") or "").strip()
    if video_id:
        return video_id
    entry_url = str(entry.get("url") or "").strip()
    if not entry_url:
        return ""
    if "://" not in entry_url and "/" not in entry_url:
        return entry_url
    parsed = urlparse(entry_url)
    qs = parse_qs(parsed.query)
    return (qs.get("v") or [""])[0].strip()


def _is_usable_flat_thumbnail(url: str, width: int, height: int) -> bool:
    if width and height and (width < 200 or height < 200):
        return False
    lower = url.lower()
    if "ytimg.com/" in lower and (
        "?sqp=" in lower or "/default." in lower or "/mqdefault." in lower
    ):
        return False
    return True


def _best_flat_thumbnail(entry: dict[str, Any], video_id: str) -> str:
    thumbs = entry.get("thumbnails") or []
    best_url = ""
    best_area = -1
    for thumb in thumbs:
        if not isinstance(thumb, dict):
            continue
        url = str(thumb.get("url") or "").strip()
        if not url:
            continue
        width = int(thumb.get("width") or 0)
        height = int(thumb.get("height") or 0)
        if not _is_usable_flat_thumbnail(url, width, height):
            continue
        area = width * height
        if area >= best_area:
            best_area = area
            best_url = url
    if best_url:
        return best_url
    single = str(entry.get("thumbnail") or "").strip()
    if single and _is_usable_flat_thumbnail(single, 0, 0):
        return single
    return f"https://img.youtube.com/vi/{video_id}/maxresdefault.jpg"


def _build_youtube_track_dict(
    entry: dict[str, Any],
    target_host: str,
    *,
    fallback_video_id: str = "",
    prefer_track_title: bool = False,
) -> dict[str, Any] | None:
    if not isinstance(entry, dict):
        return None
    if entry.get("_type") in ("playlist", "multi_video"):
        return None

    raw_title = (entry.get("track") or entry.get("title")) if prefer_track_title else entry.get("title")
    title = str(raw_title or "").strip()
    if not title or title in ("[Deleted video]", "[Private video]", "[Unavailable video]"):
        return None

    video_id = _extract_flat_video_id(entry) or fallback_video_id.strip()
    if not video_id:
        return None

    artists_raw = entry.get("artists") or []
    artists: list[str] = []
    for item in artists_raw:
        if isinstance(item, dict) and item.get("name"):
            artists.append(str(item["name"]).strip())
        elif isinstance(item, str) and item.strip():
            artists.append(item.strip())

    if not artists:
        raw_artist = (
            entry.get("artist")
            or entry.get("uploader")
            or entry.get("channel")
            or "Unknown Artist"
        )
        cleaned = str(raw_artist).strip()
        if cleaned.endswith(" - Topic"):
            cleaned = cleaned[: -len(" - Topic")].strip()
        if cleaned:
            artists = [cleaned]

    artist = ", ".join(artists) if artists else "Unknown Artist"
    duration = entry.get("duration")
    duration_ms = int(float(duration) * 1000) if isinstance(duration, (int, float)) and duration > 0 else None
    album = str(entry.get("album") or "").strip() or None

    return {
        "provider": "ytmusic",
        "track_id": video_id,
        "title": title,
        "artist": artist,
        "album": album,
        "art_url": _best_flat_thumbnail(entry, video_id),
        "stream_url": f"https://{target_host}/watch?v={video_id}",
        "duration_ms": duration_ms,
        "artists": artists or [artist],
        "source": "youtube",
    }


def _flat_entry_to_track(entry: dict[str, Any], target_host: str) -> dict[str, Any] | None:
    return _build_youtube_track_dict(entry, target_host)


def normalize_youtube_track_url(url: str) -> tuple[str, str, str]:
    """Validates and normalizes a single YouTube or YouTube Music video URL."""
    parsed, host, qs = _prepare_youtube_url(url, err_msg="Unsupported YouTube track URL")
    if (qs.get("list") or [""])[0].strip():
        raise ValueError("URL includes a playlist ID")

    segments = [seg for seg in parsed.path.split("/") if seg]
    video_id = ""
    if host == "youtu.be":
        video_id = segments[0].strip() if segments else ""
    elif not segments or segments[0] == "watch":
        video_id = (qs.get("v") or [""])[0].strip()
    elif len(segments) >= 2 and segments[0] in ("shorts", "live", "embed"):
        video_id = segments[1].strip()

    if not video_id:
        raise ValueError("URL does not include a YouTube video ID")

    target_host = "music.youtube.com" if host == "music.youtube.com" else "www.youtube.com"
    return f"https://{target_host}/watch?v={video_id}", target_host, video_id


def resolve_track(url: str) -> dict[str, Any]:
    """Extracts metadata for a single YouTube or YouTube Music track URL."""
    watch_url, target_host, video_id = normalize_youtube_track_url(url)

    with _locks["interactive"]:
        try:
            info = _extract_info_with_tier(watch_url, "interactive", "tier1")
        except (StreamUnavailableError, ResolverOutdatedError):
            info = _extract_info_with_tier(watch_url, "interactive", "fallback")

    if info.get("entries"):
        entries = [entry for entry in info["entries"] if isinstance(entry, dict)]
        if not entries:
            raise TrackNotFoundError("Track not found or unavailable on YouTube.")
        info = entries[0]

    track = _build_youtube_track_dict(
        info,
        target_host,
        fallback_video_id=video_id,
        prefer_track_title=True,
    )
    if track is None:
        raise TrackNotFoundError("Track not found or unavailable on YouTube.")
    return track


def resolve_playlist(
    url: str,
    *,
    max_tracks: int = options.MAX_PLAYLIST_TRACKS,
) -> dict[str, Any]:
    """Extracts flat track metadata for all playable entries in a YouTube playlist."""
    normalized_url, target_host = normalize_youtube_playlist_url(url)
    params = options.build_playlist_params(
        cache_dir=_cache_dir,
        data_dir=_data_dir,
        log_path=_log_path,
        max_tracks=max_tracks,
    )

    try:
        with _create_ydl(params) as ydl:
            info = ydl.extract_info(normalized_url, download=False)
    except Exception as exc:
        raise errors.classify_ytdlp_error(exc) from exc

    if not isinstance(info, dict):
        raise TrackNotFoundError("Playlist not found or unavailable on YouTube.")

    playlist_title = str(info.get("title") or info.get("playlist_title") or "YouTube Playlist").strip()
    entries = itertools.islice(info.get("entries") or (), max_tracks)
    tracks: list[dict[str, Any]] = []
    for entry in entries:
        track = _flat_entry_to_track(entry, target_host)
        if track is not None:
            tracks.append(track)

    if not tracks:
        raise TrackNotFoundError("Playlist contains no playable tracks on YouTube.")

    return {
        "provider": "youtube",
        "title": playlist_title or "YouTube Playlist",
        "tracks": tracks,
    }