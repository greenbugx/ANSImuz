from ytmusicapi import YTMusic

from artwork.thumbnails import prewarm_artwork_cache
from exceptions import classify_error

SEARCH_LIMIT = 50

def _parse_duration(item):
    seconds = item.get("duration_seconds")
    if isinstance(seconds, (int, float)) and seconds > 0:
        return int(seconds * 1000)

    duration_str = item.get("duration")
    if isinstance(duration_str, str) and duration_str:
        try:
            total = 0
            for part in duration_str.strip().split(":"):
                total = total * 60 + int(part)
            if total > 0:
                return total * 1000
        except ValueError:
            pass

    return None


def search(query):
    try:
        yt = YTMusic()
        search_results = yt.search(query, filter="songs", limit=SEARCH_LIMIT)
    except Exception as e:
        raise classify_error("YouTube Music search failed", e) from e

    tracks = []
    for item in search_results[:SEARCH_LIMIT]:
        artists = [
            a["name"]
            for a in item.get("artists", [])
            if isinstance(a, dict) and a.get("name")
        ]
        artist = ", ".join(artists) if artists else "Unknown Artist"

        video_id = item.get("videoId") or ""
        track_id = video_id if video_id else None

        album = None
        album_val = item.get("album")
        if isinstance(album_val, dict):
            album = album_val.get("name")
        elif isinstance(album_val, str) and album_val.strip():
            album = album_val.strip()

        art_url = (
            f"https://img.youtube.com/vi/{video_id}/maxresdefault.jpg"
            if video_id
            else None
        )

        stream_url = f"https://youtube.com/watch?v={video_id}" if video_id else None
        duration_ms = _parse_duration(item)

        tracks.append({
            "provider": "ytmusic",
            "track_id": track_id,
            "title": item.get("title", "Unknown Track"),
            "artist": artist,
            "album": album,
            "art_url": art_url,
            "stream_url": stream_url,
            "duration_ms": duration_ms,
            "artists": artists,
            "source": "youtube",
        })

    prewarm_artwork_cache(tracks)
    return tracks
