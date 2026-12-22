"""Deterministic unit tests for the Android artwork selection pipeline."""

from __future__ import annotations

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

from ansimuz.music import catalog as catalog_mod  # noqa: E402
from ansimuz.music import search as search_mod  # noqa: E402


class AndroidArtworkSelectionTest(unittest.TestCase):
    def test_selects_highest_resolution_regardless_of_array_order(self) -> None:
        item = {
            "thumbnails": [
                {"url": "https://cdn.example.com/large.jpg", "width": 800, "height": 800},
                {"url": "https://cdn.example.com/small-with-a-very-long-url-name.jpg", "width": 120, "height": 120},
                {"url": "https://cdn.example.com/medium.jpg", "width": 400, "height": 400},
            ]
        }
        self.assertEqual("https://cdn.example.com/large.jpg", search_mod._pick_best_thumbnail(item))

    def test_tie_breaks_in_favor_of_square_for_covers_and_preserves_artist_ratio(self) -> None:
        item = {
            "thumbnails": [
                {"url": "https://cdn.example.com/wide.jpg", "width": 800, "height": 200},
                {"url": "https://cdn.example.com/square.jpg", "width": 400, "height": 400},
            ]
        }
        self.assertEqual("https://cdn.example.com/square.jpg", search_mod._pick_best_thumbnail(item, prefer_square=True))

        artist = {
            "thumbnails": [
                {"url": "https://yt3.googleusercontent.com/abc=w540-h225-l90-rj-dcqVWazaUI", "width": 540, "height": 225},
                {"url": "https://yt3.googleusercontent.com/abc=w894-h372-l90-rj-dcqVWazaUI", "width": 894, "height": 372},
            ]
        }
        selected = search_mod._pick_best_thumbnail(artist, prefer_square=False)
        self.assertEqual(
            "https://yt3.googleusercontent.com/abc=w1200-h499-l90-rj-dcqVWazaUI",
            selected,
        )

    def test_upgrades_verified_google_square_urls_only(self) -> None:
        # Verified yt3/lh3 square URLs upgrade to 1200x1200 preserving suffix.
        self.assertEqual(
            "https://yt3.googleusercontent.com/hash123=w1200-h1200-l90-rj",
            search_mod._pick_best_thumbnail(
                {
                    "thumbnails": [
                        {"url": "https://yt3.googleusercontent.com/hash123=w60-h60-l90-rj", "width": 60, "height": 60},
                        {"url": "https://yt3.googleusercontent.com/hash123=w120-h120-l90-rj", "width": 120, "height": 120},
                    ]
                }
            ),
        )
        self.assertEqual(
            "https://lh3.googleusercontent.com/hash456=w1200-h1200-l90-rj",
            search_mod._upgrade_google_artwork_url("https://lh3.googleusercontent.com/hash456=w226-h226-l90-rj"),
        )
        # Never downscales an already >=1200 image.
        big = "https://yt3.googleusercontent.com/hash789=w1600-h1600-l90-rj"
        self.assertEqual(big, search_mod._upgrade_google_artwork_url(big))

        # Never modifies i.ytimg.com, Spotify CDN, or URLs with query strings.
        ytimg = "https://i.ytimg.com/vi/abc123/hqdefault.jpg?sqp=-oaymwEWCJADEOEBIAQqCggAEOADGC0guwJIWg&rs=xyz"
        self.assertEqual(ytimg, search_mod._upgrade_google_artwork_url(ytimg))
        spotify = "https://i.scdn.co/image/ab67616d0000b273deadbeef=w120-h120-l90-rj"
        self.assertEqual(spotify, search_mod._upgrade_google_artwork_url(spotify))
        with_query = "https://yt3.googleusercontent.com/hash=w120-h120-l90-rj?token=1"
        self.assertEqual(with_query, search_mod._upgrade_google_artwork_url(with_query))

    def test_handles_missing_dims_non_https_and_malformed_entries(self) -> None:
        item = {
            "thumbnails": [
                "not-a-dict",
                {"url": "http://insecure.example.com/a.jpg", "width": 1200, "height": 1200},
                {"url": "https://good.example.com/has bad space.jpg", "width": 900, "height": 900},
                {"url": "https://valid.example.com/no-dims.jpg"},
                {"url": "https://valid.example.com/later.jpg"},
            ]
        }
        self.assertEqual("https://valid.example.com/no-dims.jpg", search_mod._pick_best_thumbnail(item))
        self.assertIsNone(search_mod._pick_best_thumbnail({}))
        self.assertIsNone(search_mod._pick_best_thumbnail({"thumbnails": "bad"}))
        self.assertIsNone(search_mod._pick_best_thumbnail({"thumbnails": [{"url": "ftp://x/y.jpg"}]}))

    def test_catalog_shares_helper_and_album_tracks_inherit_album_artwork(self) -> None:
        self.assertIs(catalog_mod._pick_best_thumbnail, search_mod._pick_best_thumbnail)

        fake_yt = MagicMock()
        fake_yt.get_album.return_value = {
            "title": "Sharp Album",
            "thumbnails": [
                {"url": "https://yt3.googleusercontent.com/alb=w226-h226-l90-rj", "width": 226, "height": 226},
                {"url": "https://yt3.googleusercontent.com/alb=w544-h544-l90-rj", "width": 544, "height": 544},
            ],
            "tracks": [
                {"videoId": "t1", "title": "Song 1", "thumbnails": None, "isAvailable": True},
            ],
        }
        with patch.object(catalog_mod, "_get_ytmusic", return_value=fake_yt):
            res = catalog_mod.execute_get_album("MPREb_sharp")

        expected = "https://yt3.googleusercontent.com/alb=w1200-h1200-l90-rj"
        self.assertEqual(expected, res["album"]["artworkUrl"])
        self.assertEqual(expected, res["album"]["tracks"][0]["artworkUrl"])


if __name__ == "__main__":
    unittest.main()
