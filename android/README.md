# Android

This directory contains the Android implementation of ANSImuz. It reuses the existing Python YouTube resolver (`backend/providers/ytdlp`) through [Chaquopy](https://chaquo.com/chaquopy/) and executes `yt-dlp-ejs` JavaScript challenges using a packaged **QuickJS-NG `v0.18.0`** ARM64 Android executable (`libqjs.so`).

## Architecture

```text
Kotlin (MusicBackendClient on ansimuz-music-backend thread)
  -> Chaquopy (CPython 3.14.8)
  -> ansimuz.music.bridge (narrow JSON boundary)
  -> backend/exceptions.py + backend/providers/ytdlp/* (synced by Gradle)
  -> yt-dlp 2026.11.23 + yt-dlp-ejs 0.8.0
  -> QuickJS-NG v0.18.0 (applicationInfo.nativeLibraryDir/libqjs.so)
```

- **Chaquopy** provides the embedded CPython 3.14.8 runtime and Kotlin-to-Python bridge (`AnsimuzApplication.onCreate` starts it once per process).
- **Single source of truth:** Gradle's `syncBackendPythonSources` task packages `backend/exceptions.py` and `backend/providers/ytdlp/*.py` directly from the parent repository without duplicating resolver logic or bundling desktop-only providers (`spotify`, `ytmusic`, `lyrics`, `artwork`).
- **Pinned dependencies** (from `../requirements.lock`): `yt-dlp==2026.11.23`, `yt-dlp-ejs==0.8.0`, `requests==2.34.2`, `urllib3==2.8.0`, `certifi==2026.11.20`, `idna==3.20`, `charset-normalizer==3.5.3`.
- **Kotlin API boundary (`com.greenbugx.ansimuz.music.MusicBackendClient`):** Exposed lazily on `AnsimuzApplication.musicBackend`. Provides `initialize()`, `getStatus()`, `runSelfTest()`, and `resolveYouTubeStream(url, background = false)` asynchronously on the dedicated `ansimuz-music-backend` daemon executor. Signed stream URLs and HTTP headers are redacted in `ResolvedAudioStream.toString()` and never logged.

## Background Playback Service (Media3 `MediaSessionService`)

Android audio playback uses **AndroidX Media3 `1.11.1`** (`media3-exoplayer`, `media3-datasource`, and `media3-session`) inside `com.greenbugx.ansimuz.playback`:

```text
Application / Future ViewModel
  -> AnsimuzPlaybackController (MediaController via SessionToken, async)
  -> AnsimuzPlaybackService (MediaSessionService, foregroundServiceType="mediaPlayback")
       ├── single ExoPlayer (applicationContext, MUSIC / MEDIA, audio focus, becoming-noisy)
       ├── MediaSession (standard controls, metadata, DefaultMediaNotificationProvider)
       └── Media3PlaybackEngine (adapter attached to service-owned ExoPlayer)
            -> strict HTTPS URL & RFC header validation
            -> per-stream DefaultHttpDataSource.Factory (allowCrossProtocolRedirects = false)
            -> ProgressiveMediaSource.Factory (isolated HTTP headers)
```

- **Single authoritative owner:** `AnsimuzPlaybackService` creates, owns, and releases the single production `ExoPlayer` and `MediaSession`. `Media3PlaybackEngine` adapts an externally owned `ExoPlayer` and never creates or releases it on `release()`.
- **Controller separation:** `AnsimuzPlaybackController` connects asynchronously via `MediaController.Builder.buildAsync()` without blocking the main thread. Disconnecting or releasing a controller never stops or releases the service-owned `ExoPlayer`, allowing playback to survive Activity recreation, backgrounding, and screen lock.
- **Per-stream HTTP header isolation:** Same-UID custom session commands (`COMMAND_PLAY_RESOLVED_STREAM`, `COMMAND_STOP_AND_CLEAR`) submit `ResolvedAudioStream` payloads only from `controller.uid == Process.myUid()` (never external apps or the notification controller). Each `play(stream)` constructs a fresh `DefaultHttpDataSource.Factory` and `ProgressiveMediaSource.Factory` so headers never bleed across tracks.
- **Metadata & error consistency:** `MediaItem` / `MediaSession` metadata sets only fields actually provided by `ResolvedAudioStream` (`title`, `durationMs`, and `videoId` as `mediaId`; `artist`, `album`, and `artworkUri` remain unset). Redacted active-stream info and sanitized `PlaybackError` descriptors are published via `sessionExtras` so errors remain consistent across `ERROR -> IDLE` transitions and controller reconnects without exposing signed URLs or headers.
- **Foreground service, notification & lock screen:** Declares `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` with `android:foregroundServiceType="mediaPlayback"` and `android:exported="true"`. Uses Media3's built-in `DefaultMediaNotificationProvider` for notification and lock-screen controls (no custom notification UI). On Android 13+ (`targetSdk = 35` / API 36), `MediaSession` / lock-screen / system media controls function without forcing a `POST_NOTIFICATIONS` prompt; status-bar notification display follows standard OS notification permission rules.
- **Lifecycle:** `onTaskRemoved()` keeps the service running during active playback and calls `pauseAllPlayersAndStopSelf()` when idle, paused, or ended. `onDestroy()` detaches `Media3PlaybackEngine`, releases `MediaSession`, and releases `ExoPlayer`. Audio focus and Bluetooth/headset disconnect (`setHandleAudioBecomingNoisy(true)`) use Media3's built-in handling.
- **Current scope:** Single-track and in-memory queue background playback service. Persistent queue storage, playlists, lyrics, artwork downloading, and the full Compose player UI are not yet implemented.

## In-Memory Playback Queue

The service owns an in-memory `PlaybackQueueManager` (`com.greenbugx.ansimuz.playback`) with immutable models (`QueueEntry`, `QueueSnapshot`, `RepeatMode`, `QueueTrackMetadata`):

- **Identity vs. source URL:** Each `QueueEntry` has a unique `queueId` (allowing duplicate media entries independently), optional `mediaId`/display metadata, and the original `sourceUrl` used for on-demand resolution. Temporary signed stream URLs, cookies, and HTTP headers are never stored in queue entries or `QueueSnapshot` (and `QueueEntry.toString()` redacts `sourceUrl`).
- **Queue mutations:** Supports `replaceQueue`, `addQueueEntry`, `addQueueEntries`, `insertQueueEntry`, `removeQueueEntry`, `moveQueueEntry`, `clearQueue`, `skipToQueueEntry`, `skipToQueueIndex`, and `playCurrentQueueEntry` through trusted same-UID custom session commands. Current selection is tracked by `queueId` so edits before/around the current entry preserve identity.
- **Navigation, repeat & shuffle:** `AnsimuzPlaybackService` wraps the single `ExoPlayer` in a lightweight `ForwardingPlayer` (`QueueForwardingPlayer`) exposing standard Media3 `COMMAND_SEEK_TO_NEXT`, `COMMAND_SEEK_TO_PREVIOUS`, `COMMAND_SET_SHUFFLE_MODE`, and `COMMAND_SET_REPEAT_MODE` to `MediaController`, notifications, lock-screen controls, and Bluetooth buttons.
  - **Previous:** Restarts the current track when playback position exceeds `3,000 ms`; otherwise steps to the previous entry (wrapping under `RepeatMode.ALL`).
  - **Repeat modes:** `OFF` stops at queue end; `ONE` replays on natural EOF (manual Next still steps forward); `ALL` wraps across boundaries.
  - **Shuffle:** Fisher-Yates cycle anchored on the current track so enabling shuffle preserves the active entry and avoids immediate repetition or duplicates within a cycle. Original `entries` order is preserved and restored when shuffle is disabled. Newly added entries are inserted randomly after the current shuffle position. Multi-cycle shuffle history is not retained.
- **On-demand resolution & stale protection:** `BackendStreamResolver` lazily initializes `MusicBackendClient` and resolves only the entry about to play (never the whole queue). Monotonic `resolveGeneration` plus cooperative `CompletableFuture.cancel(true)` ensures late results from skipped, removed, or destroyed requests never replace a newer selection.
- **Bounded expired-stream recovery:** Retries stream resolution at most **once** per queue-entry selection when ExoPlayer reports HTTP `403`/`410` and `ResolvedAudioStream.expiresAtEpochSeconds` indicates expiration (within 30s or past). Non-expired failures surface immediately as sanitized `PlaybackError`s.
- **Controller API:** `AnsimuzPlaybackController` exposes async queue methods returning `CompletableFuture<Unit>` (failing immediately with `IllegalStateException` when disconnected) and immutable `QueueSnapshot` updates via `QueueListener` / `queueSnapshot()`. Reconnecting restores the latest service-owned queue and playback state from `sessionExtras`.
- **Known limitations:** Very large queues (multi-thousand entries) would exceed Android Binder's 1 MB `sessionExtras` limit and would require paged transport in a future milestone.

## Persistent Playback Queue & State Restoration

`AnsimuzPlaybackService` persists and restores the user's queue and session state across service recreation and Android process death using `AtomicJsonQueueStore` (`PlaybackQueuePersistence.kt`) on a dedicated single-thread daemon executor (`ansimuz-queue-store`):

- **Storage approach & format:** Zero-dependency versioned atomic JSON (`schemaVersion = 1`) stored in app-private storage at `filesDir/playback_state/queue_snapshot.json` (`allowBackup="false"` in `AndroidManifest.xml`), compatible with Android API 24+. Writes go to a sibling `.tmp` file, call `fd.sync()`, and atomically rename into place (with backup fallback for older filesystems). Bounded at `500` entries / `2 MiB` max.
- **Stored fields:** `schemaVersion`, `savedAtEpochMs`, monotonic `snapshotSeq`, `entries` (in original order: `queueId`, original `sourceUrl`, `mediaId`, `title`, `artist`, `album`, `durationMs`, HTTPS `artworkUri`), `currentQueueId`, `positionMs` (bound strictly to `currentQueueId`), `repeatMode`, `shuffleEnabled`, `shuffleOrder`, `shuffleIndex`, and sanitized `lastPlaybackState` (`PLAYING`/`BUFFERING`/`READY` sanitized to `PAUSED`).
- **Deliberately excluded:** Temporary signed audio stream URLs (`googlevideo.com`/`gvt1.com` and signed query parameters like `expire`/`signature`/`sig`/`token` are actively rejected), HTTP headers, cookies, authorization values, `ExoPlayer` instances, `MediaSource` objects, and in-flight requests.
- **Write & position policy:** High-impact mutations (`replaceQueue`, `clearQueue`, `onTaskRemoved`, `onDestroy`) persist immediately; incremental mutations and meaningful state transitions debounce at `400 ms`; periodic active-playback position checkpoints run every `10 s` (skipping writes when position changed by `< 1 s`). A monotonic `snapshotSeq` ensures older writes never overwrite newer snapshots.
- **Restoration & resume behavior:** On `onCreate()`, the service loads and validates the snapshot asynchronously without blocking startup or auto-playing audio. Restored state is published via `sessionExtras` to `AnsimuzPlaybackController` (including the restored `positionMs` while idle). Tracks are never eagerly resolved on restore — a fresh stream is resolved via `BackendStreamResolver` only when the user explicitly presses Play, starting at the saved position.
- **Device reboot:** No `BOOT_COMPLETED` receiver is registered; reboot never starts playback automatically.
- **Corrupted-state recovery:** Invalid JSON, unknown schema versions, or missing `entries` trigger a sanitized warning log and clean reset without crashing the service. Partially invalid snapshots drop bad/duplicate/signed entries and reset `positionMs` to `0` if `currentQueueId` was dropped (never applying a removed track's position to a different track).
- **Tests:** Verified by `PlaybackQueuePersistenceTest` (`4/4`) and `PlaybackQueueAndServiceTest` (`8/8`) on physical ARM64 hardware (`b477c2af`). Measured 100-entry queue: `23,880 B` (`~23.3 KiB`), `15 ms` atomic save, `16 ms` validated restore.

## Music Discovery & Search

Android music search layers `MusicSearchClient` (`com.greenbugx.ansimuz.music`) over the existing `MusicBackendClient` daemon executor (`ansimuz-music-backend`) and the `ansimuz.music.search_tracks` JSON bridge:

```text
Future Compose UI / ViewModel
  -> MusicSearchClient (stale-request guard, timeout, queue helpers)
  -> MusicBackendClient (single ansimuz-music-backend executor)
  -> ansimuz.music.search_tracks (narrow JSON boundary)
       ├── ytmusic -> ytmusicapi 1.12.4 directly (PLAYABLE, avoids Pillow/artwork wrapper)
       └── spotify -> providers.spotify + spotifyscraper 3.9.2 (METADATA_ONLY)
```

- **Supported providers & playability:**
  - **YouTube Music (`MusicProvider.YOUTUBE_MUSIC`):** `PLAYABLE` results with original `https://www.youtube.com/watch?v=<videoId>` URLs (`toQueueEntry()` converts cleanly for on-demand `yt-dlp` resolution). Uses `ytmusicapi` directly instead of desktop `providers.ytmusic` because the desktop module imports `artwork.thumbnails` (`pillow`).
  - **Spotify (`MusicProvider.SPOTIFY`):** Reuses `backend/providers/spotify` metadata normalization via `spotifyscraper==3.9.2`. Because Spotify-to-YouTube matching and Spotify playback are not exposed on Android, all Spotify results are strictly `TrackPlayability.METADATA_ONLY` (`isPlayable == false`, `toQueueEntry() == null`).
- **Lazy initialization:** Neither provider is imported or constructed during app startup or `initialize_backend()`. A YouTube Music search does not initialize Spotify, `yt-dlp`, or QuickJS-NG.
- **Models & API:** Immutable `MusicSearchResult`, `MusicSearchResponse`, `MusicSearchError`, `MusicSearchErrorType`, `TrackPlayability`, and `MusicProvider`. `searchTracks(query, provider, limit = 20)` returns `CompletableFuture<MusicSearchResponse>` where empty results are successful (`isSuccess == true`, `results == emptyList()`). No pagination cursors or artwork downloads are implemented.
- **Cancellation & stale-response protection:** Monotonic `latestRequestId` tracks active searches so superseded or late-failing results never overwrite newer searches. Cancellation is cooperative (cannot forcibly interrupt an in-flight Python HTTP read; stale results are discarded).
- **Queue integration:** `playSearchResult`, `addSearchResultToQueue`, and `addPlayableResultsToQueue` delegate directly to `AnsimuzPlaybackController` without pre-resolving audio streams or creating another player, rejecting `METADATA_ONLY` items with `MusicSearchErrorType.NOT_PLAYABLE`.
- **Desktop-only (excluded on Android):** Artwork prewarming/downloading (`pillow`), lyrics providers, and Spotify-to-YouTube matching.

## YouTube Music Catalog Browsing

Android extends `ansimuz.music` with `ansimuz.music.catalog` and Kotlin `MusicCatalogClient` (`com.greenbugx.ansimuz.music`) reusing the shared lazy `YTMusic` client and single `ansimuz-music-backend` executor (without initializing Spotify or `yt-dlp`):

- **Supported operations:**
  - `getArtist(artistId)` → `ytmusicapi.YTMusic.get_artist(channelId)` (bio, subscribers, monthly listeners, views, largest HTTPS thumbnail, top tracks, album/single previews, browse pointers).
  - `getArtistAlbums(artistId, limit, browseId, params, section)` → `ytmusicapi.YTMusic.get_artist_albums(channelId, params, limit)` for `"albums"` or `"singles"` (automatically fetches pointers from `get_artist()` when omitted).
  - `getAlbum(albumId)` → `ytmusicapi.YTMusic.get_album(browseId)` (title, type, year, artists, artwork URL, `audioPlaylistId`, ordered track listing with `trackNumber` and `isAvailable`).
  - `getPlaylist(playlistId, limit, offset)` → `ytmusicapi.YTMusic.get_playlist(playlistId, limit, related=False, suggestions_limit=0)` (owner/collaborators, privacy, artwork URL, ordered tracks, `hasMore`, `nextOffset`, unavailable track markers).
- **Playlist pagination limitation:** `ytmusicapi==1.12.4` does not expose an opaque continuation token parameter on `get_playlist()`. Paging therefore uses bounded `offset` + `limit` (`1..200`) over `ytmusicapi`'s internal continuation loop, deduplicating rows strictly by `setVideoId` when present (so legitimate duplicate songs remain preserved). Subsequent pages re-fetch up to `offset + limit + 1` internally; catalog responses are returned directly via `CompletableFuture`, never through MediaSession Binder `sessionExtras`.
- **Catalog-to-queue integration:** `playCatalogTrack`, `addAlbumToQueue`, `replaceQueueWithAlbum`, `addPlaylistToQueue`, and `replaceQueueWithPlaylist` delegate directly to `AnsimuzPlaybackController`, preserve exact ordering, assign unique `QueueEntry.queueId` values, never pre-resolve streams, and return `CatalogQueueResult(addedCount, skippedTracks)` reporting every unavailable/restricted track explicitly.
- **Artwork & metadata rules:** Returns only validated HTTPS thumbnail URLs reported by YouTube Music (no downloading/caching, no fabricated artwork URLs, no invented metadata).
- **Spotify limitation:** Spotify catalog browsing and playback matching are not implemented on Android (Spotify search remains `METADATA_ONLY`).

## Jetpack Compose UI Architecture

The Android UI uses **Kotlin, Jetpack Compose, and Material 3** (`composeBom = 2026.04.01`) wired directly to `MusicSearchClient`, `MusicCatalogClient`, and `AnsimuzPlaybackController` — with zero Python, Chaquopy, `yt-dlp`, QuickJS-NG, or `ExoPlayer` imports in any screen.

- **Presentation state (`AnsimuzAppViewModel`):** Retains the single `AnsimuzPlaybackController`, `MusicSearchClient`, and `MusicCatalogClient` across configuration changes and Activity recreation. `onCleared()` releases only the client `MediaController`; `AnsimuzPlaybackService` continues playing uninterrupted. A gentle `500 ms` UI-only position ticker runs solely while the app is visible and playing.
- **Navigation (`AnsimuzNavigator` + `AnsimuzAppShell`):** Lightweight saveable back stack covering `Home`, `Search`, `Settings`, `Artist(artistId)`, `Album(albumId)`, `Playlist(playlistId)`, and `Queue`, plus an animated slide-up `FullPlayerScreen` overlay supporting pull-down and system Back dismissal.
- **Morphing bottom dock (`MorphingBottomDock`):**
  - Displays the 3-tab navbar (`Home`, `Search`, `Settings`) when no track is active.
  - When a track is active, shows the persistent mini-player in the curved obsidian dock (`#0B0A0E`) and hides the navbar while idle.
  - Only actual vertical scroll/movement (`NestedScrollConnection`, ignoring plain taps) smoothly reveals the navbar; after `2.6s` of idle time it smoothly hides back to the mini-player.
  - Tapping or pulling up on the mini-player opens the full obsidian player (`FullPlayerScreen`).
- **Screens:**
  - `HomeScreen`: 2-column rounded artwork grid backed by real YouTube Music results (`"top music"`), recent session queries, quick queue access, and retry.
  - `SearchScreen`: Debounced (`400 ms`) + submit search with `YouTube Music` (`PLAYABLE`) and `Spotify · metadata only` (`METADATA_ONLY`, never playable) chips.
  - `ArtistScreen`, `AlbumScreen`, `PlaylistScreen`: Full catalog browsing with clickable artist/album links, unavailable-track badges, `Play`/`Shuffle`/`Queue` actions, and explicit `"Load more tracks"` paging for playlists.
  - `QueueScreen`: Synchronized with the service queue (`queueId` keys), supporting tap-to-skip, move up/down reorder, remove, clear, shuffle, and repeat.
  - `FullPlayerScreen`: Obsidian control deck with shuffle, previous, play/pause (with buffering ring), next, repeat (`OFF`/`ALL`/`ONE`), scrubbable seek slider, sanitized error banner with retry, queue access, and live format info.
  - `SettingsScreen`: `System`/`Light`/`Dark` theme selector, playback service status + reconnect, and lazy resolver status (`yt-dlp`, `yt-dlp-ejs`, `QuickJS-NG`, Python).
- **Artwork loading (`AnsimuzArtwork`):** Uses the single app-scoped **Coil `2.7.0`** `ImageLoader` (`AnsimuzApplication : ImageLoaderFactory`) with bounded memory (`18%` heap) and persistent disk (`64 MiB`, `cacheDir/artwork_cache`) caches, `allowRgb565(false)`, and `respectCacheHeaders(false)`. Custom lightweight vector icons (`AnsimuzIcons`) avoid bundling `material-icons-extended`.

## Artwork Pipeline & Resolution Strategy

An audit of `ytmusicapi==1.12.4` revealed that `search(filter="songs")`, `get_home()` song mixes, and `get_artist()` top tracks return only `60×60` and `120×120` JPEG URLs (`=w120-h120-l90-rj`, ~`7 KB`), while album tracks frequently omit `thumbnails` altogether (`None`). Rendering `120×120` images inside large hero cards and the full-screen player caused visible upscaling blur.

- **Single shared Python selector (`search._pick_best_thumbnail`):** Reused by `catalog.py` without duplication. Compares numeric `width × height` (never array order or URL length), prefers square covers (`prefer_square = true`) while preserving native aspect ratios for non-square artist banners (`prefer_square = false`), validates HTTPS URLs strictly, and handles missing/malformed entries cleanly.
- **Verified Google host scaling (`yt3.googleusercontent.com` / `lh3.googleusercontent.com` only):** Empirically verified against live responses (`=w120-h120-l90-rj` → `120×120`, `=w226-h226-l90-rj` → `226×226`, `=w544-h544-l90-rj` → `544×544`, `=w1200-h1200-l90-rj` → `1200×1200`; non-square artist banner `=w894-h372-...` → proportional `=w1200-h499-...`). `i.ytimg.com` URLs are left untouched because `sddefault.jpg` introduces black letterboxing and `maxresdefault.jpg` returns HTTP `404` on audio tracks.
- **Album track fallback:** `catalog.execute_get_album()` passes the album's high-resolution `artworkUrl` as `fallback_artwork_url` so album tracks inherit cover art when `track.thumbnails` is `None`.
- **Display-appropriate Kotlin sizing (`ArtworkSizeTier` / `selectArtworkUrlForTier`):**
  - `SMALL` (`256 px`): Search, Queue, Mini-player, Home/Artist/Playlist compact track rows.
  - `MEDIUM` (`544 px`): Home `Top Picks` carousel, square feed cards, artist album cards.
  - `LARGE` (`800 px`): Artist, Album, and Playlist headers.
  - `HERO` (`1200 px`): `FullPlayerScreen` edge-to-edge hero artwork (shared via `AnsimuzArtwork`).
- **Caching & isolation:** Coil keys both memory and disk caches by the exact resolved URL (`memoryCacheKey` / `diskCacheKey`) so different resolutions never collide. `FullPlayerScreen`'s accent sampler reads a `SMALL` `32 px` software copy with `memoryCachePolicy(DISABLED)` off the main thread.
- **Failure handling:** Missing, blank, non-HTTPS, malformed, HTTP-error, or corrupt images render the vector placeholder without crashing screens or interrupting playback.

## QuickJS-NG `v0.18.0` Executable

ANSImuz Android uses a single JavaScript runtime: a standalone **QuickJS-NG `v0.18.0`** ARM64 Android executable packaged at `app/src/main/jniLibs/arm64-v8a/libqjs.so`.

- `yt-dlp`'s built-in `QuickJsRuntime` invokes `[path, "--help"]` to detect `QuickJS-ng` and version `0.18.0`.
- `QuickJSJCP` writes `yt-dlp-ejs` challenge solver scripts to a temporary `.js` file inside Android's app-private `TMPDIR` (`cacheDir/tmp`) and invokes `[nativeLibraryDir/libqjs.so, "--script", temp_file.name]`.
- `packaging.jniLibs.useLegacyPackaging = true` sets `android:extractNativeLibs="true"` so Android extracts `libqjs.so` into `applicationInfo.nativeLibraryDir` with execute permission under `targetSdk = 35` without root or writable-dir execution.
- `backend/providers/ytdlp/runtime.py` disables `PATH` scanning on Android, verifies `os.access(..., os.X_OK)`, and validates the pinned `android-arm64` SHA-256 checksum recorded in [`third_party/quickjs-ng/SHA256SUMS`](third_party/quickjs-ng/SHA256SUMS) and `../runtime/QUICKJS` (`QJS_ANDROID_ARM64_SHA256`).

To rebuild `libqjs.so` reproducibly from pinned upstream `quickjs-ng` `v0.18.0` source:

```powershell
.\scripts\build_qjs_android.ps1
```

## Android Filesystem Configuration

`MusicBackendClient.initialize()` configures explicit app-private directories (no broad storage permissions, no `Path.cwd()` or `__file__` assumptions):

| Purpose | Path |
|---|---|
| `yt-dlp` cache | `cacheDir/ytdlp` (`XDG_CACHE_HOME`) |
| Application data / home | `filesDir/ansimuz` (`ANSIMUZ_DATA_DIR`, `HOME`) |
| Temporary EJS `.js` scripts | `cacheDir/tmp` (`TMPDIR`, `tempfile.tempdir`) |
| Resolver logs | `filesDir/logs/ytdlp.log` |
| QuickJS-NG executable | `applicationInfo.nativeLibraryDir/libqjs.so` |
| TLS CA bundle | `certifi.where()` (`SSL_CERT_FILE`, `REQUESTS_CA_BUNDLE`) |

## Build Environment

| Component | Version |
|---|---|
| JDK | 21 (Eclipse Temurin) |
| Gradle | 9.8.1 |
| Android Gradle Plugin | 9.4.1 |
| Chaquopy | 17.2.0 |
| Python | 3.14 (runtime: CPython 3.14.8) |
| Android NDK (for `libqjs.so`) | `28.2.13676358` (r28c) |
| `minSdk` / `targetSdk` / `compileSdk` | 24 / 35 / 36 |
| ABI | `arm64-v8a` |

Build debug and instrumentation test APKs:

```powershell
.\gradlew.bat --no-daemon :app:compileDebugKotlin :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

(`:app:testDebugUnitTest` currently reports `NO-SOURCE`; verification runs via Android instrumentation tests.)

## Verification

Run the Compose UI instrumentation suite:

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.ui.AnsimuzUiTest `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the offline instrumentation suite on a connected ARM64 device:

```powershell
adb shell am instrument -w -r com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the live ordinary YouTube stream resolution test:

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.music.MusicBackendIntegrationTest#liveYouTubeStreamResolutionPreservesHeadersAndRepeatsCleanly `
  -e youtube_url "https://www.youtube.com/watch?v=jNQXAC9IVRw" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the forced live fallback-tier test (verifies `FALLBACK_PLAYER_CLIENTS` and records whether `QuickJSJCP` actually invoked `libqjs.so`):

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.music.MusicBackendIntegrationTest#liveFallbackTierInvokesPackagedQuickJsNgAndResolvesStream `
  -e youtube_url "https://www.youtube.com/watch?v=dQw4w9WgXcQ" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the live Media3 playback end-to-end test:

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.playback.Media3PlaybackEngineTest#liveYouTubeStreamPlaysControlsAndReleases `
  -e youtube_url "https://www.youtube.com/watch?v=jNQXAC9IVRw" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the live background `MediaSessionService` playback test:

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.playback.AnsimuzPlaybackServiceTest#liveBackgroundYouTubePlaybackSurvivesControllerDisconnect `
  -e youtube_url "https://www.youtube.com/watch?v=jNQXAC9IVRw" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the live multi-track queue navigation test (requires two source URLs):

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.playback.PlaybackQueueAndServiceTest#liveMultiTrackQueueNavigationAndBackgroundReconnect `
  -e youtube_url "https://www.youtube.com/watch?v=jNQXAC9IVRw" `
  -e second_youtube_url "https://www.youtube.com/watch?v=dQw4w9WgXcQ" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the live music search tests (YouTube Music playable -> queue -> playback, and Spotify metadata-only):

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.music.MusicSearchIntegrationTest `
  -e search_query "never gonna give you up" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run deterministic Python bridge unit tests on desktop:

```powershell
python -m unittest backend/tests/test_android_artwork.py backend/tests/test_android_search_bridge.py backend/tests/test_android_catalog_bridge.py
```

Run the artwork pipeline instrumentation test (pass `-e live_artwork true` to verify real decoded YouTube Music bitmap dimensions and memory-cache reuse):

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.artwork.ArtworkPipelineTest `
  -e live_artwork true `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the live YouTube Music catalog test (artist → albums → album → playlist paging → queue → playback):

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.music.MusicCatalogIntegrationTest `
  -e catalog_query "never gonna give you up" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

## Compatibility

`libqjs.so` (QuickJS-NG `v0.18.0`, PIE `AArch64`) links only against Android system libraries (`libm.so`, `libdl.so`, `libc.so`) and is built with 16 KB ELF `LOAD` segment alignment (`-Wl,-z,max-page-size=16384`). The Android application targets `arm64-v8a` and Android API 24+.

## License and Third-Party Software

QuickJS-NG, `yt-dlp`, `yt-dlp-ejs`, Chaquopy, and other third-party components remain subject to their respective licenses. Check [THIRD-PARTY LICENSES](THIRD-PARTY-LICENSES.md) for more details.
