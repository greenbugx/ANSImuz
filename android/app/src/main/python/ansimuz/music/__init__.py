"""Android-facing bridge package for the ANSImuz Python music backend."""

from .bridge import (
    configure_metadata_cache,
    get_album,
    get_artist,
    get_artist_albums,
    get_debug_metrics,
    get_explore,
    get_home,
    get_home_feed,
    get_metadata_cache_stats,
    get_playlist,
    get_resolver_status,
    initialize_backend,
    refresh_youtube_stream,
    resolve_youtube_stream,
    run_self_test,
    search_tracks,
)

__all__ = [
    "configure_metadata_cache",
    "get_album",
    "get_artist",
    "get_artist_albums",
    "get_debug_metrics",
    "get_explore",
    "get_home",
    "get_home_feed",
    "get_metadata_cache_stats",
    "get_playlist",
    "get_resolver_status",
    "initialize_backend",
    "refresh_youtube_stream",
    "resolve_youtube_stream",
    "run_self_test",
    "search_tracks",
]