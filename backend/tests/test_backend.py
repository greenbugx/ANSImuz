import os
import sys
import unittest
from unittest.mock import MagicMock, patch

# Ensure backend directory is in sys.path
BACKEND_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
if BACKEND_DIR not in sys.path:
    sys.path.insert(0, BACKEND_DIR)


class TestBackendImports(unittest.TestCase):
    def test_backend_modules_import_cleanly(self):
        from artwork import thumbnails
        import bridge
        from providers import lyrics, spotify, ytmusic

        self.assertIsNotNone(bridge)
        self.assertIsNotNone(spotify)
        self.assertIsNotNone(ytmusic)
        self.assertIsNotNone(lyrics)
        self.assertIsNotNone(thumbnails)

    def test_spotify_provider_lazy_initializes_ytmusic(self):
        from providers.spotify import spotify

        # Reset global state for testing
        spotify._ytmusic = None
        self.assertIsNone(spotify._ytmusic, "_ytmusic must be None at import time")

        # Calling _get_ytmusic lazily instantiates it
        with patch("providers.spotify.spotify.YTMusic") as mock_ytm:
            instance = mock_ytm.return_value
            client = spotify._get_ytmusic()
            self.assertEqual(client, instance)
            self.assertEqual(spotify._ytmusic, instance)

        # Subsequent call reuses the lazy instance
        client2 = spotify._get_ytmusic()
        self.assertEqual(client2, instance)


class TestBridgeSmoke(unittest.TestCase):
    def test_bridge_resolve_playable_preserves_resolved_track(self):
        import bridge

        track = {
            "title": "Already Resolved",
            "artist": "Artist",
            "stream_url": "https://music.youtube.com/watch?v=123",
        }
        res = bridge.resolve_playable(track)
        self.assertEqual(res["stream_url"], "https://music.youtube.com/watch?v=123")

    @patch("bridge.spotify.search")
    @patch("bridge.ytmusic.search")
    def test_bridge_search_music_routing(self, mock_yt_search, mock_sp_search):
        import bridge

        mock_sp_search.return_value = [{"title": "Sp Track"}]
        mock_yt_search.return_value = [{"title": "Yt Track"}]

        sp_res = bridge.search_music("test", provider="spotify")
        self.assertEqual(sp_res, [{"title": "Sp Track"}])
        mock_sp_search.assert_called_once_with("test")

        yt_res = bridge.search_music("test", provider="ytmusic")
        self.assertEqual(yt_res, [{"title": "Yt Track"}])
        mock_yt_search.assert_called_once_with("test")

    @patch("bridge._get_lyrics")
    def test_bridge_get_lyrics_routing(self, mock_get_lyrics):
        import bridge

        mock_get_lyrics.return_value = {"provider": "lrc.red", "sync_type": "word"}
        res = bridge.get_lyrics({"title": "Test Song"})
        self.assertEqual(res, {"provider": "lrc.red", "sync_type": "word"})

        fetch_res = bridge.fetch_lyrics({"title": "Test Song"})
        self.assertEqual(fetch_res, {"provider": "lrc.red", "sync_type": "word"})
        self.assertEqual(mock_get_lyrics.call_count, 2)


class TestSpotifyResolutionErrorReporting(unittest.TestCase):
    def test_resolve_missing_required_fields(self):
        from providers.spotify import spotify

        with self.assertRaises(ValueError) as ctx:
            spotify.resolve_playable({})
        self.assertIn("spotify_id", str(ctx.exception))

        with self.assertRaises(ValueError) as ctx:
            spotify.resolve_playable({"spotify_id": "sp123"})
        self.assertIn("title", str(ctx.exception))

    @patch("providers.spotify.spotify._get_ytmusic")
    def test_resolve_reports_diagnostic_rejection_reason(self, mock_get_yt):
        from providers.spotify import spotify

        mock_yt = MagicMock()
        mock_get_yt.return_value = mock_yt

        # Candidate returned has duration mismatch and version conflict
        mock_yt.search.return_value = [
            {
                "videoId": "yt_remix",
                "title": "Song Title (Remix)",
                "artists": [{"name": "Different Artist"}],
                "duration": "10:00",
                "duration_seconds": 600,
            }
        ]

        track = {
            "spotify_id": "sp_test_id_unique",
            "title": "Song Title",
            "artist": "Original Artist",
            "artists": ["Original Artist"],
            "duration_ms": 180000,  # 3 minutes
        }

        with self.assertRaises(LookupError) as ctx:
            spotify.resolve_playable(track)

        err_msg = str(ctx.exception)
        self.assertIn("No confident YouTube Music match", err_msg)
        # Verify improved diagnostic details were reported
        self.assertTrue(
            "version conflict" in err_msg or "duration" in err_msg or "Reason:" in err_msg,
            f"Expected diagnostic details in error, got: {err_msg}",
        )

    @patch("providers.spotify.spotify._get_ytmusic")
    def test_resolve_handles_all_search_attempts_raising_exceptions(self, mock_get_yt):
        from providers.spotify import spotify

        mock_yt = MagicMock()
        mock_get_yt.return_value = mock_yt
        mock_yt.search.side_effect = RuntimeError("Network connection unreachable")

        track = {
            "spotify_id": "sp_fail_queries_all",
            "title": "Unreachable Track",
            "artist": "Artist",
            "artists": ["Artist"],
            "duration_ms": 200000,
        }

        with self.assertRaises(LookupError) as ctx:
            spotify.resolve_playable(track)

        err_msg = str(ctx.exception)
        self.assertIn("No confident YouTube Music match", err_msg)
        self.assertIn("Search errors:", err_msg)
        self.assertIn("Network connection unreachable", err_msg)

class TestProviderErrorClassification(unittest.TestCase):
    def test_error_hierarchy(self):
        from exceptions import (
            AuthenticationError,
            NetworkError,
            ProviderError,
            RateLimitError,
            TrackNotFoundError,
        )

        self.assertTrue(issubclass(NetworkError, ProviderError))
        self.assertTrue(issubclass(RateLimitError, ProviderError))
        self.assertTrue(issubclass(AuthenticationError, ProviderError))
        self.assertTrue(issubclass(TrackNotFoundError, ProviderError))
        self.assertTrue(issubclass(TrackNotFoundError, LookupError))

    def test_classify_network_error_with_chaining(self):
        from exceptions import NetworkError, classify_error

        orig = ConnectionResetError("Connection reset by peer")
        try:
            raise classify_error("Spotify search", orig) from orig
        except NetworkError as err:
            self.assertIs(err.__cause__, orig)
            self.assertIn("network connection error", str(err))

    def test_classify_rate_limit_error_with_chaining(self):
        from exceptions import RateLimitError, classify_error

        orig = RuntimeError("HTTP 429 Too Many Requests")
        try:
            raise classify_error("YT Music search", orig) from orig
        except RateLimitError as err:
            self.assertIs(err.__cause__, orig)
            self.assertIn("rate limit exceeded", str(err))

    def test_classify_authentication_error_with_chaining(self):
        from exceptions import AuthenticationError, classify_error

        orig = RuntimeError("HTTP 401 Unauthorized")
        try:
            raise classify_error("Provider call", orig) from orig
        except AuthenticationError as err:
            self.assertIs(err.__cause__, orig)
            self.assertIn("authentication failed", str(err))

    @patch("providers.spotify.spotify.SpotifyClient")
    def test_spotify_search_raises_chained_network_error(self, mock_client_cls):
        from exceptions import NetworkError
        from providers.spotify import spotify

        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client.search.side_effect = ConnectionRefusedError("Connection refused by peer")
        mock_client_cls.return_value = mock_client

        with self.assertRaises(NetworkError) as ctx:
            spotify.search("test song")
        self.assertIsInstance(ctx.exception.__cause__, ConnectionRefusedError)

    @patch("providers.ytmusic.ytmusic.YTMusic")
    def test_ytmusic_search_raises_chained_network_error(self, mock_yt_cls):
        from exceptions import NetworkError
        from providers.ytmusic import ytmusic

        mock_yt = MagicMock()
        mock_yt.search.side_effect = TimeoutError("Socket timed out")
        mock_yt_cls.return_value = mock_yt

        with self.assertRaises(NetworkError) as ctx:
            ytmusic.search("test song")
        self.assertIsInstance(ctx.exception.__cause__, TimeoutError)

    @patch("bridge.spotify.search")
    def test_bridge_search_music_propagates_provider_error(self, mock_sp_search):
        import bridge
        from exceptions import RateLimitError

        mock_sp_search.side_effect = RateLimitError("Spotify rate limit exceeded")

        with self.assertRaises(RateLimitError):
            bridge.search_music("test", provider="spotify")

class TestArtworkThumbnails(unittest.TestCase):
    def test_cache_path_calculation(self):
        from artwork import thumbnails

        path = thumbnails.cache_path("https://img.youtube.com/vi/abc/hqdefault.jpg")
        self.assertTrue(path.endswith(".img"))
        self.assertIn("ansimuz", path)

    def test_is_gray_placeholder(self):
        from PIL import Image, ImageDraw
        from artwork import thumbnails

        gray_img = Image.new("RGB", (120, 90), (128, 128, 128))
        self.assertTrue(thumbnails._is_gray_placeholder(gray_img))

        bw_img = Image.new("RGB", (240, 240), (20, 20, 20))
        ImageDraw.Draw(bw_img).rectangle([0, 0, 120, 240], fill=(235, 235, 235))
        self.assertFalse(thumbnails._is_gray_placeholder(bw_img))

        l_mode_bw = bw_img.convert("L")
        self.assertFalse(thumbnails._is_gray_placeholder(l_mode_bw))

        color_img = Image.new("RGB", (120, 90), (255, 0, 0))
        self.assertFalse(thumbnails._is_gray_placeholder(color_img))


class TestStandardizedTrackMetadata(unittest.TestCase):
    @patch("providers.ytmusic.ytmusic.YTMusic")
    def test_ytmusic_standardized_metadata_with_and_without_art(self, mock_yt_cls):
        from providers.ytmusic import ytmusic

        mock_yt = MagicMock()
        mock_yt_cls.return_value = mock_yt
        mock_yt.search.return_value = [
            {
                "videoId": "vid_full",
                "title": "Night Falls",
                "artists": [{"name": "Jody Wisternoff"}, {"name": "Booka Shade"}],
                "album": {"name": "Night Falls Album"},
                "duration": "4:20",
                "duration_seconds": 260,
                "thumbnails": [
                    {"url": "https://img.example.com/small.jpg", "width": 100, "height": 100},
                    {"url": "https://img.example.com/large.jpg", "width": 500, "height": 500},
                ],
            },
            {
                "videoId": "vid_no_art",
                "title": "No Art Track",
                "artists": [{"name": "Solo Artist"}],
                "album": "Single Album",
                "duration": "3:15",
                "thumbnails": [],
            },
            {
                "videoId": None,
                "title": "Missing Video ID",
                "artists": [],
                "album": None,
                "thumbnails": [],
            },
        ]

        tracks = ytmusic.search("night falls")
        self.assertEqual(len(tracks), 3)

        # Full track
        t1 = tracks[0]
        self.assertEqual(t1["provider"], "ytmusic")
        self.assertEqual(t1["track_id"], "vid_full")
        self.assertEqual(t1["title"], "Night Falls")
        self.assertEqual(t1["artist"], "Jody Wisternoff, Booka Shade")
        self.assertEqual(t1["album"], "Night Falls Album")
        self.assertEqual(t1["art_url"], "https://img.youtube.com/vi/vid_full/maxresdefault.jpg")
        self.assertEqual(t1["stream_url"], "https://youtube.com/watch?v=vid_full")
        self.assertEqual(t1["duration_ms"], 260000)

        # Track with no artwork from search (falls back to maxresdefault or None)
        t2 = tracks[1]
        self.assertEqual(t2["provider"], "ytmusic")
        self.assertEqual(t2["track_id"], "vid_no_art")
        self.assertEqual(t2["album"], "Single Album")
        self.assertEqual(t2["art_url"], "https://img.youtube.com/vi/vid_no_art/maxresdefault.jpg")
        self.assertEqual(t2["duration_ms"], 195000)

        # Track with no video_id and no artwork
        t3 = tracks[2]
        self.assertEqual(t3["provider"], "ytmusic")
        self.assertIsNone(t3["track_id"])
        self.assertIsNone(t3["album"])
        self.assertIsNone(t3["art_url"])
        self.assertIsNone(t3["stream_url"])
        self.assertIsNone(t3["duration_ms"])

    @patch("providers.spotify.spotify.SpotifyClient")
    def test_spotify_standardized_metadata_with_and_without_art(self, mock_client_cls):
        from providers.spotify import spotify

        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client_cls.return_value = mock_client

        # Mock track objects returned by spotify_scraper
        artist_a = MagicMock()
        artist_a.name = "Artist A"
        album_a = MagicMock()
        album_a.name = "Album A"

        item_full = MagicMock()
        item_full.name = "Spotify Track"
        item_full.id = "sp_123"
        item_full.url = "https://open.spotify.com/track/sp_123"
        item_full.duration_ms = 180000
        item_full.artists = [artist_a]
        item_full.album = album_a
        item_full.images = [
            {"url": "https://i.scdn.co/image/large", "width": 640, "height": 640},
            {"url": "https://i.scdn.co/image/small", "width": 300, "height": 300},
        ]

        artist_b = MagicMock()
        artist_b.name = "Artist B"

        item_no_art = MagicMock()
        item_no_art.name = "No Art Track"
        item_no_art.id = "sp_456"
        item_no_art.url = "https://open.spotify.com/track/sp_456"
        item_no_art.duration_ms = 120000
        item_no_art.artists = [artist_b]
        item_no_art.album = None
        item_no_art.images = []

        response = MagicMock()
        response.tracks = [item_full, item_no_art]
        mock_client.search.return_value = response

        tracks = spotify.search("spotify track")
        self.assertEqual(len(tracks), 2)

        t1 = tracks[0]
        self.assertEqual(t1["provider"], "spotify")
        self.assertEqual(t1["track_id"], "sp_123")
        self.assertEqual(t1["title"], "Spotify Track")
        self.assertEqual(t1["artist"], "Artist A")
        self.assertEqual(t1["album"], "Album A")
        self.assertEqual(t1["art_url"], "https://i.scdn.co/image/large")
        self.assertIsNone(t1["stream_url"])  # lazy resolution

        t2 = tracks[1]
        self.assertEqual(t2["provider"], "spotify")
        self.assertEqual(t2["track_id"], "sp_456")
        self.assertEqual(t2["title"], "No Art Track")
        self.assertIsNone(t2["album"])
        self.assertIsNone(t2["art_url"])
        self.assertIsNone(t2["stream_url"])


class TestPlaylistExtraction(unittest.TestCase):
    def test_youtube_playlist_url_normalization(self):
        from providers.ytdlp import resolver

        url1, host1 = resolver.normalize_youtube_playlist_url(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLtest123"
        )
        self.assertEqual(url1, "https://www.youtube.com/playlist?list=PLtest123")
        self.assertEqual(host1, "www.youtube.com")

        url2, host2 = resolver.normalize_youtube_playlist_url(
            "music.youtube.com/playlist?list=OLAK5uy_abc"
        )
        self.assertEqual(url2, "https://music.youtube.com/playlist?list=OLAK5uy_abc")
        self.assertEqual(host2, "music.youtube.com")

        url3, _ = resolver.normalize_youtube_playlist_url(
            "https://www.youtube.com/watch?v=seedVid1234&list=RDseedVid1234"
        )
        self.assertEqual(url3, "https://www.youtube.com/watch?v=seedVid1234&list=RDseedVid1234")

        url4, host4 = resolver.normalize_youtube_playlist_url(
            "http://www.youtube.com/playlist?list=PLhttp123"
        )
        self.assertEqual(url4, "https://www.youtube.com/playlist?list=PLhttp123")
        self.assertEqual(host4, "www.youtube.com")

        with self.assertRaises(ValueError):
            resolver.normalize_youtube_playlist_url("https://www.youtube.com/watch?v=dQw4w9WgXcQ")

    @patch("providers.ytdlp.resolver._create_ydl")
    def test_youtube_flat_playlist_filters_unavailable_entries(self, mock_create_ydl):
        from providers.ytdlp import resolver

        mock_ydl = MagicMock()
        mock_ydl.__enter__.return_value = mock_ydl
        mock_ydl.extract_info.return_value = {
            "title": "Coding Mix",
            "entries": [
                {
                    "id": "vid_001",
                    "title": "First Song",
                    "uploader": "Artist One - Topic",
                    "duration": 185,
                    "thumbnails": [{"url": "https://img.example.com/1.jpg", "width": 480, "height": 360}],
                },
                {
                    "id": "vid_deleted",
                    "title": "[Deleted video]",
                },
                {
                    "id": "vid_private",
                    "title": "[Private video]",
                },
                None,
                {
                    "id": "vid_002",
                    "url": "https://music.youtube.com/watch?v=vid_002",
                    "title": "Second Song",
                    "artists": [{"name": "Artist Two"}],
                    "duration": 210,
                    "thumbnails": [
                        {
                            "url": "https://i.ytimg.com/vi/vid_002/hqdefault.jpg?sqp=-oaymwEcCNACELwB",
                            "width": 336,
                            "height": 188,
                        }
                    ],
                },
            ],
        }
        mock_create_ydl.return_value = mock_ydl

        res = resolver.resolve_playlist("https://music.youtube.com/playlist?list=PLabc")
        self.assertEqual(res["provider"], "youtube")
        self.assertEqual(res["title"], "Coding Mix")
        self.assertEqual(len(res["tracks"]), 2)

        t1, t2 = res["tracks"]
        self.assertEqual(t1["track_id"], "vid_001")
        self.assertEqual(t1["artist"], "Artist One")
        self.assertEqual(t1["stream_url"], "https://music.youtube.com/watch?v=vid_001")
        self.assertEqual(t1["duration_ms"], 185000)
        self.assertEqual(t1["art_url"], "https://img.example.com/1.jpg")

        self.assertEqual(t2["track_id"], "vid_002")
        self.assertEqual(t2["artist"], "Artist Two")
        self.assertEqual(t2["art_url"], "https://img.youtube.com/vi/vid_002/maxresdefault.jpg")
        self.assertEqual(t2["art_url"], "https://img.youtube.com/vi/vid_002/maxresdefault.jpg")

    def test_spotify_collection_url_normalization(self):
        from exceptions import AuthenticationError
        from providers.spotify import spotify

        self.assertEqual(
            spotify.normalize_collection_url(
                "https://open.spotify.com/intl-en/playlist/37i9dQZF1DXcBWIGoYBM5M?si=xyz"
            ),
            ("playlist", "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
        )
        self.assertEqual(
            spotify.normalize_collection_url(
                "https://open.spotify.com/user/testuser/playlist/37i9dQZF1DXcBWIGoYBM5M"
            ),
            ("playlist", "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
        )
        self.assertEqual(
            spotify.normalize_collection_url("spotify:album:4aawyAB9vmqN3uQ7FjRGTy"),
            ("album", "https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"),
        )
        with self.assertRaises(AuthenticationError):
            spotify.normalize_collection_url("https://open.spotify.com/collection/tracks")
        with self.assertRaises(ValueError):
            spotify.normalize_collection_url("https://open.spotify.com/track/12345")

    @patch("providers.spotify.spotify.SpotifyClient")
    def test_spotify_playlist_and_album_extraction(self, mock_client_cls):
        from providers.spotify import spotify

        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client_cls.return_value = mock_client

        artist = MagicMock()
        artist.name = "Artist Sp"

        track_ok = MagicMock()
        track_ok.id = "sp_track_1"
        track_ok.name = "Playlist Track"
        track_ok.url = "https://open.spotify.com/track/sp_track_1"
        track_ok.duration_ms = 200000
        track_ok.artists = [artist]
        track_ok.album = None
        track_ok.images = []

        track_local = MagicMock()
        track_local.id = None
        track_local.name = "Local Song"

        playlist_entry_ok = MagicMock()
        playlist_entry_ok.track = track_ok
        playlist_entry_local = MagicMock()
        playlist_entry_local.track = track_local

        playlist = MagicMock()
        playlist.name = "My Spotify Playlist"
        playlist.images = [{"url": "https://i.scdn.co/image/cover", "width": 640, "height": 640}]
        playlist.tracks = [playlist_entry_ok, playlist_entry_local]
        mock_client.get_playlist.return_value = playlist

        res = spotify.extract_playlist(
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
        )
        self.assertEqual(res["provider"], "spotify")
        self.assertEqual(res["title"], "My Spotify Playlist")
        self.assertEqual(len(res["tracks"]), 1)
        self.assertEqual(res["tracks"][0]["spotify_id"], "sp_track_1")
        self.assertEqual(res["tracks"][0]["art_url"], "https://i.scdn.co/image/cover")
        self.assertIsNone(res["tracks"][0]["stream_url"])

        album = MagicMock()
        album.name = "Album Name"
        album.images = [{"url": "https://i.scdn.co/image/album", "width": 640, "height": 640}]
        album.tracks = [track_ok]
        mock_client.get_album.return_value = album

        album_res = spotify.extract_playlist(
            "https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"
        )
        self.assertEqual(album_res["title"], "Album Name")
        self.assertEqual(album_res["tracks"][0]["album"], "Album Name")
        self.assertEqual(album_res["tracks"][0]["art_url"], "https://i.scdn.co/image/album")

    @patch("bridge.ytdlp.resolve_playlist")
    @patch("bridge.spotify.extract_playlist")
    def test_bridge_playlist_routing(self, mock_sp_pl, mock_yt_pl):
        import bridge

        mock_sp_pl.return_value = {"provider": "spotify", "title": "S", "tracks": []}
        mock_yt_pl.return_value = {"provider": "youtube", "title": "Y", "tracks": []}

        self.assertEqual(
            bridge.classify_playlist_url("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
            "spotify",
        )
        self.assertEqual(
            bridge.classify_playlist_url("https://music.youtube.com/playlist?list=PLabc"),
            "youtube",
        )
        self.assertIsNone(bridge.classify_playlist_url("random text query"))

        bridge.fetch_playlist("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        mock_sp_pl.assert_called_once()

        bridge.fetch_playlist("https://www.youtube.com/playlist?list=PLabc")
        mock_yt_pl.assert_called_once()


class TestSingleTrackUrlExtraction(unittest.TestCase):
    def test_spotify_track_url_normalization(self):
        from exceptions import AuthenticationError
        from providers.spotify import spotify

        self.assertEqual(
            spotify.normalize_track_url(
                "https://open.spotify.com/intl-en/track/4cOdK2wGLETKBW3PvgPWqT?si=abc"
            ),
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
        )
        self.assertEqual(
            spotify.normalize_track_url("spotify:track:4cOdK2wGLETKBW3PvgPWqT"),
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
        )
        with self.assertRaises(ValueError):
            spotify.normalize_track_url("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        with self.assertRaises(AuthenticationError):
            spotify.normalize_track_url("https://open.spotify.com/collection/tracks")

    @patch("providers.spotify.spotify.SpotifyClient")
    def test_spotify_extract_track(self, mock_client_cls):
        from providers.spotify import spotify

        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client_cls.return_value = mock_client

        artist = MagicMock()
        artist.name = "Rick Astley"
        album = MagicMock()
        album.name = "Whenever You Need Somebody"

        track = MagicMock()
        track.id = "4cOdK2wGLETKBW3PvgPWqT"
        track.name = "Never Gonna Give You Up"
        track.url = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"
        track.duration_ms = 213573
        track.artists = [artist]
        track.album = album
        track.images = [{"url": "https://i.scdn.co/image/rick", "width": 640, "height": 640}]
        mock_client.get_track.return_value = track

        res = spotify.extract_track("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=123")
        mock_client.get_track.assert_called_once_with(
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"
        )
        self.assertEqual(res["provider"], "spotify")
        self.assertEqual(res["spotify_id"], "4cOdK2wGLETKBW3PvgPWqT")
        self.assertEqual(res["title"], "Never Gonna Give You Up")
        self.assertEqual(res["artist"], "Rick Astley")
        self.assertEqual(res["album"], "Whenever You Need Somebody")
        self.assertIsNone(res["stream_url"])

    def test_youtube_track_url_normalization(self):
        from providers.ytdlp import resolver

        self.assertEqual(
            resolver.normalize_youtube_track_url("https://youtu.be/dQw4w9WgXcQ?t=10"),
            ("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "www.youtube.com", "dQw4w9WgXcQ"),
        )
        self.assertEqual(
            resolver.normalize_youtube_track_url("music.youtube.com/watch?v=dQw4w9WgXcQ"),
            ("https://music.youtube.com/watch?v=dQw4w9WgXcQ", "music.youtube.com", "dQw4w9WgXcQ"),
        )
        self.assertEqual(
            resolver.normalize_youtube_track_url("https://www.youtube.com/shorts/shortId123"),
            ("https://www.youtube.com/watch?v=shortId123", "www.youtube.com", "shortId123"),
        )
        with self.assertRaises(ValueError):
            resolver.normalize_youtube_track_url(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLabc"
            )

    @patch("providers.ytdlp.resolver._get_ydl")
    def test_youtube_resolve_track(self, mock_get_ydl):
        from providers.ytdlp import resolver

        mock_ydl = MagicMock()
        mock_ydl.extract_info.return_value = {
            "id": "dQw4w9WgXcQ",
            "title": "Rick Astley - Never Gonna Give You Up (Official Video)",
            "track": "Never Gonna Give You Up",
            "uploader": "Rick Astley - Topic",
            "album": "Whenever You Need Somebody",
            "duration": 213,
            "thumbnails": [{"url": "https://img.example.com/rick.jpg", "width": 640, "height": 480}],
        }
        mock_get_ydl.return_value = mock_ydl

        track = resolver.resolve_track("https://youtu.be/dQw4w9WgXcQ?si=1")
        mock_ydl.extract_info.assert_called_once_with(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            download=False,
        )
        self.assertEqual(track["provider"], "ytmusic")
        self.assertEqual(track["track_id"], "dQw4w9WgXcQ")
        self.assertEqual(track["title"], "Never Gonna Give You Up")
        self.assertEqual(track["artist"], "Rick Astley")
        self.assertEqual(track["album"], "Whenever You Need Somebody")
        self.assertEqual(track["stream_url"], "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        self.assertEqual(track["duration_ms"], 213000)

    @patch("bridge.ytmusic.search")
    @patch("bridge.spotify.search")
    @patch("bridge.ytdlp.resolve_track")
    @patch("bridge.spotify.extract_track")
    def test_bridge_search_music_routes_single_track_urls(
        self, mock_sp_track, mock_yt_track, mock_sp_search, mock_yt_search
    ):
        import bridge

        mock_sp_track.return_value = {"title": "Sp Song", "provider": "spotify"}
        mock_yt_track.return_value = {"title": "Yt Song", "provider": "ytmusic"}
        mock_sp_search.return_value = [{"title": "Sp Search"}]
        mock_yt_search.return_value = [{"title": "Yt Search"}]

        res_sp = bridge.search_music("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", "ytmusic")
        self.assertEqual(res_sp, [{"title": "Sp Song", "provider": "spotify"}])
        mock_sp_track.assert_called_once()
        mock_yt_search.assert_not_called()

        res_yt = bridge.search_music("https://youtu.be/dQw4w9WgXcQ", "spotify")
        self.assertEqual(res_yt, [{"title": "Yt Song", "provider": "ytmusic"}])
        mock_yt_track.assert_called_once()
        mock_sp_search.assert_not_called()

        res_text = bridge.search_music("never gonna give you up", "ytmusic")
        self.assertEqual(res_text, [{"title": "Yt Search"}])
        mock_yt_search.assert_called_once_with("never gonna give you up")

    @patch("providers.ytmusic.ytmusic.prewarm_artwork_cache")
    @patch("providers.ytmusic.ytmusic.YTMusic")
    def test_ytmusic_search_caps_at_50_results_and_prewarms_artwork(
        self, mock_yt_cls, mock_prewarm
    ):
        from providers.ytmusic import ytmusic

        mock_yt = MagicMock()
        mock_yt_cls.return_value = mock_yt
        mock_yt.search.return_value = [
            {
                "videoId": f"vid_{i}",
                "title": f"Song {i}",
                "artists": [{"name": f"Artist {i}"}],
                "duration_seconds": 180,
            }
            for i in range(60)
        ]

        tracks = ytmusic.search("many songs")
        mock_yt.search.assert_called_once_with("many songs", filter="songs", limit=50)
        self.assertEqual(len(tracks), 50)
        self.assertEqual(tracks[0]["track_id"], "vid_0")
        self.assertEqual(tracks[49]["track_id"], "vid_49")
        mock_prewarm.assert_called_once_with(tracks)

    @patch("providers.spotify.spotify.SpotifyClient")
    def test_spotify_search_caps_at_50_results(self, mock_client_cls):
        from providers.spotify import spotify

        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client_cls.return_value = mock_client

        items = []
        for i in range(60):
            artist = MagicMock()
            artist.name = f"Artist {i}"
            item = MagicMock()
            item.name = f"Spotify Track {i}"
            item.id = f"sp_{i}"
            item.url = f"https://open.spotify.com/track/sp_{i}"
            item.duration_ms = 180000
            item.artists = [artist]
            item.album = None
            item.images = []
            items.append(item)

        response = MagicMock()
        response.tracks = items
        mock_client.search.return_value = response

        tracks = spotify.search("many spotify tracks")
        mock_client.search.assert_called_once_with(
            "many spotify tracks",
            types=("track",),
            limit=50,
        )
        self.assertEqual(len(tracks), 50)
        self.assertEqual(tracks[0]["track_id"], "sp_0")
        self.assertEqual(tracks[49]["track_id"], "sp_49")


if __name__ == "__main__":
    unittest.main()
