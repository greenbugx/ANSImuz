"""Deterministic unit tests for the Android YouTube Music catalog bridge.

Lives under ``backend/tests/`` (outside Chaquopy sourceSets) so tests are never
packaged into the Android APK.
"""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

REPO_ROOT = Path(__file__).resolve().parents[2]
BACKEND_DIR = REPO_ROOT / "backend"
ANDROID_PY_DIR = REPO_ROOT / "android" / "app" / "src" / "main" / "python"

for p in (str(BACKEND_DIR), str(ANDROID_PY_DIR)):
    if p not in sys.path:
        sys.path.insert(0, p)

import ansimuz.music as music_bridge  # noqa: E402
from ansimuz.music import catalog as catalog_mod  # noqa: E402
from ansimuz.music import search as search_mod  # noqa: E402
from exceptions import NetworkError, RateLimitError  # noqa: E402


class AndroidCatalogBridgeTest(unittest.TestCase):
    def setUp(self) -> None:
        search_mod._ytmusic_client = None
        catalog_mod.metadata_cache.clear()

    def test_bridge_exports_catalog_methods(self) -> None:
        for fn in ("get_artist", "get_artist_albums", "get_album", "get_playlist"):
            self.assertIn(fn, music_bridge.__all__)
            self.assertTrue(callable(getattr(music_bridge, fn)))

    def test_invalid_ids_and_limits_rejected(self) -> None:
        for bad_id in ("", "   ", "bad/id", "bad?x=1", "a" * 201, "has space"):
            for fn in (music_bridge.get_artist, music_bridge.get_album, music_bridge.get_playlist):
                payload = json.loads(fn(bad_id))
                self.assertFalse(payload["ok"])
                self.assertEqual("InvalidCatalogIdError", payload["errorType"])

        for bad_limit in (0, 201, -5, True):
            payload = json.loads(music_bridge.get_playlist("PL123", bad_limit, 0))
            self.assertFalse(payload["ok"])
            self.assertEqual("ValueError", payload["errorType"])

        payload = json.loads(music_bridge.get_artist_albums("UC123", 10, None, None, "videos"))
        self.assertFalse(payload["ok"])
        self.assertEqual("ValueError", payload["errorType"])

    def test_artist_normalization_and_missing_optional_fields(self) -> None:
        fake_yt = MagicMock()
        fake_yt.get_artist.return_value = {
            "name": "Example Artist",
            "description": "Bio text",
            "subscribers": "1M",
            "monthlyListeners": "500K",
            "thumbnails": [
                {"url": "https://img.example.com/a1.jpg", "width": 100, "height": 100},
                {"url": "https://img.example.com/a2.jpg", "width": 800, "height": 800},
            ],
            "songs": {
                "browseId": "VLOLAK_songs",
                "results": [
                    {"videoId": "v1", "title": "Hit 1", "artists": [{"name": "Example Artist", "id": "UC1"}]},
                    {"title": "Unavailable Hit", "isAvailable": False},
                ],
            },
            "albums": {
                "browseId": "MPAD_UC1",
                "params": "ggMIparams",
                "results": [{"title": "Album One", "browseId": "MPREb_1", "year": "2024"}],
            },
            "singles": {"results": []},
        }
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            payload = json.loads(music_bridge.get_artist("UC1"))

        self.assertTrue(payload["ok"])
        artist = payload["artist"]
        self.assertEqual("UC1", artist["artistId"])
        self.assertEqual("Example Artist", artist["name"])
        self.assertEqual("https://img.example.com/a2.jpg", artist["artworkUrl"])
        self.assertEqual("MPAD_UC1", artist["albumsBrowseId"])
        self.assertEqual("ggMIparams", artist["albumsParams"])
        self.assertEqual(2, len(artist["topTracks"]))
        self.assertEqual("PLAYABLE", artist["topTracks"][0]["playability"])
        self.assertEqual("METADATA_ONLY", artist["topTracks"][1]["playability"])
        self.assertEqual(1, len(artist["albums"]))
        self.assertEqual([], artist["singles"])

    def test_artist_albums_with_pointer_and_fallback_lookup(self) -> None:
        fake_yt = MagicMock()
        fake_yt.get_artist_albums.return_value = [
            {"title": "Full LP", "browseId": "MPREb_lp", "year": 2023, "type": "Album"},
        ]
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            direct = json.loads(music_bridge.get_artist_albums("UC1", 10, "MPAD_UC1", "p123", "albums"))
        self.assertTrue(direct["ok"])
        self.assertEqual(1, direct["itemCount"])
        fake_yt.get_artist.assert_not_called()

        # Without browseId/params, adapter fetches artist pointer automatically.
        fake_yt.get_artist.return_value = {
            "name": "Example Artist",
            "singles": {"browseId": "MPAD_UC1", "params": "p_singles", "results": []},
        }
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            fetched = json.loads(music_bridge.get_artist_albums("UC1", 5, None, None, "singles"))
        self.assertTrue(fetched["ok"])
        self.assertEqual("singles", fetched["section"])
        fake_yt.get_artist.assert_called_once_with("UC1")

    def test_album_normalization_and_empty_or_unavailable_tracks(self) -> None:
        fake_yt = MagicMock()
        fake_yt.get_album.return_value = {
            "title": "Sample Album",
            "type": "Album",
            "year": "2020",
            "trackCount": 2,
            "duration_seconds": 300,
            "artists": [{"name": "Artist A", "id": "UCa"}],
            "audioPlaylistId": "OLAK_1",
            "tracks": [
                {"videoId": "vidA", "title": "Track 1", "trackNumber": 1, "duration_seconds": 180, "isAvailable": True},
                {"videoId": "vidB", "title": "Blocked Track", "trackNumber": 2, "isAvailable": False},
            ],
        }
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            payload = json.loads(music_bridge.get_album("MPREb_sample"))
        self.assertTrue(payload["ok"])
        album = payload["album"]
        self.assertEqual("Sample Album", album["title"])
        self.assertEqual(300000, album["durationMs"])
        self.assertEqual(2, len(album["tracks"]))
        self.assertEqual("PLAYABLE", album["tracks"][0]["playability"])
        self.assertEqual("METADATA_ONLY", album["tracks"][1]["playability"])
        self.assertIsNotNone(album["tracks"][1]["unavailableReason"])

        # Empty album works cleanly.
        fake_yt.get_album.return_value = {"title": "Empty Album", "tracks": []}
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            empty = json.loads(music_bridge.get_album("MPREb_empty"))
        self.assertTrue(empty["ok"])
        self.assertEqual([], empty["album"]["tracks"])

    def test_playlist_pagination_dedup_by_set_video_id_and_preserves_legit_duplicates(self) -> None:
        fake_yt = MagicMock()
        fake_yt.get_playlist.return_value = {
            "id": "PL_BIG",
            "title": "Big Playlist",
            "author": {"name": "Curator"},
            "trackCount": 4,
            "tracks": [
                {"videoId": "v1", "setVideoId": "s1", "title": "Song 1", "duration": "2:00"},
                # Continuation duplicate (same setVideoId) must be dropped.
                {"videoId": "v1", "setVideoId": "s1", "title": "Song 1", "duration": "2:00"},
                # Legitimate duplicate (same videoId, different setVideoId) must be kept.
                {"videoId": "v1", "setVideoId": "s2", "title": "Song 1", "duration": "2:00"},
                {"videoId": None, "setVideoId": "s3", "title": "Deleted Entry", "isAvailable": False},
                {"videoId": "v4", "setVideoId": "s4", "title": "Song 4", "duration_seconds": 150},
            ],
        }
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            page1 = json.loads(music_bridge.get_playlist("PL_BIG", limit=2, offset=0))
            page2 = json.loads(music_bridge.get_playlist("PL_BIG", limit=2, offset=2))

        self.assertTrue(page1["ok"])
        pl1 = page1["playlist"]
        self.assertEqual("Curator", pl1["owner"])
        self.assertEqual(2, len(pl1["tracks"]))
        self.assertEqual(["s1", "s2"], [t["setVideoId"] for t in pl1["tracks"]])
        self.assertTrue(pl1["hasMore"])
        self.assertEqual(2, pl1["nextOffset"])

        self.assertTrue(page2["ok"])
        pl2 = page2["playlist"]
        self.assertEqual(2, len(pl2["tracks"]))
        self.assertEqual("METADATA_ONLY", pl2["tracks"][0]["playability"])
        self.assertEqual("PLAYABLE", pl2["tracks"][1]["playability"])
        self.assertFalse(pl2["hasMore"])
        self.assertIsNone(pl2["nextOffset"])

        # Empty playlist succeeds cleanly.
        fake_yt.get_playlist.return_value = {"id": "PL_EMPTY", "title": "Empty", "tracks": []}
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            empty = json.loads(music_bridge.get_playlist("PL_EMPTY", limit=10, offset=0))
        self.assertTrue(empty["ok"])
        self.assertEqual([], empty["playlist"]["tracks"])
        self.assertFalse(empty["playlist"]["hasMore"])

    def test_malformed_errors_sanitization_and_lazy_imports(self) -> None:
        fake_yt = MagicMock()
        fake_yt.get_album.return_value = "not-a-dict"
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            bad = json.loads(music_bridge.get_album("MPREb_bad"))
        self.assertFalse(bad["ok"])
        self.assertEqual("ProviderError", bad["errorType"])

        fake_yt.get_artist.side_effect = NetworkError("failed at https://secret.example.com/tok")
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            net_err = json.loads(music_bridge.get_artist("UC_net"))
        self.assertFalse(net_err["ok"])
        self.assertEqual("NetworkError", net_err["errorType"])
        self.assertNotIn("secret.example.com", net_err["error"])

        fake_yt.get_playlist.side_effect = RateLimitError("429 too many requests")
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            rl_err = json.loads(music_bridge.get_playlist("PL_rl"))
        self.assertFalse(rl_err["ok"])
        self.assertEqual("RateLimitError", rl_err["errorType"])

        # Reset simulated 429 cooldown before verifying lazy-import success path.
        catalog_mod.metadata_cache.cooldown.reset()
        before_modules = set(sys.modules)
        fake_yt.get_artist.side_effect = None
        fake_yt.get_artist.return_value = {"name": "Lazy Artist"}
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            ok = json.loads(music_bridge.get_artist("UC_lazy"))
        self.assertTrue(ok["ok"])
        newly_loaded = set(sys.modules) - before_modules
        self.assertNotIn("PIL", newly_loaded)
        self.assertNotIn("artwork.thumbnails", newly_loaded)
        self.assertNotIn("spotify_scraper", newly_loaded)
        self.assertNotIn("yt_dlp", newly_loaded)

    def test_home_feed_populates_shelves_and_excludes_videos_and_podcasts(self) -> None:
        fake_yt = MagicMock()
        fake_yt.get_home.return_value = [
            {
                "title": "Song mixes",
                "contents": [
                    {
                        "videoId": "s1",
                        "title": "Track One",
                        "duration": "3:12",
                        "artists": [{"name": "Artist One", "id": "UC1"}],
                        "thumbnails": [{"url": "https://img.example.com/1.jpg", "width": 544, "height": 544}],
                    },
                ],
            },
            {
                "title": "New music videos",
                "contents": [{"videoId": "mv1", "title": "Skip Video"}],
            },
            {
                "title": "Top podcasts",
                "contents": [{"videoId": "pod1", "title": "Skip Podcast", "podcast": {"name": "Pod"}}],
            },
            {
                "title": "Featured playlists for you",
                "contents": [
                    {
                        "playlistId": "PL1",
                        "title": "Night Vibes",
                        "description": "Chill tracks",
                        "thumbnails": [{"url": "https://img.example.com/p1.jpg", "width": 544, "height": 544}],
                    },
                ],
            },
        ]
        fake_yt.get_explore.return_value = {
            "new_releases": [
                {
                    "browseId": "MPREb_1",
                    "title": "Album One",
                    "type": "Album",
                    "artists": [{"name": "Artist A", "id": "UCa"}],
                    "thumbnails": [{"url": "https://img.example.com/a1.jpg", "width": 544, "height": 544}],
                },
            ],
            "trending": {
                "items": [
                    {
                        "videoId": "t1",
                        "title": "Trending Hit",
                        "duration_seconds": 195,
                        "artists": [{"name": "Star", "id": "UCstar"}],
                        "thumbnails": [{"url": "https://img.example.com/t1.jpg", "width": 544, "height": 544}],
                    },
                ],
            },
            "new_videos": [{"videoId": "v_bad", "title": "Should Ignore"}],
            "top_episodes": [{"videoId": "ep_bad", "title": "Should Ignore Episode", "podcast": {"name": "Ep"}}],
        }
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            payload = json.loads(music_bridge.get_home_feed(8))

        self.assertTrue(payload["ok"])
        titles = [s["title"] for s in payload["sections"]]
        self.assertEqual(["Quick picks", "Albums & singles", "Trending", "Featured playlists for you"], titles)
        self.assertEqual(192000, payload["sections"][0]["items"][0]["durationMs"])
        self.assertEqual("album", payload["sections"][1]["items"][0]["kind"])
        self.assertEqual(195000, payload["sections"][2]["items"][0]["durationMs"])
        self.assertEqual("playlist", payload["sections"][3]["items"][0]["kind"])


if __name__ == "__main__":
    unittest.main()
