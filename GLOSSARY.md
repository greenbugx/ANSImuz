# Glossary

Reference definitions for terms, subsystems, and state concepts used in the ANSImuz codebase and documentation.

## Application State and Input

- **App (`src/app/state.rs`)**: Central state container holding UI mode, focus, search results, queue entries, active playback state, lyrics state, settings, and worker channels.
- **Mode (`Type` / `Nav`)**: Input mode state machine. In `Type` mode, keystrokes edit the search query bar (`/`). In `Nav` mode, single keys trigger navigation and playback actions.
- **ListFocus (`Search` / `Queue`)**: Active list pane toggled by `Tab`. Controls arrow, `PageUp`/`PageDown`, `Home`/`End`, `Enter` playback selection, and which list feeds the Preview Window.
- **Command Palette (`src/ui/screens/command_palette.rs`)**: Filterable modal opened with `:` or `Ctrl+P` for invoking registered `Action` commands by name, description, or shortcut.
- **Generation Counter**: Monotonic `u64` identifier (such as `search_generation`, `playlist_generation`, `resolve_generation`, `playback_generation`, and `prefetch_generation`) used to discard stale asynchronous responses after track switches, cancellations, or queue reorders.

## Playback and Queue

- **AudioPlayer (`src/playback/player.rs`)**: Unified playback facade selecting `NativeBackend` by default (`native-mpv` feature) or `CliPlayer` fallback (`src/playback/mpv.rs`).
- **NativeBackend (`src/playback/native_backend.rs`)**: Default playback implementation linking directly to `libmpv` via the C bridge (`native/mpv/`) and translating events through `native_adapter.rs`.
- **PlaybackState (`Stopped`, `Resolving`, `Playing`, `Paused`)**: Authoritative track lifecycle state stored on `App`. `Resolving` can preserve an underlying `active` track while loading the next track asynchronously.
- **PlaybackSource (`SearchResult`, `Queue`, `History`, `Current`)**: Origin of a playback request, used to route completion, error handling, and highlight updates.
- **Track (`src/music/track.rs`)**: Normalized track metadata record containing `provider`, `track_id`, `title`, `artist`, `album`, `stream_url`, `art_url`, `spotify_id`, `artists`, and `duration_ms`.
- **QueueEntry (`src/app/state.rs`)**: Wrapper pairing a monotonically assigned `id: u64` with a `Track` inside `app.queue`, keeping identity stable across reorders and removals.
- **QueueFailureFallback (`src/app/playback.rs`, `src/app/state.rs`)**: Stored `{ pos, next_entry_id }` anchor recorded when starting or resolving a queued track so resolve or player failures advance forward from `pos` rather than jumping back to queue index `0`.
- **PrefetchSlot**: Cached pre-resolved `Track` and optional direct stream URL prepared for `app.queue[0]` (`next` track).
- **PREFETCH_REORDER_DEBOUNCE**: Delay (`350ms`) after moving a queue item to index `0` before triggering head-of-queue stream prefetch, avoiding duplicate lookups during rapid consecutive reorders.
- **Session History (`app.history`)**: Bounded FIFO history (`MAX_HISTORY_SIZE = 100`) of previously active tracks, used for Previous Track (`←`) and `Repeat::All` refills.
- **Seek Sync Window (`app.seek_sync`)**: Short (`1500ms`) post-seek filter window storing `(deadline, origin_secs, target_secs)` so stale pre-seek `time-pos` ticks from `AudioPlayer` do not pull `current_position` backward after `seek_playback`.

## Providers, Resolver, and URL Handling

- **Provider (`YtMusic` / `Spotify`)**: Active catalog source configured in Settings. `YtMusic` searches YouTube Music directly (`SEARCH_LIMIT = 50`, passed explicitly to `ytmusicapi`), while `Spotify` searches Spotify metadata (`SPOTIFY_LIMIT = 50`) and resolves playable audio lazily via YouTube matching (`YTMUSIC_LIMIT = 10` in `spotify.py`).
- **PyO3 Bridge (`backend/bridge.py`, `src/music/search.rs`)**: Embedded Python integration boundary invoked asynchronously from Rust worker threads for search, playlist import, stream resolution, and lyrics lookup.
- **Direct URL / Playlist Import**: Support for pasting Spotify track/album/playlist links (`open.spotify.com`, `play.spotify.com`, `spotify:` URIs) or YouTube/YouTube Music single-video/playlist links directly into the search bar.
- **Hermetic YoutubeDL Params (`backend/providers/ytdlp/options.py`)**: Isolated `yt-dlp` configuration that clears external plugin directories, disables remote components, restricts extractors, and routes warnings/errors to rotating log files.
- **QuickJS Runtime (`qjs` / `qjs.exe`)**: Bundled or system JavaScript runtime (`BUNDLED_QJS_VERSION = v0.18.0` verified by SHA-256) used by `yt-dlp` to solve YouTube extraction challenges.
- **Overlay Directory (`ytdlp-overlay`)**: User-writable directory under `crate::paths::overlay_base_dir()` storing PyPI-updated `yt-dlp` wheels installed via `:update-ytdlp` or startup checks, with atomic pointer switching and rollback.
- **Circuit Breaker (`src/ytdlp/python.rs`)**: Cooldown guard that temporarily blocks repeated failing resolver calls when systemic/network extractor errors occur, while excluding track-specific unavailability errors.
- **RESOLVED_CACHE (`src/music/search.rs`)**: Bounded in-memory LRU cache (`MAX_RESOLVED_CACHE_ENTRIES = 200`) mapping resolved track identifiers and keys to their playable `Track` metadata.

## UI, Artwork, and Preview

- **Art Mode (`HQ` / `PIXEL`)**: Terminal artwork rendering mode. `HQ` uses `ratatui_image` terminal graphics protocols when supported (`Picker::from_query_stdio()`), falling back to Unicode half-block pixel art (`PIXEL`).
- **Art Palette (`settings.art_palette`)**: Optional UI theme mode sampling dominant colors from the active or selected track artwork (`crate::artwork::dominant_color`).
- **Preview Window (`settings.preview_window`)**: Configurable panel positioned below the queue (`Shift+P` or Settings) that previews artwork and metadata for the currently selected item in whichever list has `Tab` focus (`Search` or `Queue`), while displaying a status message instead of artwork when the highlighted item matches the currently playing or resolving track.
- **Keybinds Window (`settings.keybinds_window`)**: Collapsible shortcut reference panel below Search Results (`Shift+K`, Command Palette, or Settings); when hidden, `layout_player_with_options` collapses `keybinds_area` so Search Results expands to fill the left column while `search_scroll_offset` adapts via `compute_list_scroll_offset`.
- **PREVIEW_ARTWORK_DEBOUNCE**: Delay (`180ms`) before fetching uncached preview artwork during rapid list navigation, bypassed immediately when artwork is already cached in `ART_CACHE`.
- **ART_CACHE (`src/artwork/cache.rs`)**: Bounded LRU in-memory image cache (`MAX_ARTWORK_CACHE_ENTRIES = 48`) keyed by `(url, side)` storing `Loading`, `Ready(Arc<DynamicImage>)`, or `Failed` entries with a 5-second retry cooldown.
- **RESIZE_CACHE (`src/artwork/render.rs`)**: Bounded LRU cache (`RESIZE_CACHE_CAPACITY = 12`) storing scaled images and terminal graphics protocols keyed by `(artwork_id, target_width, target_height)`.
- **Cache Epoch**: Atomic generation counter incremented by `clear_caches()` to invalidate in-flight artwork, lyrics, and stream writes that started prior to cache clearing.

## Lyrics and Discord Rich Presence

- **Lyrics Engine (`src/lyrics/`, `backend/providers/lyrics/`)**: Tiered asynchronous lyrics fetcher and parser supporting TTML (syllable-level), QRC, LRC, YAML lyricsfile, and plain text lyrics, cached locally in `lyrics/`.
- **LyricsSynchronizer (`src/lyrics/synchronizer.rs`)**: Playback-position tracker computing active lines, word/syllable highlights, lead vs. duet alignment, and background vocal lines.
- **DiscordWorker (`src/discord/worker.rs`)**: Background actor managing local Discord IPC connection state, exponential reconnect backoff (5s to 60s), elapsed timestamps, seek coalescing via `SyncScheduler` (`SEEK_DEBOUNCE = 600ms`, `MIN_SEEK_SYNC_INTERVAL = 3s`, `MAX_IPC_UPDATES_PER_WINDOW = 4` per `20s`), and artwork attachment.
- **ARTWORK_GRACE_PERIOD (`src/discord/worker.rs`)**: Short grace window (`4s`) holding initial Discord Rich Presence updates when track artwork is not yet uploaded, allowing Spotify/YouTube cover uploads to attach cleanly on cold start before falling back to the default logo.
- **Artwork Uploader (`src/discord/artwork/uploader.rs`)**: Background upload pipeline normalizing covers to `1024x1024` 1:1 JPEG (`Lanczos3`, quality `92`) and uploading to configured hosts (`imgdb`, `catbox`, or `litterbox`) with SSRF validation and disk caching (`discord/artwork/`).
