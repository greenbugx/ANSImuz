from __future__ import annotations

import http.client
import itertools
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlencode, urlparse

from exceptions import ResolverOutdatedError, StreamUnavailableError, TrackNotFoundError
from providers.ytdlp import errors, options, runtime

_MAX_STREAM_ATTEMPTS = 3
_STREAM_PROBE_TIMEOUT = 10.0
_locks = {
    "interactive": threading.Lock(),
    "background": threading.Lock(),
}
_instances: dict[tuple[str, str], Any] = {}
_cache_dir: str | None = None
_data_dir: str | None = None
_log_path: Path | None = None


def configure(
    cache_dir: str | None = None,
    data_dir: str | None = None,
    log_path: str | None = None,
) -> None:
    """Configures ANSImuz-owned paths and clears cached YoutubeDL instances if changed."""
    global _cache_dir, _data_dir, _log_path
    with _locks["interactive"], _locks["background"]:
        _cache_dir = cache_dir
        _data_dir = data_dir
        _log_path = Path(log_path) if log_path else None
        _instances.clear()


def _create_ydl(params: dict[str, Any]) -> Any:
    import yt_dlp

    options.apply_hermetic_globals()
    return yt_dlp.YoutubeDL(params)


def _get_ydl(kind: str, tier: str) -> Any:
    key = (kind, tier)
    if key not in _instances:
        clients = options.TIER1_PLAYER_CLIENTS if tier == "tier1" else options.FALLBACK_PLAYER_CLIENTS
        params = options.build_params(
            cache_dir=_cache_dir,
            data_dir=_data_dir,
            player_clients=clients,
            log_path=_log_path,
        )
        _instances[key] = _create_ydl(params)
    return _instances[key]


def _discard_ydl(kind: str, tier: str) -> None:
    _instances.pop((kind, tier), None)


def _is_stream_url_playable(url: str, headers: dict[str, Any] | None = None) -> bool:
    req_headers = {
        str(key): str(value)
        for key, value in (headers or {}).items()
        if str(key).lower() not in ("range", "host")
    }
    req_headers["Range"] = "bytes=0-"
    request = urllib.request.Request(url, headers=req_headers, method="HEAD")
    try:
        with urllib.request.urlopen(request, timeout=_STREAM_PROBE_TIMEOUT) as response:
            return 200 <= int(response.status) < 400
    except urllib.error.HTTPError as exc:
        exc.close()
        return False
    except (urllib.error.URLError, TimeoutError, OSError, ValueError, http.client.HTTPException):
        return False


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


def _extract_info_with_tier(url: str, kind: str, tier: str) -> dict[str, Any]:
    try:
        info = _get_ydl(kind, tier).extract_info(url, download=False)
    except Exception as exc:
        raise errors.classify_ytdlp_error(exc) from exc
    if not isinstance(info, dict):
        raise TrackNotFoundError("Track not found or unavailable on YouTube.")
    return info


def _extract_with_tier(url: str, kind: str, tier: str) -> dict[str, Any]:
    for _ in range(_MAX_STREAM_ATTEMPTS):
        info = _extract_info_with_tier(url, kind, tier)
        fields = _extract_stream_fields(info)
        if _is_stream_url_playable(fields["url"], fields["headers"]):
            return fields
        _discard_ydl(kind, tier)
    raise StreamUnavailableError("Resolved audio stream is not playable. Please try again.")


def resolve_stream(url: str, *, background: bool = False) -> dict[str, Any]:
    """
    Resolves a YouTube URL to a direct audio stream URL and HTTP headers.
    Tries fast non-JS audio clients first, escalating to the JS-backed fallback
    clients only when formats are unavailable or solver extraction is needed.
    """
    options.assert_allowed_url(url)
    kind = "background" if background else "interactive"

    with _locks[kind]:
        try:
            return _extract_with_tier(url, kind, "tier1")
        except (StreamUnavailableError, ResolverOutdatedError):
            return _extract_with_tier(url, kind, "fallback")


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
