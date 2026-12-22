"""Deterministic unit tests for the Android music search Python bridge.

Lives under ``backend/tests/`` (outside Chaquopy sourceSets) so tests are never
packaged into the Android APK.
"""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

REPO_ROOT = Path(__file__).resolve().parents[2]
BACKEND_DIR = REPO_ROOT / "backend"
ANDROID_PY_DIR = REPO_ROOT / "android" / "app" / "src" / "main" / "python"

for p in (str(BACKEND_DIR), str(ANDROID_PY_DIR)):
    if p not in sys.path:
        sys.path.insert(0, p)

import ansimuz.music as music_bridge  # noqa: E402
from ansimuz.music import cache as cache_mod  # noqa: E402
from ansimuz.music import search as search_mod  # noqa: E402
from exceptions import NetworkError, RateLimitError  # noqa: E402


class AndroidSearchBridgeTest(unittest.TestCase):
    def setUp(self) -> None:
        search_mod.reset_ytmusic_clients()
        cache_mod.metadata_cache.clear()

    def tearDown(self) -> None:
        search_mod.reset_ytmusic_clients()
        cache_mod.metadata_cache.clear()

    def test_bridge_exports_search_tracks(self) -> None:
        self.assertIn("search_tracks", music_bridge.__all__)
        self.assertTrue(callable(music_bridge.search_tracks))

    def test_argument_validation_and_unsupported_provider(self) -> None:
        for bad_query, expected_err in [
            ("", "EmptyQueryError"),
            ("   ", "EmptyQueryError"),
            ("a" * 600, "ValueError"),
            ("bad\nquery", "ValueError"),
        ]:
            payload = json.loads(music_bridge.search_tracks(bad_query, "ytmusic", 10))
            self.assertFalse(payload["ok"])
            self.assertEqual(expected_err, payload["errorType"])

        payload = json.loads(music_bridge.search_tracks("hello", "tidal", 10))
        self.assertFalse(payload["ok"])
        self.assertEqual("UnsupportedProviderError", payload["errorType"])

        for bad_limit in (0, 51, -1, True):
            payload = json.loads(music_bridge.search_tracks("hello", "ytmusic", bad_limit))
            self.assertFalse(payload["ok"])
            self.assertEqual("ValueError", payload["errorType"])

    def test_ytmusic_normalization_missing_metadata_and_empty_results(self) -> None:
        fake_yt = MagicMock()
        fake_yt.search.return_value = [
            {
                "videoId": "abc123",
                "title": "Test Song",
                "artists": [{"name": "Artist One"}, {"name": "Artist Two"}],
                "album": {"name": "Test Album"},
                "duration": "3:45",
                "thumbnails": [
                    {"url": "https://img.example.com/small.jpg", "width": 60, "height": 60},
                    {"url": "https://img.example.com/big.jpg", "width": 544, "height": 544},
                ],
            },
            {
                "title": "Metadata Only Song",
                # Missing videoId, artists, album, duration, thumbnails
            },
            {"no_title": True},
        ]
        with patch.object(search_mod, "_get_ytmusic", return_value=fake_yt):
            raw = music_bridge.search_tracks("test query", "ytmusic", 2)
        payload = json.loads(raw)
        self.assertTrue(payload["ok"])
        self.assertEqual("ytmusic", payload["provider"])
        self.assertEqual(2, payload["resultCount"])

        first, second = payload["results"]
        self.assertEqual("abc123", first["providerId"])
        self.assertEqual("PLAYABLE", first["playability"])
        self.assertEqual("https://www.youtube.com/watch?v=abc123", first["sourceUrl"])
        self.assertEqual(["Artist One", "Artist Two"], first["artists"])
        self.assertEqual("Test Album", first["album"])
        self.assertEqual(225000, first["durationMs"])
        self.assertEqual("https://img.example.com/big.jpg", first["artworkUrl"])

        self.assertIsNone(second["providerId"])
        self.assertEqual("METADATA_ONLY", second["playability"])
        self.assertIsNone(second["sourceUrl"])
        self.assertEqual([], second["artists"])
        self.assertIsNone(second["album"])
        self.assertIsNone(second["durationMs"])
        self.assertIsNone(second["artworkUrl"])

        # Empty result list must succeed cleanly.
        fake_yt.search.return_value = []
        with patch.object(search_mod, "_get_ytmusic", return_value=fake_yt):
            empty = json.loads(music_bridge.search_tracks("nothing", "ytmusic", 5))
        self.assertTrue(empty["ok"])
        self.assertEqual([], empty["results"])
        self.assertEqual(0, empty["resultCount"])

    def test_spotify_routing_always_returns_metadata_only(self) -> None:
        fake_track = SimpleNamespace(
            id="sp123",
            name="Spotify Song",
            artists=[SimpleNamespace(name="Sp Artist")],
            album=SimpleNamespace(name="Sp Album"),
            duration_ms=200000,
            url="https://open.spotify.com/track/sp123",
            images=[SimpleNamespace(url="https://i.scdn.co/image/big", width=640, height=640)],
        )
        fake_client = MagicMock()
        fake_client.__enter__.return_value = fake_client
        fake_client.search.return_value = SimpleNamespace(tracks=[fake_track])

        with patch("spotify_scraper.SpotifyClient", return_value=fake_client):
            payload = json.loads(music_bridge.search_tracks("spotify song", "spotify", 10))

        self.assertTrue(payload["ok"])
        self.assertEqual("spotify", payload["provider"])
        self.assertEqual(1, payload["resultCount"])
        item = payload["results"][0]
        self.assertEqual("sp123", item["providerId"])
        self.assertEqual("METADATA_ONLY", item["playability"])
        self.assertEqual("https://open.spotify.com/track/sp123", item["sourceUrl"])
        self.assertEqual("Sp Album", item["album"])
        self.assertEqual(200000, item["durationMs"])
        self.assertEqual("https://i.scdn.co/image/big", item["artworkUrl"])

    def test_malformed_provider_response_and_failures_are_sanitized(self) -> None:
        fake_yt = MagicMock()
        fake_yt.search.return_value = "not-a-list"
        with patch.object(search_mod, "_get_ytmusic", return_value=fake_yt):
            bad = json.loads(music_bridge.search_tracks("query", "ytmusic", 5))
        self.assertFalse(bad["ok"])
        self.assertEqual("ProviderError", bad["errorType"])

        fake_yt.search.side_effect = NetworkError("timeout at https://secret.example.com/token=XYZ")
        with patch.object(search_mod, "_get_ytmusic", return_value=fake_yt):
            net_err = json.loads(music_bridge.search_tracks("query", "ytmusic", 5))
        self.assertFalse(net_err["ok"])
        self.assertEqual("NetworkError", net_err["errorType"])
        self.assertNotIn("secret.example.com", net_err["error"])
        self.assertNotIn("XYZ", net_err["error"])

        fake_yt.search.side_effect = RateLimitError("429 too many requests")
        with patch.object(search_mod, "_get_ytmusic", return_value=fake_yt):
            rl_err = json.loads(music_bridge.search_tracks("query", "ytmusic", 5))
        self.assertFalse(rl_err["ok"])
        self.assertEqual("RateLimitError", rl_err["errorType"])

    def test_ytmusic_search_does_not_import_pillow_or_artwork(self) -> None:
        fake_yt = MagicMock()
        fake_yt.search.return_value = []
        with patch.object(search_mod, "_get_ytmusic", return_value=fake_yt):
            music_bridge.search_tracks("lazy check", "ytmusic", 5)
        self.assertNotIn("PIL", sys.modules)
        self.assertNotIn("artwork.thumbnails", sys.modules)


if __name__ == "__main__":
    unittest.main()
