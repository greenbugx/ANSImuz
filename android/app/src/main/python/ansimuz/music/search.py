"""Android-compatible music search adapter for ``ansimuz.music``.

Provider compatibility notes:
- ``ytmusic``: Reuses ``ytmusicapi`` directly rather than ``providers.ytmusic``
  because the desktop wrapper imports ``artwork.thumbnails`` (which requires
  ``pillow``, intentionally excluded on Android). Produces ``PLAYABLE`` results
  with original YouTube watch URLs (never signed stream URLs).
- ``spotify``: Reuses ``providers.spotify._track_to_dict`` and ``SpotifyClient``
  from the repository's ``backend/`` directory. Because Android does not expose
  Spotify-to-YouTube matching or Spotify playback, results are strictly marked
  ``METADATA_ONLY`` and must not be advertised as directly playable.

All imports and client objects are initialized lazily per provider so a YouTube
Music search never initializes Spotify or yt-dlp.
"""

from __future__ import annotations

import os
import queue
import re
import threading
import time
from typing import Any
from urllib.parse import urlsplit

from .cache import TTL_SEARCH_SECONDS, metadata_cache

MAX_SEARCH_LIMIT = 50
DEFAULT_SEARCH_LIMIT = 20
MAX_QUERY_LENGTH = 512
SUPPORTED_PROVIDERS = ("ytmusic", "spotify")

_URL_RE = re.compile(r"https?://\S+", re.IGNORECASE)
_GOOGLE_ARTWORK_HOSTS = frozenset({"yt3.googleusercontent.com", "lh3.googleusercontent.com"})
_GOOGLE_SIZE_RE = re.compile(r"=w(\d+)-h(\d+)(-[A-Za-z0-9_-]*)?$")
DEFAULT_CANONICAL_MAX_EDGE = 1200

_ytmusic_lock = threading.Lock()
_ytmusic_pool: queue.LifoQueue[Any] = queue.LifoQueue(maxsize=3)
_ytmusic_client: Any | None = None


def reset_ytmusic_clients() -> None:
    """Clears pooled and override YTMusic clients (useful for tests)."""
    global _ytmusic_client
    with _ytmusic_lock:
        _ytmusic_client = None
    while True:
        try:
            _ytmusic_pool.get_nowait()
        except queue.Empty:
            break


class EmptyQueryError(ValueError):
    """Raised when a search query is empty or whitespace-only."""


class UnsupportedProviderError(ValueError):
    """Raised when an unsupported search provider identifier is supplied."""


def _sanitize_error_message(message: str) -> str:
    cleaned = _URL_RE.sub("<url>", str(message or ""))
    cleaned = " ".join(cleaned.split())
    return cleaned[:240] if cleaned else "Search failed."


def _ensure_tls_ca_bundle() -> None:
    try:
        import certifi

        ca_path = certifi.where()
        if ca_path and os.path.isfile(ca_path):
            os.environ.setdefault("SSL_CERT_FILE", ca_path)
            os.environ.setdefault("REQUESTS_CA_BUNDLE", ca_path)
    except Exception:
        pass


def _parse_duration_ms(item: dict[str, Any]) -> int | None:
    seconds = item.get("duration_seconds")
    if isinstance(seconds, (int, float)) and not isinstance(seconds, bool) and seconds > 0:
        return int(seconds * 1000)

    duration_str = item.get("duration")
    if isinstance(duration_str, str) and duration_str.strip():
        try:
            total = 0
            for part in duration_str.strip().split(":"):
                value = int(part)
                if value < 0:
                    return None
                total = total * 60 + value
            if total > 0:
                return total * 1000
        except ValueError:
            pass
    return None


def _is_valid_https_url(url: Any) -> bool:
    if not isinstance(url, str):
        return False
    cleaned = url.strip()
    if not cleaned or any(ord(ch) <= 0x20 or ord(ch) == 0x7F for ch in cleaned):
        return False
    parts = urlsplit(cleaned)
    return parts.scheme.lower() == "https" and bool(parts.hostname)


def _upgrade_google_artwork_url(url: str, max_edge: int = DEFAULT_CANONICAL_MAX_EDGE) -> str:
    """Upgrades verified Google artwork URLs while preserving exact aspect ratio.

    Empirically verified against live ``yt3.googleusercontent.com`` responses:
    square ``=w120-h120-l90-rj`` -> ``=w1200-h1200-l90-rj`` (120x120 -> 1200x1200)
    and non-square ``=w894-h372-l90-rj-...`` -> proportional larger size.
    Never modifies ``i.ytimg.com`` or arbitrary external hosts.
    """
    parts = urlsplit(url)
    host = (parts.hostname or "").lower()
    if host not in _GOOGLE_ARTWORK_HOSTS or parts.query or parts.fragment:
        return url
    match = _GOOGLE_SIZE_RE.search(parts.path)
    if match is None:
        return url
    src_w = int(match.group(1))
    src_h = int(match.group(2))
    suffix = match.group(3) or ""
    if src_w <= 0 or src_h <= 0:
        return url
    current_max = max(src_w, src_h)
    if current_max >= max_edge:
        return url
    scale = max_edge / current_max
    new_w = max(1, round(src_w * scale))
    new_h = max(1, round(src_h * scale))
    new_path = f"{parts.path[:match.start()]}=w{new_w}-h{new_h}{suffix}"
    return parts._replace(path=new_path).geturl()


def _pick_best_thumbnail(item: dict[str, Any], prefer_square: bool = True) -> str | None:
    """Selects the highest-resolution valid HTTPS thumbnail from provider metadata.

    - Compares numeric ``width * height`` (never array position or URL length).
    - Breaks ties in favor of square covers when ``prefer_square`` is true.
    - Preserves native aspect ratio for non-square artist/banner images.
    - Upgrades verified ``yt3/lh3.googleusercontent.com`` ``=wN-hM`` URLs up to
      1200px on the long edge so hero/album surfaces are never upscaled from 120px.
    - Falls back cleanly when ``width`` / ``height`` metadata is missing.
    """
    if not isinstance(item, dict):
        return None
    thumbs = item.get("thumbnails")
    if not isinstance(thumbs, list):
        return None

    best_url: str | None = None
    best_rank: tuple[int, int, int] | None = None
    first_valid_unbounded: str | None = None

    for thumb in thumbs:
        if not isinstance(thumb, dict):
            continue
        raw_url = thumb.get("url")
        if not _is_valid_https_url(raw_url):
            continue
        url = raw_url.strip()
        raw_w = thumb.get("width")
        raw_h = thumb.get("height")
        width = raw_w if isinstance(raw_w, int) and not isinstance(raw_w, bool) and raw_w > 0 else 0
        height = raw_h if isinstance(raw_h, int) and not isinstance(raw_h, bool) and raw_h > 0 else 0

        if width <= 0 or height <= 0:
            if first_valid_unbounded is None:
                first_valid_unbounded = url
            continue

        area = width * height
        square_score = -abs(width - height) if prefer_square else 0
        rank = (1, area, square_score)
        if best_rank is None or rank > best_rank:
            best_rank = rank
            best_url = url

    selected = best_url or first_valid_unbounded
    if selected is None:
        return None
    return _upgrade_google_artwork_url(selected)


def _get_ytmusic() -> Any:
    """Checks out a pooled YTMusic client (max 3 instances) without holding locks across I/O."""
    override = _ytmusic_client
    if override is not None:
        return override
    try:
        return _ytmusic_pool.get_nowait()
    except queue.Empty:
        from ytmusicapi import YTMusic

        return YTMusic()


def _release_ytmusic(client: Any) -> None:
    """Returns a real YTMusic instance to the bounded pool if space remains."""
    if client is None or _ytmusic_client is not None:
        return
    if not type(client).__module__.startswith("ytmusicapi"):
        return
    try:
        _ytmusic_pool.put_nowait(client)
    except queue.Full:
        pass


def _is_transient_transport_error(exc: BaseException) -> bool:
    from exceptions import NetworkError

    return isinstance(exc, (NetworkError, ConnectionError, TimeoutError))


def normalize_ytmusic_item(item: Any) -> dict[str, Any] | None:
    if not isinstance(item, dict):
        return None
    video_id_raw = item.get("videoId")
    video_id = video_id_raw.strip() if isinstance(video_id_raw, str) else ""
    title_raw = item.get("title")
    title = title_raw.strip() if isinstance(title_raw, str) else ""
    if not title:
        return None

    artists_raw = item.get("artists")
    artists: list[str] = []
    if isinstance(artists_raw, list):
        for artist in artists_raw:
            if isinstance(artist, dict):
                name = artist.get("name")
                if isinstance(name, str) and name.strip():
                    artists.append(name.strip())
            elif isinstance(artist, str) and artist.strip():
                artists.append(artist.strip())

    album_val = item.get("album")
    album: str | None = None
    if isinstance(album_val, dict):
        name = album_val.get("name")
        if isinstance(name, str) and name.strip():
            album = name.strip()
    elif isinstance(album_val, str) and album_val.strip():
        album = album_val.strip()

    source_url = f"https://www.youtube.com/watch?v={video_id}" if video_id else None
    playability = "PLAYABLE" if video_id else "METADATA_ONLY"
    provider_id = video_id if video_id else None

    return {
        "providerId": provider_id,
        "provider": "ytmusic",
        "title": title,
        "artists": artists,
        "album": album,
        "durationMs": _parse_duration_ms(item),
        "artworkUrl": _pick_best_thumbnail(item),
        "sourceUrl": source_url,
        "playability": playability,
    }


def normalize_spotify_dict(track: Any) -> dict[str, Any] | None:
    if not isinstance(track, dict):
        return None
    track_id_raw = track.get("spotify_id") or track.get("track_id")
    track_id = track_id_raw.strip() if isinstance(track_id_raw, str) else ""
    title_raw = track.get("title")
    title = title_raw.strip() if isinstance(title_raw, str) else ""
    if not title:
        return None

    artists_raw = track.get("artists")
    artists: list[str] = []
    if isinstance(artists_raw, list):
        for artist in artists_raw:
            if isinstance(artist, str) and artist.strip():
                artists.append(artist.strip())

    album_raw = track.get("album")
    album = album_raw.strip() if isinstance(album_raw, str) and album_raw.strip() else None

    duration_raw = track.get("duration_ms")
    duration_ms = (
        int(duration_raw)
        if isinstance(duration_raw, (int, float)) and not isinstance(duration_raw, bool) and duration_raw > 0
        else None
    )

    artwork_raw = track.get("art_url")
    artwork_url = (
        artwork_raw.strip()
        if isinstance(artwork_raw, str) and artwork_raw.strip().startswith("https://")
        else None
    )

    source_raw = track.get("spotify_url")
    source_url = (
        source_raw.strip()
        if isinstance(source_raw, str) and source_raw.strip().startswith("https://")
        else (f"https://open.spotify.com/track/{track_id}" if track_id else None)
    )

    return {
        "providerId": track_id if track_id else None,
        "provider": "spotify",
        "title": title,
        "artists": artists,
        "album": album,
        "durationMs": duration_ms,
        "artworkUrl": artwork_url,
        "sourceUrl": source_url,
        # Android does not expose Spotify-to-YouTube matching or Spotify playback.
        "playability": "METADATA_ONLY",
    }


def _validate_args(query: Any, provider: Any, limit: Any) -> tuple[str, str, int]:
    if not isinstance(query, str):
        raise ValueError("query must be a string.")
    stripped = query.strip()
    if not stripped:
        raise EmptyQueryError("Search query must not be empty.")
    if len(stripped) > MAX_QUERY_LENGTH:
        raise ValueError(f"Search query exceeds maximum length of {MAX_QUERY_LENGTH} characters.")
    if any(ord(ch) < 0x20 or ord(ch) == 0x7F for ch in stripped):
        raise ValueError("Search query contains invalid control characters.")

    if not isinstance(provider, str):
        raise UnsupportedProviderError("provider must be a string.")
    normalized_provider = provider.strip().lower()
    if normalized_provider not in SUPPORTED_PROVIDERS:
        raise UnsupportedProviderError(f"Unsupported search provider: {normalized_provider!r}.")

    if isinstance(limit, bool) or not isinstance(limit, int):
        raise ValueError("limit must be an integer.")
    if limit < 1 or limit > MAX_SEARCH_LIMIT:
        raise ValueError(f"limit must be between 1 and {MAX_SEARCH_LIMIT}.")

    return stripped, normalized_provider, limit


def _search_ytmusic(query: str, limit: int) -> tuple[list[dict[str, Any]], int]:
    from exceptions import ProviderError, classify_error

    last_exc: Exception | None = None
    raw_results: Any = None
    for attempt in range(2):
        yt = None
        try:
            with metadata_cache.metadata_slot("ytmusic.search"):
                yt = _get_ytmusic()
                raw_results = yt.search(query, filter="songs", limit=limit)
            metadata_cache.cooldown.record_success()
            last_exc = None
            break
        except ProviderError as exc:
            if attempt == 0 and _is_transient_transport_error(exc):
                metadata_cache.record_transport_retry()
                last_exc = exc
                time.sleep(0.25)
                continue
            raise
        except Exception as exc:
            classified = classify_error("YouTube Music search failed", exc)
            if attempt == 0 and _is_transient_transport_error(classified):
                metadata_cache.record_transport_retry()
                last_exc = classified
                time.sleep(0.25)
                continue
            raise classified from exc
        finally:
            if yt is not None:
                _release_ytmusic(yt)

    if last_exc is not None:
        raise last_exc

    if not isinstance(raw_results, list):
        raise ProviderError("Malformed response from YouTube Music provider.")

    norm_start = time.monotonic()
    normalized: list[dict[str, Any]] = []
    for item in raw_results[:limit]:
        entry = normalize_ytmusic_item(item)
        if entry is not None:
            normalized.append(entry)
    norm_ms = int((time.monotonic() - norm_start) * 1000)
    return normalized, norm_ms


def _search_spotify(query: str, limit: int) -> tuple[list[dict[str, Any]], int]:
    from exceptions import ProviderError, classify_error

    try:
        from spotify_scraper import SpotifyClient
        from providers.spotify import spotify as spotify_provider

        with SpotifyClient() as client:
            response = client.search(query, types=("track",), limit=limit)
    except ProviderError:
        raise
    except Exception as exc:
        raise classify_error("Spotify search failed", exc) from exc

    raw_tracks = getattr(response, "tracks", None)
    if raw_tracks is None:
        raise ProviderError("Malformed response from Spotify provider.")
    try:
        items = list(raw_tracks)[:limit]
    except TypeError as exc:
        raise ProviderError("Malformed tracks list from Spotify provider.") from exc

    norm_start = time.monotonic()
    normalized: list[dict[str, Any]] = []
    for item in items:
        track_dict = spotify_provider._track_to_dict(item)
        entry = normalize_spotify_dict(track_dict)
        if entry is not None:
            normalized.append(entry)
    norm_ms = int((time.monotonic() - norm_start) * 1000)
    return normalized, norm_ms


def execute_search(
    query: Any,
    provider: Any = "ytmusic",
    limit: Any = DEFAULT_SEARCH_LIMIT,
    force_refresh: bool = False,
) -> dict[str, Any]:
    """Validates, dispatches, caches (memory-only), and normalizes a search request."""
    clean_query, clean_provider, clean_limit = _validate_args(query, provider, limit)
    _ensure_tls_ca_bundle()

    started = time.monotonic()

    def _fetch() -> dict[str, Any]:
        if clean_provider == "ytmusic":
            results, norm_ms = _search_ytmusic(clean_query, clean_limit)
        else:
            metadata_cache.record_request("spotify.search")
            results, norm_ms = _search_spotify(clean_query, clean_limit)
        return {
            "query": clean_query,
            "provider": clean_provider,
            "results": results,
            "resultCount": len(results),
            "normalizationMs": norm_ms,
        }

    cache_key = f"search:{clean_provider}:{clean_limit}:{clean_query.lower()}"
    cached = metadata_cache.get_or_fetch(
        key=cache_key,
        ttl_seconds=TTL_SEARCH_SECONDS,
        fetcher=_fetch,
        force_refresh=bool(force_refresh),
        persist_to_disk=False,
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)

    out = dict(cached.data)
    out["query"] = clean_query
    out["elapsedMs"] = elapsed_ms
    out["cacheStatus"] = cached.cache_status
    out["isStale"] = cached.is_stale
    return out
