"""Minimal Android-facing Python bridge for the ANSImuz YouTube resolver.

Reuses the existing ``exceptions`` and ``providers.ytdlp`` modules packaged by
Gradle from the repository's ``backend/`` directory without duplicating
resolver logic or importing desktop-only providers (Spotify, YouTube Music
search, lyrics, or artwork) during this milestone.

All public functions return RFC 8259 JSON strings so no raw Python objects
cross the Chaquopy boundary. Signed stream URLs and HTTP headers are never
logged.
"""

from __future__ import annotations

import importlib.metadata
import json
import os
import platform
import sys
import tempfile
import threading
import time
from pathlib import Path
from typing import Any

_state_lock = threading.Lock()
_initialized = False
_data_dir: str | None = None
_cache_dir: str | None = None
_tmp_dir: str | None = None
_log_path: str | None = None
_qjs_path: str | None = None
_last_self_test_passed: bool = False
_last_self_test_version: str | None = None


def _json_ok(payload: dict[str, Any]) -> str:
    body = {"ok": True, **payload}
    return json.dumps(body, ensure_ascii=False, allow_nan=False)


def _json_error(error_type: str, message: str) -> str:
    return json.dumps(
        {
            "ok": False,
            "errorType": error_type,
            "error": message,
        },
        ensure_ascii=False,
        allow_nan=False,
    )


def _error_type_name(exc: BaseException) -> str:
    return type(exc).__name__


def _ensure_dir(path_str: str, field_name: str) -> Path:
    if not isinstance(path_str, str) or not path_str.strip():
        raise ValueError(f"{field_name} must be a non-empty path string.")
    path = Path(path_str)
    path.mkdir(parents=True, exist_ok=True)
    return path


def _configure_tls_ca_bundle() -> None:
    try:
        import certifi

        ca_path = certifi.where()
        if ca_path and os.path.isfile(ca_path):
            os.environ.setdefault("SSL_CERT_FILE", ca_path)
            os.environ.setdefault("REQUESTS_CA_BUNDLE", ca_path)
    except Exception:
        pass


def _get_ejs_version() -> str:
    try:
        return importlib.metadata.version("yt-dlp-ejs")
    except importlib.metadata.PackageNotFoundError:
        try:
            import yt_dlp_ejs

            return str(getattr(yt_dlp_ejs, "version", "unknown"))
        except Exception:
            return "unknown"


def _inspect_js_runtime(mode: str | None, runtime_path: str | None) -> dict[str, Any]:
    if not mode or mode == "none" or not runtime_path:
        return {
            "mode": mode or "none",
            "engine": None,
            "version": None,
            "path": runtime_path,
            "available": False,
            "supported": False,
        }

    engine: str | None = None
    version: str | None = None
    supported = False
    try:
        from yt_dlp.utils._jsruntime import QuickJsRuntime

        info = QuickJsRuntime(runtime_path).info
        if info is not None:
            engine = info.name
            version = info.version
            supported = bool(info.supported)
    except Exception:
        engine = None
        version = None
        supported = False

    return {
        "mode": mode,
        "engine": engine,
        "version": version,
        "path": runtime_path,
        "available": engine is not None and os.path.isfile(runtime_path) and os.access(runtime_path, os.X_OK),
        "supported": supported,
    }


def _build_status_payload() -> dict[str, Any]:
    from providers.ytdlp import resolver

    st = resolver.ytdlp_status()
    rt = _inspect_js_runtime(st.get("js_runtime"), st.get("js_runtime_path"))
    with _state_lock:
        initialized = _initialized
        self_test_passed = _last_self_test_passed and _last_self_test_version == rt["version"]

    return {
        "initialized": initialized,
        "pythonVersion": platform.python_version(),
        "sysPlatform": sys.platform,
        "machine": platform.machine(),
        "ytdlpVersion": st.get("version"),
        "ytdlpBundleAge": st.get("bundle_age"),
        "ejsVersion": _get_ejs_version(),
        "jsRuntime": rt["mode"],
        "jsRuntimeEngine": rt["engine"],
        "jsRuntimeVersion": rt["version"],
        "jsRuntimePath": rt["path"],
        "jsRuntimeAvailable": rt["available"],
        "jsRuntimeSupported": rt["supported"],
        "selfTestPassed": self_test_passed,
    }


def initialize_backend(
    cache_dir: str,
    data_dir: str,
    tmp_dir: str,
    log_path: str,
    qjs_path: str | None = None,
) -> str:
    """Initializes app-owned Android directories and configures providers.ytdlp."""
    global _initialized, _data_dir, _cache_dir, _tmp_dir, _log_path, _qjs_path
    global _last_self_test_passed, _last_self_test_version
    try:
        cache_path = _ensure_dir(cache_dir, "cache_dir")
        data_path = _ensure_dir(data_dir, "data_dir")
        tmp_path = _ensure_dir(tmp_dir, "tmp_dir")
        if not isinstance(log_path, str) or not log_path.strip():
            raise ValueError("log_path must be a non-empty path string.")
        log_file = Path(log_path)
        log_file.parent.mkdir(parents=True, exist_ok=True)

        normalized_qjs = qjs_path.strip() if isinstance(qjs_path, str) and qjs_path.strip() else None

        # Ensure yt-dlp and tempfile never attempt to write outside app-private storage.
        os.environ["ANSIMUZ_DATA_DIR"] = str(data_path)
        os.environ["XDG_CACHE_HOME"] = str(cache_path)
        os.environ["HOME"] = str(data_path)
        os.environ["TMPDIR"] = str(tmp_path)
        tempfile.tempdir = str(tmp_path)
        _configure_tls_ca_bundle()

        from providers.ytdlp import options, resolver

        options.apply_hermetic_globals()
        resolver.configure(
            cache_dir=str(cache_path),
            data_dir=str(data_path),
            log_path=str(log_file),
            qjs_path=normalized_qjs,
        )

        from .cache import metadata_cache

        metadata_cache.configure_disk_dir(data_path / "metadata_cache")

        with _state_lock:
            changed = (
                _cache_dir != str(cache_path)
                or _data_dir != str(data_path)
                or _tmp_dir != str(tmp_path)
                or _log_path != str(log_file)
                or _qjs_path != normalized_qjs
            )
            _cache_dir = str(cache_path)
            _data_dir = str(data_path)
            _tmp_dir = str(tmp_path)
            _log_path = str(log_file)
            _qjs_path = normalized_qjs
            _initialized = True
            if changed:
                _last_self_test_passed = False
                _last_self_test_version = None

        return _json_ok(_build_status_payload())
    except Exception as exc:
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def get_resolver_status() -> str:
    """Returns embedded yt-dlp, yt-dlp-ejs, and JS runtime status as JSON."""
    try:
        return _json_ok(_build_status_payload())
    except Exception as exc:
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def run_self_test() -> str:
    """Runs the existing offline yt-dlp + yt-dlp-ejs solver fixture."""
    global _last_self_test_passed, _last_self_test_version
    try:
        with _state_lock:
            if not _initialized:
                return _json_error("BackendNotInitialized", "Call initialize_backend() before run_self_test().")
            data_dir = _data_dir

        from providers.ytdlp import self_test as ytdlp_self_test

        started = time.monotonic()
        report = ytdlp_self_test.run_self_test(data_dir=data_dir)
        elapsed_ms = int((time.monotonic() - started) * 1000)

        rt = _inspect_js_runtime(report.get("js_runtime"), report.get("js_runtime_path"))
        passed = report.get("solver_output") == "abc123_ok"
        with _state_lock:
            _last_self_test_passed = passed
            _last_self_test_version = rt["version"] if passed else None

        return _json_ok(
            {
                "ytdlpVersion": report.get("ytdlp_version"),
                "ejsVersion": report.get("ejs_version"),
                "jsRuntime": report.get("js_runtime"),
                "jsRuntimeEngine": rt["engine"],
                "jsRuntimeVersion": rt["version"],
                "jsRuntimePath": report.get("js_runtime_path"),
                "solverOutput": report.get("solver_output"),
                "ytdlpBinaryNeeded": bool(report.get("ytdlp_binary_needed", False)),
                "elapsedMs": elapsed_ms,
            }
        )
    except Exception as exc:
        with _state_lock:
            _last_self_test_passed = False
            _last_self_test_version = None
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def resolve_youtube_stream(
    url: str,
    background: bool = False,
    quality_tier: str = "standard",
    force_refresh: bool = False,
) -> str:
    """Resolves a YouTube URL to a direct playable audio stream and HTTP headers."""
    try:
        with _state_lock:
            if not _initialized:
                return _json_error(
                    "BackendNotInitialized",
                    "Call initialize_backend() before resolve_youtube_stream().",
                )

        if not isinstance(url, str) or not url.strip():
            return _json_error("ValueError", "URL must be a non-empty string.")
        if type(background) is not bool:
            return _json_error("ValueError", "background must be a boolean.")
        if not isinstance(quality_tier, str) or quality_tier.strip().lower() not in ("standard", "data_saver"):
            return _json_error("ValueError", "quality_tier must be 'standard' or 'data_saver'.")
        if type(force_refresh) is not bool:
            return _json_error("ValueError", "force_refresh must be a boolean.")

        from exceptions import ProviderError, classify_error
        from providers.ytdlp import resolver

        started = time.monotonic()
        try:
            stream = resolver.resolve_stream(
                url,
                background=background,
                quality_tier=quality_tier.strip().lower(),
                force_refresh=force_refresh,
            )
        except (ProviderError, ValueError):
            raise
        except Exception as exc:
            raise classify_error("Stream resolution failed", exc) from exc
        elapsed_ms = int((time.monotonic() - started) * 1000)

        return _json_ok(
            {
                "url": stream.get("url"),
                "headers": dict(stream.get("headers") or {}),
                "expires_at": stream.get("expires_at"),
                "ext": stream.get("ext"),
                "acodec": stream.get("acodec"),
                "abr": stream.get("abr"),
                "duration_s": stream.get("duration_s"),
                "video_id": stream.get("video_id"),
                "title": stream.get("title"),
                "ytdlp_version": stream.get("ytdlp_version"),
                "js_runtime": stream.get("js_runtime"),
                "elapsedMs": elapsed_ms,
            }
        )
    except Exception as exc:
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def refresh_youtube_stream(
    url: str,
    background: bool = False,
    quality_tier: str = "standard",
) -> str:
    """Invalidates cached URL and resolves a verified fresh stream for mid-track recovery."""
    return resolve_youtube_stream(
        url=url,
        background=background,
        quality_tier=quality_tier,
        force_refresh=True,
    )


def search_tracks(query: str, provider: str = "ytmusic", limit: int = 20) -> str:
    """Searches music tracks lazily through Android-compatible providers."""
    try:
        from . import search as search_adapter

        payload = search_adapter.execute_search(query=query, provider=provider, limit=limit)
        return _json_ok(payload)
    except Exception as exc:
        from . import search as search_adapter

        return _json_error(
            _error_type_name(exc),
            search_adapter._sanitize_error_message(str(exc) or _error_type_name(exc)),
        )


def configure_metadata_cache(cache_dir: str) -> str:
    """Configures the persistent JSON metadata cache directory (app-private)."""
    try:
        path = _ensure_dir(cache_dir, "cache_dir")
        from .cache import metadata_cache

        metadata_cache.configure_disk_dir(path)
        return _json_ok({"metadataCacheDir": str(path), "stats": metadata_cache.stats()})
    except Exception as exc:
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def get_metadata_cache_stats() -> str:
    """Returns lightweight cache and rate-limit cooldown diagnostics."""
    try:
        from .cache import metadata_cache

        return _json_ok({"stats": metadata_cache.stats()})
    except Exception as exc:
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def get_debug_metrics() -> str:
    """Returns redacted metadata and stream diagnostics without exposing URLs or headers."""
    try:
        from providers.ytdlp import resolver
        from .cache import metadata_cache

        return _json_ok(
            {
                "metadata": metadata_cache.stats(),
                "stream": resolver.stream_diagnostics(),
            }
        )
    except Exception as exc:
        return _json_error(_error_type_name(exc), str(exc) or _error_type_name(exc))


def get_artist(artist_id: str, force_refresh: bool = False) -> str:
    """Retrieves normalized YouTube Music artist details and top releases."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(catalog_adapter.execute_get_artist(artist_id, force_refresh=force_refresh))
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )


def get_artist_albums(
    artist_id: str,
    limit: int = 20,
    browse_id: str | None = None,
    params: str | None = None,
    section: str = "albums",
    force_refresh: bool = False,
) -> str:
    """Retrieves normalized albums or singles for a YouTube Music artist."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(
            catalog_adapter.execute_get_artist_albums(
                artist_id=artist_id,
                limit=limit,
                browse_id=browse_id,
                params=params,
                section=section,
                force_refresh=force_refresh,
            )
        )
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )


def get_album(album_id: str, force_refresh: bool = False) -> str:
    """Retrieves normalized YouTube Music album details and track listing."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(catalog_adapter.execute_get_album(album_id, force_refresh=force_refresh))
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )


def get_playlist(
    playlist_id: str,
    limit: int = 100,
    offset: int = 0,
    force_refresh: bool = False,
) -> str:
    """Retrieves a bounded page of normalized YouTube Music playlist tracks."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(
            catalog_adapter.execute_get_playlist(
                playlist_id=playlist_id,
                limit=limit,
                offset=offset,
                force_refresh=force_refresh,
            )
        )
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )


def get_home(limit: int = 8, force_refresh: bool = False) -> str:
    """Retrieves cached YouTube Music home shelves independently of Explore."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(catalog_adapter.execute_get_home(limit=limit, force_refresh=force_refresh))
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )


def get_explore(force_refresh: bool = False) -> str:
    """Retrieves cached YouTube Music explore sections independently of Home."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(catalog_adapter.execute_get_explore(force_refresh=force_refresh))
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )


def get_home_feed(limit: int = 8, force_refresh: bool = False) -> str:
    """Retrieves real YouTube Music home and explore sections (excluding music videos)."""
    try:
        from . import catalog as catalog_adapter

        return _json_ok(catalog_adapter.execute_get_home_feed(limit=limit, force_refresh=force_refresh))
    except Exception as exc:
        from . import catalog as catalog_adapter

        return _json_error(
            _error_type_name(exc),
            catalog_adapter.sanitize_catalog_error(str(exc) or _error_type_name(exc)),
        )
