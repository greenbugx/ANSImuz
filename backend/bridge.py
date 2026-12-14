from __future__ import annotations
from typing import Any

from exceptions import (
    AuthenticationError,
    BotCheckError,
    GeoBlockedError,
    JsRuntimeError,
    NetworkError,
    ProviderError,
    RateLimitError,
    ResolverOutdatedError,
    StreamUnavailableError,
    TrackNotFoundError,
    classify_error,
)
from providers import spotify, ytdlp, ytmusic
from providers.lyrics import get_lyrics as _get_lyrics

TrackDict = dict[str, Any]

__all__ = [
    "AuthenticationError",
    "BotCheckError",
    "GeoBlockedError",
    "JsRuntimeError",
    "NetworkError",
    "ProviderError",
    "RateLimitError",
    "ResolverOutdatedError",
    "StreamUnavailableError",
    "TrackNotFoundError",
    "check_ytdlp_update",
    "classify_playlist_url",
    "classify_track_url",
    "configure_ytdlp",
    "fetch_lyrics",
    "fetch_playlist",
    "get_lyrics",
    "resolve_playable",
    "resolve_stream",
    "search_music",
    "self_test",
    "update_ytdlp",
    "verify_ytdlp_overlay",
    "ytdlp_status",
    "ytdlp_warmup",
]


def configure_ytdlp(
    cache_dir: str | None = None,
    data_dir: str | None = None,
    log_path: str | None = None,
) -> None:
    """Configures ANSImuz-owned paths for the embedded yt-dlp resolver."""
    ytdlp.configure(cache_dir=cache_dir, data_dir=data_dir, log_path=log_path)


def classify_track_url(url: str) -> str | None:
    """Identifies supported single-track YouTube/YouTube Music or Spotify URLs."""
    text = (url or "").strip()
    if not text or any(ch.isspace() for ch in text):
        return None
    try:
        spotify.normalize_track_url(text)
        return "spotify"
    except (AuthenticationError, ValueError):
        pass
    try:
        ytdlp.normalize_youtube_track_url(text)
        return "youtube"
    except ValueError:
        return None


def search_music(query: str, provider: str = "ytmusic") -> list[TrackDict]:
    """
    Main bridge function invoked directly by Rust via PyO3.
    """
    try:
        track_kind = classify_track_url(query)
        if track_kind == "spotify":
            return [spotify.extract_track(query)]
        if track_kind == "youtube":
            return [ytdlp.resolve_track(query)]

        if provider == "spotify":
            return spotify.search(query)
        return ytmusic.search(query)
    except ProviderError:
        raise
    except Exception as exc:
        raise classify_error(f"{provider.capitalize()} search failed", exc) from exc


def resolve_playable(track: TrackDict) -> TrackDict:
    """
    Resolves lazy playback URL for Spotify tracks.
    """
    if track.get("stream_url"):
        return track
    try:
        return spotify.resolve_playable(track)
    except ProviderError:
        raise
    except Exception as exc:
        raise classify_error("Track resolution failed", exc) from exc


def fetch_lyrics(track: TrackDict, is_cancelled: Any = None) -> dict[str, Any] | None:
    """
    Fetches normalized lyrics for the given track dictionary via lyrics providers.
    Invoked directly by Rust via PyO3.
    """
    try:
        return _get_lyrics(track, is_cancelled=is_cancelled)
    except ProviderError:
        raise
    except Exception as exc:
        raise classify_error("Lyrics retrieval failed", exc) from exc


# Maintain get_lyrics as an alias for backwards compatibility
get_lyrics = fetch_lyrics


def resolve_stream(url: str, background: bool = False) -> dict[str, Any]:
    """Resolves a YouTube URL to a direct playable audio stream and headers."""
    try:
        return ytdlp.resolve_stream(url, background=background)
    except (ProviderError, ValueError):
        raise
    except Exception as exc:
        raise classify_error("Stream resolution failed", exc) from exc


def ytdlp_status() -> dict[str, Any]:
    """Returns embedded yt-dlp version and active JS runtime info."""
    return ytdlp.ytdlp_status()


def ytdlp_warmup() -> dict[str, Any]:
    """Pre-initializes yt-dlp imports and interactive extractor state."""
    return ytdlp.ytdlp_warmup()


def self_test(data_dir: str | None = None) -> dict[str, Any]:
    """Runs offline deterministic self-checks for embedded yt-dlp and JS runtime."""
    return ytdlp.run_self_test(data_dir=data_dir)


def check_ytdlp_update(overlay_dir: str, force: bool = False) -> dict[str, Any]:
    """Checks PyPI metadata for a newer yt-dlp wheel (throttled unless forced)."""
    status = ytdlp.ytdlp_status()
    return ytdlp.check_for_update(status["version"], overlay_dir, force=force)


def update_ytdlp(overlay_dir: str, data_dir: str | None = None) -> dict[str, Any]:
    """Downloads, SHA-256 verifies, tests, and installs a yt-dlp overlay wheel."""
    status = ytdlp.ytdlp_status()
    return ytdlp.install_overlay_update(overlay_dir, status["version"], data_dir=data_dir)


def verify_ytdlp_overlay(overlay_dir: str, data_dir: str | None = None) -> dict[str, Any]:
    """Verifies the active overlay on startup and rolls back if it fails."""
    return ytdlp.verify_active_overlay_on_startup(overlay_dir, data_dir=data_dir)


def classify_playlist_url(url: str) -> str | None:
    """Identifies supported YouTube/YouTube Music or Spotify playlist/album URLs."""
    text = (url or "").strip()
    if not text or any(ch.isspace() for ch in text):
        return None
    try:
        spotify.normalize_collection_url(text)
        return "spotify"
    except AuthenticationError:
        return "spotify"
    except ValueError:
        pass
    try:
        ytdlp.normalize_youtube_playlist_url(text)
        return "youtube"
    except ValueError:
        return None


def fetch_playlist(url: str) -> dict[str, Any]:
    """Fetches tracks from a YouTube/YouTube Music or Spotify playlist URL."""
    kind = classify_playlist_url(url)
    if kind is None:
        raise ValueError("Only YouTube/YouTube Music and Spotify playlist links are supported.")
    try:
        if kind == "spotify":
            return spotify.extract_playlist(url)
        return ytdlp.resolve_playlist(url)
    except (ProviderError, ValueError):
        raise
    except Exception as exc:
        raise classify_error("Playlist fetch failed", exc) from exc
