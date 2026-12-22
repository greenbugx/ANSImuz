"""Android-compatible YouTube Music catalog adapter for ``ansimuz.music``.

Reuses ``ytmusicapi==1.12.4`` directly via the shared lazy client in
``ansimuz.music.search`` without importing ``artwork.thumbnails``, ``pillow``,
``spotify_scraper``, or ``yt_dlp``.

Pagination note:
``ytmusicapi==1.12.4`` returns the complete playlist track list when called
with ``limit=None`` (verified live on a 166-track public playlist).
``execute_get_playlist()`` therefore fetches the playlist once, deduplicates
rows strictly by ``setVideoId`` when present (preserving legitimate duplicate
songs and unavailable tracks), strips volatile tokens via ``cache.py``, caches
the normalized list, and slices pages locally by ``offset`` + ``limit``.
"""

from __future__ import annotations

import time
from typing import Any

from .cache import (
    MAX_CACHED_PLAYLIST_TRACKS,
    TTL_ALBUM_SECONDS,
    TTL_ARTIST_SECONDS,
    TTL_EXPLORE_SECONDS,
    TTL_HOME_SECONDS,
    TTL_PLAYLIST_SECONDS,
    TTL_RELEASES_SECONDS,
    metadata_cache,
)
from .search import (
    _ensure_tls_ca_bundle,
    _get_ytmusic,
    _is_transient_transport_error,
    _parse_duration_ms,
    _pick_best_thumbnail,
    _release_ytmusic,
    _sanitize_error_message,
)

MAX_ID_LENGTH = 200
MAX_PARAMS_LENGTH = 512
DEFAULT_ALBUMS_LIMIT = 20
MAX_ALBUMS_LIMIT = 100
DEFAULT_PLAYLIST_PAGE_LIMIT = 100
MAX_PLAYLIST_PAGE_LIMIT = 200
ALLOWED_RELEASE_SECTIONS = ("albums", "singles")


class InvalidCatalogIdError(ValueError):
    """Raised when a catalog identifier or continuation parameter is malformed."""


class CatalogUnavailableError(LookupError):
    """Raised when the requested artist, album, or playlist is unavailable."""


def _validate_catalog_id(value: Any, field_name: str) -> str:
    if not isinstance(value, str):
        raise InvalidCatalogIdError(f"{field_name} must be a string.")
    cleaned = value.strip()
    if not cleaned:
        raise InvalidCatalogIdError(f"{field_name} must not be empty.")
    if len(cleaned) > MAX_ID_LENGTH:
        raise InvalidCatalogIdError(f"{field_name} exceeds maximum length of {MAX_ID_LENGTH}.")
    if any(ord(ch) <= 0x20 or ord(ch) == 0x7F or ch in "/\\?#" for ch in cleaned):
        raise InvalidCatalogIdError(f"{field_name} contains invalid characters.")
    return cleaned


def _validate_optional_params(value: Any) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise InvalidCatalogIdError("params must be a string.")
    cleaned = value.strip()
    if not cleaned:
        return None
    if len(cleaned) > MAX_PARAMS_LENGTH:
        raise InvalidCatalogIdError(f"params exceeds maximum length of {MAX_PARAMS_LENGTH}.")
    if any(ord(ch) <= 0x20 or ord(ch) == 0x7F for ch in cleaned):
        raise InvalidCatalogIdError("params contains invalid characters.")
    return cleaned


def _validate_int_range(value: Any, field_name: str, min_val: int, max_val: int) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{field_name} must be an integer.")
    if value < min_val or value > max_val:
        raise ValueError(f"{field_name} must be between {min_val} and {max_val}.")
    return value


def _extract_str(value: Any) -> str | None:
    if isinstance(value, str):
        cleaned = value.strip()
        return cleaned if cleaned else None
    return None


def _extract_artists(item: dict[str, Any]) -> list[dict[str, str | None]]:
    raw = item.get("artists")
    if not isinstance(raw, list):
        return []
    result: list[dict[str, str | None]] = []
    for entry in raw:
        if isinstance(entry, dict):
            name = _extract_str(entry.get("name"))
            if name:
                result.append({"name": name, "id": _extract_str(entry.get("id"))})
        elif isinstance(entry, str) and entry.strip():
            result.append({"name": entry.strip(), "id": None})
    return result


def _extract_album_summary(item: dict[str, Any], default_id: str | None = None) -> dict[str, Any] | None:
    if not isinstance(item, dict):
        return None
    title = _extract_str(item.get("title"))
    if not title:
        return None
    browse_id = _extract_str(item.get("browseId")) or default_id
    year = _extract_str(item.get("year"))
    if year is None and isinstance(item.get("year"), int):
        year = str(item["year"])
    return {
        "provider": "ytmusic",
        "albumId": browse_id,
        "title": title,
        "type": _extract_str(item.get("type")),
        "year": year,
        "artists": _extract_artists(item),
        "artworkUrl": _pick_best_thumbnail(item),
        "audioPlaylistId": _extract_str(item.get("audioPlaylistId")),
        "sourceUrl": f"https://music.youtube.com/browse/{browse_id}" if browse_id else None,
    }


def _normalize_catalog_track(
    item: Any,
    position: int,
    fallback_album: str | None = None,
    fallback_album_id: str | None = None,
    fallback_artwork_url: str | None = None,
) -> dict[str, Any] | None:
    if not isinstance(item, dict):
        return None
    title = _extract_str(item.get("title"))
    if not title:
        return None

    video_id = _extract_str(item.get("videoId"))
    raw_available = item.get("isAvailable")
    explicitly_unavailable = raw_available is False
    is_playable = bool(video_id) and not explicitly_unavailable

    album_name: str | None = None
    album_id: str | None = None
    album_val = item.get("album")
    if isinstance(album_val, dict):
        album_name = _extract_str(album_val.get("name"))
        album_id = _extract_str(album_val.get("id"))
    elif isinstance(album_val, str):
        album_name = _extract_str(album_val)
    if album_name is None:
        album_name = fallback_album
    if album_id is None:
        album_id = fallback_album_id

    track_number_raw = item.get("trackNumber")
    track_number = (
        track_number_raw
        if isinstance(track_number_raw, int) and not isinstance(track_number_raw, bool) and track_number_raw > 0
        else None
    )

    unavailable_reason: str | None = None
    if explicitly_unavailable:
        unavailable_reason = "Track is marked unavailable by YouTube Music."
    elif not video_id:
        unavailable_reason = "Track has no playable videoId."

    return {
        "provider": "ytmusic",
        "providerId": video_id,
        "setVideoId": _extract_str(item.get("setVideoId")),
        "title": title,
        "artists": _extract_artists(item),
        "album": album_name,
        "albumId": album_id,
        "durationMs": _parse_duration_ms(item),
        "artworkUrl": _pick_best_thumbnail(item) or fallback_artwork_url,
        "sourceUrl": f"https://www.youtube.com/watch?v={video_id}" if video_id else None,
        "position": position,
        "trackNumber": track_number,
        "playability": "PLAYABLE" if is_playable else "METADATA_ONLY",
        "unavailableReason": unavailable_reason,
    }


def _normalize_artist_response(requested_id: str, raw: dict[str, Any]) -> dict[str, Any]:
    name = _extract_str(raw.get("name"))
    if not name:
        raise CatalogUnavailableError("Artist metadata is missing or unavailable.")

    songs_section = raw.get("songs") if isinstance(raw.get("songs"), dict) else {}
    top_tracks: list[dict[str, Any]] = []
    for idx, item in enumerate(songs_section.get("results") or []):
        track = _normalize_catalog_track(item, position=idx)
        if track is not None:
            top_tracks.append(track)

    albums_section = raw.get("albums") if isinstance(raw.get("albums"), dict) else {}
    albums: list[dict[str, Any]] = []
    for item in albums_section.get("results") or []:
        summary = _extract_album_summary(item)
        if summary is not None:
            albums.append(summary)

    singles_section = raw.get("singles") if isinstance(raw.get("singles"), dict) else {}
    singles: list[dict[str, Any]] = []
    for item in singles_section.get("results") or []:
        summary = _extract_album_summary(item)
        if summary is not None:
            singles.append(summary)

    return {
        "provider": "ytmusic",
        "artistId": requested_id,
        "name": name,
        "description": _extract_str(raw.get("description")),
        "subscribers": _extract_str(raw.get("subscribers")),
        "monthlyListeners": _extract_str(raw.get("monthlyListeners")),
        "views": _extract_str(raw.get("views")),
        "artworkUrl": _pick_best_thumbnail(raw, prefer_square=False),
        "sourceUrl": f"https://music.youtube.com/channel/{requested_id}",
        "topTracks": top_tracks,
        "songsPlaylistId": _extract_str(songs_section.get("browseId")),
        "albums": albums,
        "albumsBrowseId": _extract_str(albums_section.get("browseId")),
        "albumsParams": _extract_str(albums_section.get("params")),
        "singles": singles,
        "singlesBrowseId": _extract_str(singles_section.get("browseId")),
        "singlesParams": _extract_str(singles_section.get("params")),
    }


def _call_ytmusic(context: str, fn: Any, endpoint: str = "ytmusic.catalog") -> Any:
    from exceptions import ProviderError, classify_error

    for attempt in range(2):
        yt = None
        try:
            with metadata_cache.metadata_slot(endpoint):
                yt = _get_ytmusic()
                result = fn(yt)
            metadata_cache.cooldown.record_success()
            return result
        except (CatalogUnavailableError, InvalidCatalogIdError):
            raise
        except ProviderError as exc:
            if attempt == 0 and _is_transient_transport_error(exc):
                metadata_cache.record_transport_retry()
                time.sleep(0.25)
                continue
            raise
        except Exception as exc:
            msg = str(exc).lower()
            if any(tok in msg for tok in ("404", "not found", "unable to find", "does not exist", "private")):
                raise CatalogUnavailableError(f"{context}: resource unavailable.") from exc
            classified = classify_error(context, exc)
            if attempt == 0 and _is_transient_transport_error(classified):
                metadata_cache.record_transport_retry()
                time.sleep(0.25)
                continue
            raise classified from exc
        finally:
            if yt is not None:
                _release_ytmusic(yt)


def _attach_cache_meta(payload: dict[str, Any], cached: Any, elapsed_ms: int) -> dict[str, Any]:
    out = dict(payload)
    out["elapsedMs"] = elapsed_ms
    out["cacheStatus"] = cached.cache_status
    out["isStale"] = cached.is_stale
    out["fetchedAtEpochSeconds"] = cached.fetched_at_epoch
    if cached.cooldown_remaining_s > 0.0:
        out["cooldownRemainingSeconds"] = cached.cooldown_remaining_s
    return out


def execute_get_artist(artist_id: Any, force_refresh: bool = False) -> dict[str, Any]:
    clean_id = _validate_catalog_id(artist_id, "artistId")
    _ensure_tls_ca_bundle()

    started = time.monotonic()

    def _fetch() -> dict[str, Any]:
        raw = _call_ytmusic("YouTube Music artist fetch failed", lambda yt: yt.get_artist(clean_id), endpoint="ytmusic.artist")
        if not isinstance(raw, dict):
            from exceptions import ProviderError

            raise ProviderError("Malformed artist response from YouTube Music.")
        norm_start = time.monotonic()
        artist = _normalize_artist_response(clean_id, raw)
        norm_ms = int((time.monotonic() - norm_start) * 1000)
        return {
            "provider": "ytmusic",
            "artist": artist,
            "normalizationMs": norm_ms,
        }

    cached = metadata_cache.get_or_fetch(
        key=f"ytmusic:artist:{clean_id}",
        ttl_seconds=TTL_ARTIST_SECONDS,
        fetcher=_fetch,
        force_refresh=bool(force_refresh),
        persist_to_disk=False,
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)
    return _attach_cache_meta(cached.data, cached, elapsed_ms)


def execute_get_artist_albums(
    artist_id: Any,
    limit: Any = DEFAULT_ALBUMS_LIMIT,
    browse_id: Any = None,
    params: Any = None,
    section: Any = "albums",
    force_refresh: bool = False,
) -> dict[str, Any]:
    clean_artist_id = _validate_catalog_id(artist_id, "artistId")
    clean_limit = _validate_int_range(limit, "limit", 1, MAX_ALBUMS_LIMIT)
    clean_browse_id = _validate_catalog_id(browse_id, "browseId") if browse_id is not None and str(browse_id).strip() else None
    clean_params = _validate_optional_params(params)

    section_name = str(section or "albums").strip().lower()
    if section_name not in ALLOWED_RELEASE_SECTIONS:
        raise ValueError(f"section must be one of {ALLOWED_RELEASE_SECTIONS}.")

    _ensure_tls_ca_bundle()
    started = time.monotonic()
    cache_key = f"ytmusic:releases:{clean_artist_id}:{section_name}:{clean_limit}:{clean_browse_id or ''}:{clean_params or ''}"

    def _fetch() -> dict[str, Any]:
        raw_items: Any
        if clean_browse_id and clean_params:
            raw_items = _call_ytmusic(
                "YouTube Music artist albums fetch failed",
                lambda yt: yt.get_artist_albums(channelId=clean_browse_id, params=clean_params, limit=clean_limit),
                endpoint="ytmusic.artist_releases",
            )
        else:
            artist_raw = _call_ytmusic(
                "YouTube Music artist fetch failed",
                lambda yt: yt.get_artist(clean_artist_id),
                endpoint="ytmusic.artist",
            )
            if not isinstance(artist_raw, dict):
                from exceptions import ProviderError

                raise ProviderError("Malformed artist response from YouTube Music.")
            section_obj = artist_raw.get(section_name) if isinstance(artist_raw.get(section_name), dict) else {}
            resolved_browse_id = _extract_str(section_obj.get("browseId"))
            resolved_params = _extract_str(section_obj.get("params"))
            if resolved_browse_id and resolved_params:
                raw_items = _call_ytmusic(
                    "YouTube Music artist albums fetch failed",
                    lambda yt: yt.get_artist_albums(
                        channelId=resolved_browse_id,
                        params=resolved_params,
                        limit=clean_limit,
                    ),
                    endpoint="ytmusic.artist_releases",
                )
            else:
                raw_items = list(section_obj.get("results") or [])[:clean_limit]

        if not isinstance(raw_items, list):
            from exceptions import ProviderError

            raise ProviderError("Malformed artist albums response from YouTube Music.")

        norm_start = time.monotonic()
        items: list[dict[str, Any]] = []
        for entry in raw_items[:clean_limit]:
            summary = _extract_album_summary(entry)
            if summary is not None:
                items.append(summary)
        norm_ms = int((time.monotonic() - norm_start) * 1000)
        return {
            "provider": "ytmusic",
            "artistId": clean_artist_id,
            "section": section_name,
            "items": items,
            "itemCount": len(items),
            "normalizationMs": norm_ms,
        }

    cached = metadata_cache.get_or_fetch(
        key=cache_key,
        ttl_seconds=TTL_RELEASES_SECONDS,
        fetcher=_fetch,
        force_refresh=bool(force_refresh),
        persist_to_disk=False,
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)
    return _attach_cache_meta(cached.data, cached, elapsed_ms)


def execute_get_album(album_id: Any, force_refresh: bool = False) -> dict[str, Any]:
    clean_id = _validate_catalog_id(album_id, "albumId")
    _ensure_tls_ca_bundle()

    started = time.monotonic()

    def _fetch() -> dict[str, Any]:
        raw = _call_ytmusic("YouTube Music album fetch failed", lambda yt: yt.get_album(clean_id), endpoint="ytmusic.album")
        if not isinstance(raw, dict):
            from exceptions import ProviderError

            raise ProviderError("Malformed album response from YouTube Music.")

        norm_start = time.monotonic()
        title = _extract_str(raw.get("title"))
        if not title:
            raise CatalogUnavailableError("Album metadata is missing or unavailable.")

        year = _extract_str(raw.get("year"))
        if year is None and isinstance(raw.get("year"), int):
            year = str(raw["year"])

        raw_tracks = raw.get("tracks")
        if raw_tracks is not None and not isinstance(raw_tracks, list):
            from exceptions import ProviderError

            raise ProviderError("Malformed album tracks response from YouTube Music.")

        album_artwork_url = _pick_best_thumbnail(raw)
        tracks: list[dict[str, Any]] = []
        for idx, item in enumerate(raw_tracks or []):
            track = _normalize_catalog_track(
                item,
                position=idx,
                fallback_album=title,
                fallback_album_id=clean_id,
                fallback_artwork_url=album_artwork_url,
            )
            if track is not None:
                tracks.append(track)

        duration_s = raw.get("duration_seconds")
        total_duration_ms = (
            int(duration_s * 1000)
            if isinstance(duration_s, (int, float)) and not isinstance(duration_s, bool) and duration_s > 0
            else None
        )
        track_count_raw = raw.get("trackCount")
        track_count = (
            track_count_raw
            if isinstance(track_count_raw, int) and not isinstance(track_count_raw, bool) and track_count_raw >= 0
            else len(tracks)
        )
        norm_ms = int((time.monotonic() - norm_start) * 1000)
        return {
            "provider": "ytmusic",
            "album": {
                "provider": "ytmusic",
                "albumId": clean_id,
                "title": title,
                "type": _extract_str(raw.get("type")),
                "description": _extract_str(raw.get("description")),
                "year": year,
                "artists": _extract_artists(raw),
                "artworkUrl": album_artwork_url,
                "audioPlaylistId": _extract_str(raw.get("audioPlaylistId")),
                "trackCount": track_count,
                "durationMs": total_duration_ms,
                "sourceUrl": f"https://music.youtube.com/browse/{clean_id}",
                "tracks": tracks,
            },
            "normalizationMs": norm_ms,
        }

    cached = metadata_cache.get_or_fetch(
        key=f"ytmusic:album:{clean_id}",
        ttl_seconds=TTL_ALBUM_SECONDS,
        fetcher=_fetch,
        force_refresh=bool(force_refresh),
        persist_to_disk=False,
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)
    return _attach_cache_meta(cached.data, cached, elapsed_ms)


def _extract_playlist_owner(raw: dict[str, Any]) -> str | None:
    author = raw.get("author")
    if isinstance(author, dict):
        return _extract_str(author.get("name"))
    if isinstance(author, str):
        return _extract_str(author)
    collaborators = raw.get("collaborators")
    if isinstance(collaborators, dict):
        return _extract_str(collaborators.get("text"))
    return None


def _fetch_full_playlist_normalized(clean_id: str) -> dict[str, Any]:
    raw = _call_ytmusic(
        "YouTube Music playlist fetch failed",
        lambda yt: yt.get_playlist(clean_id, limit=None, related=False, suggestions_limit=0),
        endpoint="ytmusic.playlist",
    )
    if not isinstance(raw, dict):
        from exceptions import ProviderError

        raise ProviderError("Malformed playlist response from YouTube Music.")

    norm_start = time.monotonic()
    title = _extract_str(raw.get("title"))
    if not title:
        raise CatalogUnavailableError("Playlist metadata is missing or unavailable.")

    raw_tracks = raw.get("tracks")
    if raw_tracks is not None and not isinstance(raw_tracks, list):
        from exceptions import ProviderError

        raise ProviderError("Malformed playlist tracks response from YouTube Music.")

    # Deduplicate rows strictly by setVideoId when present so legitimate
    # duplicate songs and unavailable tracks in a playlist remain preserved.
    deduped_tracks: list[dict[str, Any]] = []
    seen_set_video_ids: set[str] = set()
    for item in raw_tracks or []:
        if isinstance(item, dict):
            set_vid = _extract_str(item.get("setVideoId"))
            if set_vid:
                if set_vid in seen_set_video_ids:
                    continue
                seen_set_video_ids.add(set_vid)
        track = _normalize_catalog_track(item, position=len(deduped_tracks))
        if track is not None:
            deduped_tracks.append(track)
            if len(deduped_tracks) >= MAX_CACHED_PLAYLIST_TRACKS:
                break

    track_count_raw = raw.get("trackCount")
    total_reported = (
        track_count_raw
        if isinstance(track_count_raw, int) and not isinstance(track_count_raw, bool) and track_count_raw >= 0
        else None
    )
    duration_s = raw.get("duration_seconds")
    total_duration_ms = (
        int(duration_s * 1000)
        if isinstance(duration_s, (int, float)) and not isinstance(duration_s, bool) and duration_s > 0
        else None
    )
    resolved_id = _extract_str(raw.get("id")) or clean_id
    norm_ms = int((time.monotonic() - norm_start) * 1000)
    return {
        "provider": "ytmusic",
        "playlistId": resolved_id,
        "title": title,
        "owner": _extract_playlist_owner(raw),
        "description": _extract_str(raw.get("description")),
        "privacy": _extract_str(raw.get("privacy")),
        "artworkUrl": _pick_best_thumbnail(raw),
        "reportedTrackCount": total_reported if total_reported is not None else len(deduped_tracks),
        "durationMs": total_duration_ms,
        "sourceUrl": f"https://music.youtube.com/playlist?list={resolved_id.removeprefix('VL')}",
        "allTracks": deduped_tracks,
        "normalizationMs": norm_ms,
    }


def execute_get_playlist(
    playlist_id: Any,
    limit: Any = DEFAULT_PLAYLIST_PAGE_LIMIT,
    offset: Any = 0,
    force_refresh: bool = False,
) -> dict[str, Any]:
    clean_id = _validate_catalog_id(playlist_id, "playlistId")
    clean_limit = _validate_int_range(limit, "limit", 1, MAX_PLAYLIST_PAGE_LIMIT)
    clean_offset = _validate_int_range(offset, "offset", 0, 50_000)
    _ensure_tls_ca_bundle()

    started = time.monotonic()
    canonical_id = clean_id.removeprefix("VL")
    cached = metadata_cache.get_or_fetch(
        key=f"ytmusic:playlist:{canonical_id}",
        ttl_seconds=TTL_PLAYLIST_SECONDS,
        fetcher=lambda: _fetch_full_playlist_normalized(clean_id),
        force_refresh=bool(force_refresh),
        persist_to_disk=False,
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)

    full = cached.data
    all_tracks = full.get("allTracks") or []
    page_slice = all_tracks[clean_offset : clean_offset + clean_limit]
    has_more = (clean_offset + len(page_slice)) < len(all_tracks)
    next_offset = (clean_offset + len(page_slice)) if has_more else None
    total_count = full.get("reportedTrackCount", len(all_tracks))

    payload = {
        "provider": "ytmusic",
        "playlist": {
            "provider": "ytmusic",
            "playlistId": full["playlistId"],
            "title": full["title"],
            "owner": full.get("owner"),
            "description": full.get("description"),
            "privacy": full.get("privacy"),
            "artworkUrl": full.get("artworkUrl"),
            "trackCount": total_count,
            "durationMs": full.get("durationMs"),
            "sourceUrl": full["sourceUrl"],
            "offset": clean_offset,
            "pageLimit": clean_limit,
            "hasMore": has_more,
            "nextOffset": next_offset,
            "tracks": page_slice,
        },
        "normalizationMs": full.get("normalizationMs", 0),
    }
    return _attach_cache_meta(payload, cached, elapsed_ms)


def _normalize_home_item(item: Any) -> dict[str, Any] | None:
    if not isinstance(item, dict):
        return None
    title = _extract_str(item.get("title"))
    if not title:
        return None

    artists = _extract_artists(item)
    artist_names = ", ".join(a["name"] for a in artists if a.get("name"))
    artwork_url = _pick_best_thumbnail(item)
    video_id = _extract_str(item.get("videoId"))
    browse_id = _extract_str(item.get("browseId"))
    playlist_id = _extract_str(item.get("playlistId"))

    # Playable track (exclude podcast episodes that carry browseId without song intent).
    if video_id and not item.get("podcast"):
        duration_ms = _parse_duration_ms(item)
        views = _extract_str(item.get("views"))
        subtitle = artist_names or (f"{views} views" if views else "")
        return {
            "kind": "song",
            "id": video_id,
            "title": title,
            "subtitle": subtitle,
            "artists": artists,
            "artworkUrl": artwork_url,
            "sourceUrl": f"https://www.youtube.com/watch?v={video_id}",
            "durationMs": duration_ms,
        }

    # Album / single release.
    if browse_id and browse_id.startswith("MPRE"):
        item_type = _extract_str(item.get("type")) or "Album"
        subtitle = f"{item_type} · {artist_names}" if artist_names else item_type
        return {
            "kind": "album",
            "id": browse_id,
            "title": title,
            "subtitle": subtitle,
            "artists": artists,
            "artworkUrl": artwork_url,
            "sourceUrl": f"https://music.youtube.com/browse/{browse_id}",
            "durationMs": None,
        }

    # Playlist shelf item.
    if playlist_id:
        desc = _extract_str(item.get("description"))
        subtitle = desc or artist_names or "Playlist"
        return {
            "kind": "playlist",
            "id": playlist_id,
            "title": title,
            "subtitle": subtitle,
            "artists": artists,
            "artworkUrl": artwork_url,
            "sourceUrl": f"https://music.youtube.com/playlist?list={playlist_id.removeprefix('VL')}",
            "durationMs": None,
        }

    return None


def _is_ignored_home_shelf(title: str) -> bool:
    lower = title.lower()
    return "video" in lower or "podcast" in lower or "episode" in lower


def _build_home_sections(home_shelves: list[Any]) -> list[dict[str, Any]]:
    sections: list[dict[str, Any]] = []
    seen_titles: set[str] = set()
    first_song_shelf_used = False

    def append_section(title: str, layout: str, raw_items: list[Any], max_items: int = 12) -> None:
        key = title.strip().lower()
        if not title.strip() or key in seen_titles or _is_ignored_home_shelf(title):
            return
        normalized: list[dict[str, Any]] = []
        seen_ids: set[str] = set()
        for entry in raw_items:
            norm = _normalize_home_item(entry)
            if norm is None or norm["id"] in seen_ids:
                continue
            seen_ids.add(norm["id"])
            normalized.append(norm)
            if len(normalized) >= max_items:
                break
        if normalized:
            seen_titles.add(key)
            sections.append({"title": title.strip(), "layout": layout, "items": normalized})

    song_shelves: list[tuple[str, list[Any]]] = []
    playlist_shelves: list[tuple[str, list[Any]]] = []
    for shelf in home_shelves:
        if not isinstance(shelf, dict):
            continue
        title = _extract_str(shelf.get("title"))
        contents = shelf.get("contents")
        if not title or not isinstance(contents, list) or not contents or _is_ignored_home_shelf(title):
            continue
        has_songs = any(isinstance(i, dict) and i.get("videoId") and not i.get("podcast") for i in contents)
        has_albums = any(
            isinstance(i, dict) and isinstance(i.get("browseId"), str) and i["browseId"].startswith("MPRE")
            for i in contents
        )
        if has_songs and not has_albums:
            song_shelves.append((title, contents))
        else:
            playlist_shelves.append((title, contents))

    for title, contents in song_shelves:
        if not first_song_shelf_used:
            first_song_shelf_used = True
            append_section("Quick picks", "song_list", contents, max_items=12)
        else:
            append_section(title, "song_row", contents, max_items=12)

    for title, contents in playlist_shelves:
        append_section(title, "playlist_row", contents, max_items=10)

    return sections


def _build_explore_sections(explore_data: dict[str, Any]) -> list[dict[str, Any]]:
    sections: list[dict[str, Any]] = []
    seen_titles: set[str] = set()

    def append_section(title: str, layout: str, raw_items: list[Any], max_items: int = 12) -> None:
        key = title.strip().lower()
        if not title.strip() or key in seen_titles or _is_ignored_home_shelf(title):
            return
        normalized: list[dict[str, Any]] = []
        seen_ids: set[str] = set()
        for entry in raw_items:
            norm = _normalize_home_item(entry)
            if norm is None or norm["id"] in seen_ids:
                continue
            seen_ids.add(norm["id"])
            normalized.append(norm)
            if len(normalized) >= max_items:
                break
        if normalized:
            seen_titles.add(key)
            sections.append({"title": title.strip(), "layout": layout, "items": normalized})

    new_releases = explore_data.get("new_releases")
    if isinstance(new_releases, list) and new_releases:
        append_section("Albums & singles", "album_row", new_releases, max_items=12)

    trending = explore_data.get("trending")
    trending_items = trending.get("items") if isinstance(trending, dict) else None
    if isinstance(trending_items, list) and trending_items:
        append_section("Trending", "song_list", trending_items, max_items=12)

    return sections


def execute_get_home(limit: int = 8, force_refresh: bool = False) -> dict[str, Any]:
    """Retrieves cached YouTube Music home shelves independently of Explore."""
    clean_limit = _validate_int_range(limit, "limit", 1, 15)
    _ensure_tls_ca_bundle()

    started = time.monotonic()

    def _fetch() -> dict[str, Any]:
        res = _call_ytmusic("YouTube Music home fetch failed", lambda yt: yt.get_home(limit=clean_limit), endpoint="ytmusic.home")
        home_shelves = res if isinstance(res, list) else []
        sections = _build_home_sections(home_shelves)
        return {
            "provider": "ytmusic",
            "sections": sections,
        }

    cached = metadata_cache.get_or_fetch(
        key=f"ytmusic:home:{clean_limit}",
        ttl_seconds=TTL_HOME_SECONDS,
        fetcher=_fetch,
        force_refresh=bool(force_refresh),
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)
    return _attach_cache_meta(cached.data, cached, elapsed_ms)


def execute_get_explore(force_refresh: bool = False) -> dict[str, Any]:
    """Retrieves cached YouTube Music explore sections independently of Home."""
    _ensure_tls_ca_bundle()

    started = time.monotonic()

    def _fetch() -> dict[str, Any]:
        res = _call_ytmusic("YouTube Music explore fetch failed", lambda yt: yt.get_explore(), endpoint="ytmusic.explore")
        explore_data = res if isinstance(res, dict) else {}
        sections = _build_explore_sections(explore_data)
        return {
            "provider": "ytmusic",
            "sections": sections,
        }

    cached = metadata_cache.get_or_fetch(
        key="ytmusic:explore",
        ttl_seconds=TTL_EXPLORE_SECONDS,
        fetcher=_fetch,
        force_refresh=bool(force_refresh),
    )
    elapsed_ms = int((time.monotonic() - started) * 1000)
    return _attach_cache_meta(cached.data, cached, elapsed_ms)


def execute_get_home_feed(limit: int = 8, force_refresh: bool = False) -> dict[str, Any]:
    """Backward-compatible combined feed delegating to independent Home & Explore."""
    clean_limit = _validate_int_range(limit, "limit", 1, 15)
    started = time.monotonic()

    home_sections: list[dict[str, Any]] = []
    explore_sections: list[dict[str, Any]] = []
    home_error: Exception | None = None
    explore_error: Exception | None = None
    cache_statuses: list[str] = []

    try:
        home_res = execute_get_home(limit=clean_limit, force_refresh=force_refresh)
        home_sections = list(home_res.get("sections") or [])
        cache_statuses.append(str(home_res.get("cacheStatus", "MISS")))
    except Exception as exc:
        home_error = exc

    try:
        explore_res = execute_get_explore(force_refresh=force_refresh)
        explore_sections = list(explore_res.get("sections") or [])
        cache_statuses.append(str(explore_res.get("cacheStatus", "MISS")))
    except Exception as exc:
        explore_error = exc

    if not home_sections and not explore_sections and (home_error or explore_error):
        raise home_error or explore_error or RuntimeError("Unable to load YouTube Music home feed.")

    # Interleave: Quick picks/songs first, then Explore albums & trending, then playlists.
    sections: list[dict[str, Any]] = []
    song_sections = [s for s in home_sections if s.get("layout") in ("song_list", "song_row")]
    playlist_sections = [s for s in home_sections if s.get("layout") == "playlist_row"]
    seen: set[str] = set()
    for s in [*song_sections, *explore_sections, *playlist_sections]:
        key = str(s.get("title", "")).strip().lower()
        if key and key not in seen:
            seen.add(key)
            sections.append(s)

    elapsed_ms = int((time.monotonic() - started) * 1000)
    combined_status = (
        "FRESH" if cache_statuses and all(st == "FRESH" for st in cache_statuses)
        else "COOLDOWN_STALE" if "COOLDOWN_STALE" in cache_statuses
        else "STALE" if "STALE" in cache_statuses
        else "MISS"
    )
    return {
        "provider": "ytmusic",
        "sections": sections,
        "cacheStatus": combined_status,
        "isStale": combined_status in ("STALE", "COOLDOWN_STALE"),
        "elapsedMs": elapsed_ms,
    }


def sanitize_catalog_error(message: str) -> str:
    return _sanitize_error_message(message)
