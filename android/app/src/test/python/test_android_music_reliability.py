"""Deterministic unit tests for Android music caching, single-flight dedup,
thread-safe concurrency, playlist single-fetch slicing, independent Home/Explore,
and HTTP 429 rate-limit cooldown."""

from __future__ import annotations

import json
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[5]
ANDROID_PY = REPO_ROOT / "android" / "app" / "src" / "main" / "python"
BACKEND_PY = REPO_ROOT / "backend"
for p in (str(ANDROID_PY), str(BACKEND_PY)):
    if p not in sys.path:
        sys.path.insert(0, p)

from ansimuz.music import bridge as bridge_mod  # noqa: E402
from ansimuz.music import cache as cache_mod  # noqa: E402
from ansimuz.music import catalog as catalog_mod  # noqa: E402
from ansimuz.music import search as search_mod  # noqa: E402


class FakeClock:
    def __init__(self, start: float = 1_000.0) -> None:
        self._now = start

    def __call__(self) -> float:
        return self._now

    def advance(self, seconds: float) -> None:
        self._now += seconds


class FakeYTMusic:
    """Thread-safe fake YTMusic tracking calls, limits, and optional concurrency."""

    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.playlist_calls: list[dict[str, object]] = []
        self.home_calls: list[int] = []
        self.explore_calls = 0
        self.artist_calls: list[str] = []
        self.search_calls: list[str] = []
        self.fail_home: Exception | None = None
        self.fail_explore: Exception | None = None
        self.barrier: threading.Barrier | None = None

    def get_playlist(self, playlist_id: str, limit: int | None = 100, related: bool = False, suggestions_limit: int = 0):
        with self.lock:
            self.playlist_calls.append(
                {
                    "id": playlist_id,
                    "limit": limit,
                    "related": related,
                    "suggestions_limit": suggestions_limit,
                }
            )
        tracks = []
        for i in range(250):
            # Include a legitimate duplicate videoId with distinct setVideoId at index 10 and 11.
            vid = "DUP_VID" if i in (10, 11) else f"VID_{i:03d}"
            # Include an unavailable track (no videoId) at index 20.
            tracks.append(
                {
                    "videoId": None if i == 20 else vid,
                    "setVideoId": f"SET_{i:03d}",
                    "title": f"Track {i}",
                    "artists": [{"name": "Artist A", "id": "UC1"}],
                    "duration": "3:00",
                    "thumbnails": [{"url": "https://yt3.googleusercontent.com/abc=w120-h120", "width": 120, "height": 120}],
                    "feedbackTokens": {"add": "SECRET_FEEDBACK_TOKEN", "remove": "SECRET_REMOVE"},
                }
            )
        return {
            "id": playlist_id,
            "title": "Large Test Playlist",
            "trackCount": 250,
            "tracks": tracks,
        }

    def get_home(self, limit: int = 8):
        with self.lock:
            self.home_calls.append(limit)
        if self.barrier is not None:
            self.barrier.wait(timeout=3.0)
        if self.fail_home is not None:
            raise self.fail_home
        return [
            {
                "title": "Quick picks",
                "contents": [
                    {
                        "videoId": "HOME_1",
                        "title": "Home Song 1",
                        "artists": [{"name": "Home Artist", "id": "UC_H"}],
                        "duration_seconds": 180,
                        "thumbnails": [{"url": "https://yt3.googleusercontent.com/h1=w120-h120", "width": 120, "height": 120}],
                    }
                ],
            }
        ]

    def get_explore(self):
        with self.lock:
            self.explore_calls += 1
        if self.fail_explore is not None:
            raise self.fail_explore
        return {
            "new_releases": [
                {
                    "title": "New Album",
                    "browseId": "MPREb_123",
                    "type": "Album",
                    "artists": [{"name": "Album Artist"}],
                    "thumbnails": [{"url": "https://yt3.googleusercontent.com/a1=w120-h120", "width": 120, "height": 120}],
                }
            ],
            "trending": {
                "items": [
                    {
                        "videoId": "TREND_1",
                        "title": "Trending Song",
                        "artists": [{"name": "Trend Artist"}],
                        "duration_seconds": 200,
                        "thumbnails": [{"url": "https://yt3.googleusercontent.com/t1=w120-h120", "width": 120, "height": 120}],
                    }
                ]
            },
        }

    def get_artist(self, artist_id: str):
        with self.lock:
            self.artist_calls.append(artist_id)
        return {
            "name": f"Artist {artist_id}",
            "description": "Bio",
            "thumbnails": [{"url": "https://yt3.googleusercontent.com/art=w544-h544", "width": 544, "height": 544}],
        }

    def search(self, query: str, filter: str = "songs", limit: int = 20):
        with self.lock:
            self.search_calls.append(query)
        if self.barrier is not None:
            self.barrier.wait(timeout=3.0)
        return [
            {
                "videoId": "S1",
                "title": f"Result for {query}",
                "artists": [{"name": "Search Artist"}],
                "duration_seconds": 190,
            }
        ]


class TestMetadataCacheAndReliability(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.wall = FakeClock(1_000_000.0)
        self.mono = FakeClock(500.0)
        self.cache = cache_mod.MetadataCache(
            max_memory_entries=8,
            max_disk_bytes=1024 * 1024,
            max_disk_entries=20,
            wall_clock=self.wall,
            mono_clock=self.mono,
        )
        self.cache.configure_disk_dir(self.tmpdir.name)
        self.orig_cache = catalog_mod.metadata_cache
        self.orig_search_cache = search_mod.metadata_cache
        catalog_mod.metadata_cache = self.cache
        search_mod.metadata_cache = self.cache
        self.fake_yt = FakeYTMusic()
        search_mod.reset_ytmusic_clients()
        search_mod._ytmusic_client = self.fake_yt

    def tearDown(self) -> None:
        catalog_mod.metadata_cache = self.orig_cache
        search_mod.metadata_cache = self.orig_search_cache
        search_mod.reset_ytmusic_clients()
        self.tmpdir.cleanup()

    def test_sanitize_strips_feedback_tokens_and_secrets(self) -> None:
        dirty = {
            "title": "Song",
            "feedbackTokens": {"add": "SECRET1"},
            "nested": [{"cookie": "SID=123", "authorization": "Bearer xyz", "ok": 42}],
            "signedUrl": "https://googlevideo.com/secret",
        }
        cleaned = cache_mod.sanitize_for_cache(dirty)
        serialized = json.dumps(cleaned)
        self.assertNotIn("SECRET1", serialized)
        self.assertNotIn("SID=123", serialized)
        self.assertNotIn("Bearer xyz", serialized)
        self.assertNotIn("signedUrl", serialized)
        self.assertEqual(cleaned["nested"][0]["ok"], 42)

    def test_two_level_cache_persists_across_memory_clear_and_recovers_corrupt_json(self) -> None:
        r1 = self.cache.get_or_fetch("k1", ttl_seconds=60, fetcher=lambda: {"v": 1})
        self.assertEqual(r1.cache_status, "MISS")

        # Simulate process restart by dropping in-memory LRU only.
        self.cache._memory.clear()
        r2 = self.cache.get_or_fetch("k1", ttl_seconds=60, fetcher=lambda: {"v": 2})
        self.assertEqual(r2.cache_status, "FRESH")
        self.assertEqual(r2.data["v"], 1)

        # Corrupt the disk file and drop memory -> recovers cleanly as MISS.
        disk_files = list(Path(self.tmpdir.name).glob("*.json"))
        self.assertEqual(len(disk_files), 1)
        disk_files[0].write_text("{corrupt json", encoding="utf-8")
        self.cache._memory.clear()
        r3 = self.cache.get_or_fetch("k1", ttl_seconds=60, fetcher=lambda: {"v": 3})
        self.assertEqual(r3.cache_status, "MISS")
        self.assertEqual(r3.data["v"], 3)
        self.assertEqual(self.cache.stats()["corruptRecovered"], 1)

    def test_single_flight_deduplicates_concurrent_requests_and_cleans_up(self) -> None:
        calls = 0
        calls_lock = threading.Lock()
        started = threading.Event()
        release = threading.Event()

        def slow_fetch():
            nonlocal calls
            with calls_lock:
                calls += 1
            started.set()
            release.wait(timeout=3.0)
            return {"value": "shared"}

        results = []
        errors = []

        def worker():
            try:
                results.append(self.cache.get_or_fetch("sf_key", ttl_seconds=60, fetcher=slow_fetch))
            except Exception as exc:
                errors.append(exc)

        threads = [threading.Thread(target=worker) for _ in range(5)]
        for t in threads:
            t.start()
        self.assertTrue(started.wait(timeout=2.0))
        time.sleep(0.05)
        release.set()
        for t in threads:
            t.join(timeout=3.0)

        self.assertEqual(errors, [])
        self.assertEqual(calls, 1)
        self.assertEqual(len(results), 5)
        self.assertEqual(self.cache.stats()["inflightKeys"], 0)

    def test_rate_limit_cooldown_serves_stale_and_resumes_after_expiry(self) -> None:
        # Seed cache and advance past TTL (still inside stale window).
        self.cache.get_or_fetch("rl_key", ttl_seconds=60, fetcher=lambda: {"v": "cached"})
        self.wall.advance(120.0)

        class Http429Error(Exception):
            pass

        fetch_attempts = 0

        def fail_429():
            nonlocal fetch_attempts
            fetch_attempts += 1
            raise Http429Error("HTTP 429 Too Many Requests; Retry-After: 45")

        r_stale = self.cache.get_or_fetch("rl_key", ttl_seconds=60, fetcher=fail_429)
        self.assertEqual(r_stale.cache_status, "COOLDOWN_STALE")
        self.assertTrue(r_stale.is_stale)
        self.assertEqual(fetch_attempts, 1)

        # Second call during cooldown must NOT hit provider.
        r_cd = self.cache.get_or_fetch("rl_key", ttl_seconds=60, fetcher=fail_429)
        self.assertEqual(r_cd.cache_status, "COOLDOWN_STALE")
        self.assertEqual(fetch_attempts, 1)

        # Uncached key during cooldown fails fast with RateLimitError.
        with self.assertRaises(Exception) as ctx:
            self.cache.get_or_fetch("uncached_rl", ttl_seconds=60, fetcher=fail_429)
        self.assertEqual(type(ctx.exception).__name__, "RateLimitError")
        self.assertEqual(fetch_attempts, 1)

        # After cooldown expires, provider calls resume normally.
        self.mono.advance(50.0)
        r_ok = self.cache.get_or_fetch("rl_key", ttl_seconds=60, fetcher=lambda: {"v": "fresh"})
        self.assertEqual(r_ok.cache_status, "MISS")
        self.assertEqual(r_ok.data["v"], "fresh")

    def test_playlist_fetches_once_with_limit_none_and_slices_locally(self) -> None:
        p1 = catalog_mod.execute_get_playlist("PL_BIG", limit=100, offset=0)
        p2 = catalog_mod.execute_get_playlist("PL_BIG", limit=100, offset=100)
        p3 = catalog_mod.execute_get_playlist("PL_BIG", limit=100, offset=200)

        self.assertEqual(len(self.fake_yt.playlist_calls), 1)
        self.assertIsNone(self.fake_yt.playlist_calls[0]["limit"])
        self.assertEqual(p1["cacheStatus"], "MISS")
        self.assertEqual(p2["cacheStatus"], "FRESH")
        self.assertEqual(p3["cacheStatus"], "FRESH")

        self.assertEqual(len(p1["playlist"]["tracks"]), 100)
        self.assertTrue(p1["playlist"]["hasMore"])
        self.assertEqual(p1["playlist"]["nextOffset"], 100)

        self.assertEqual(len(p2["playlist"]["tracks"]), 100)
        self.assertTrue(p2["playlist"]["hasMore"])
        self.assertEqual(p2["playlist"]["nextOffset"], 200)

        self.assertEqual(len(p3["playlist"]["tracks"]), 50)
        self.assertFalse(p3["playlist"]["hasMore"])
        self.assertIsNone(p3["playlist"]["nextOffset"])

        # Legitimate duplicate preserved at positions 10 & 11; unavailable preserved at 20.
        self.assertEqual(p1["playlist"]["tracks"][10]["providerId"], "DUP_VID")
        self.assertEqual(p1["playlist"]["tracks"][11]["providerId"], "DUP_VID")
        self.assertEqual(p1["playlist"]["tracks"][20]["playability"], "METADATA_ONLY")

        # Disk cache must not contain feedbackTokens.
        for disk_file in Path(self.tmpdir.name).glob("*.json"):
            content = disk_file.read_text(encoding="utf-8")
            self.assertNotIn("SECRET_FEEDBACK_TOKEN", content)

    def test_home_and_explore_are_independent_and_cache_separately(self) -> None:
        self.fake_yt.fail_explore = RuntimeError("explore offline")
        home = catalog_mod.execute_get_home(limit=8)
        self.assertEqual(home["cacheStatus"], "MISS")
        self.assertEqual(len(home["sections"]), 1)
        self.assertEqual(home["sections"][0]["title"], "Quick picks")

        with self.assertRaises(Exception):
            catalog_mod.execute_get_explore()

        # Backward-compatible combined feed still returns Home sections even when Explore fails.
        feed = catalog_mod.execute_get_home_feed(limit=8)
        self.assertEqual(len(feed["sections"]), 1)
        self.assertEqual(self.fake_yt.home_calls, [8])

    def test_home_and_search_run_concurrently_without_global_lock_deadlock(self) -> None:
        self.fake_yt.barrier = threading.Barrier(2)
        errors = []
        home_out = []
        search_out = []

        def run_home():
            try:
                home_out.append(catalog_mod.execute_get_home(limit=8))
            except Exception as exc:
                errors.append(exc)

        def run_search():
            try:
                search_out.append(search_mod.execute_search("test query", provider="ytmusic", limit=5))
            except Exception as exc:
                errors.append(exc)

        t1 = threading.Thread(target=run_home)
        t2 = threading.Thread(target=run_search)
        t1.start()
        t2.start()
        t1.join(timeout=5.0)
        t2.join(timeout=5.0)

        self.assertFalse(t1.is_alive(), "Home thread deadlocked!")
        self.assertFalse(t2.is_alive(), "Search thread deadlocked!")
        self.assertEqual(errors, [])
        self.assertEqual(len(home_out), 1)
        self.assertEqual(len(search_out), 1)

    def test_cold_start_home_first_does_not_deadlock(self) -> None:
        search_mod.reset_ytmusic_clients()
        with mock.patch("ytmusicapi.YTMusic", return_value=self.fake_yt):
            out = []
            errors = []

            def run():
                try:
                    out.append(catalog_mod.execute_get_home(limit=8))
                except Exception as exc:
                    errors.append(exc)

            t = threading.Thread(target=run)
            t.start()
            t.join(timeout=5.0)
            self.assertFalse(t.is_alive(), "Cold-start Home deadlocked!")
            self.assertEqual(errors, [])
            self.assertEqual(len(out), 1)

    def test_search_caches_in_memory_only_and_counts_endpoint(self) -> None:
        r1 = search_mod.execute_search("dreamy synth", provider="ytmusic", limit=5)
        r2 = search_mod.execute_search("dreamy synth", provider="ytmusic", limit=5)
        self.assertEqual(r1["cacheStatus"], "MISS")
        self.assertEqual(r2["cacheStatus"], "FRESH")
        self.assertEqual(len(self.fake_yt.search_calls), 1)
        # Search must stay in-memory only (0 disk files).
        self.assertEqual(list(Path(self.tmpdir.name).glob("*.json")), [])
        stats = self.cache.stats()
        self.assertEqual(stats["requestsByEndpoint"].get("ytmusic.search"), 1)

    def test_transient_transport_retry_once_and_never_retries_429(self) -> None:
        calls = 0

        class FlakyYT(FakeYTMusic):
            def get_artist(self, artist_id: str):
                nonlocal calls
                calls += 1
                if calls == 1:
                    raise TimeoutError("temporary socket timeout")
                return super().get_artist(artist_id)

        search_mod._ytmusic_client = FlakyYT()
        with mock.patch("time.sleep"):
            art = catalog_mod.execute_get_artist("UC_FLAKY")
        self.assertEqual(calls, 2)
        self.assertEqual(art["artist"]["name"], "Artist UC_FLAKY")
        self.assertEqual(self.cache.stats()["transportRetries"], 1)

        rl_calls = 0

        class RateLimitedYT(FakeYTMusic):
            def get_artist(self, artist_id: str):
                nonlocal rl_calls
                rl_calls += 1
                raise RuntimeError("HTTP 429 Too Many Requests")

        search_mod._ytmusic_client = RateLimitedYT()
        with self.assertRaises(Exception) as ctx:
            catalog_mod.execute_get_artist("UC_RL")
        self.assertEqual(type(ctx.exception).__name__, "RateLimitError")
        self.assertEqual(rl_calls, 1)

    def test_debug_metrics_envelope_excludes_urls_and_tokens(self) -> None:
        catalog_mod.execute_get_home(limit=8)
        payload = json.loads(bridge_mod.get_debug_metrics())
        self.assertTrue(payload["ok"])
        self.assertIn("metadata", payload)
        self.assertIn("stream", payload)
        serialized = json.dumps(payload)
        self.assertNotIn("googlevideo", serialized)
        self.assertNotIn("SECRET", serialized)


if __name__ == "__main__":
    unittest.main()
