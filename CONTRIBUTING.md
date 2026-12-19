# Contributing to ANSImuz

Thank you for your interest in contributing to ANSImuz! We welcome bug reports, feature suggestions, documentation improvements, and code contributions.

Please review this guide before submitting a pull request or opening an issue.

---

## Code of Conduct

All contributors and participants are expected to adhere to our [Code of Conduct](CODE_OF_CONDUCT.md). Please treat others with respect and keep our community welcoming and collaborative.

---

## Supported Operating Systems & Prerequisites

ANSImuz supports:
- **Linux** (x86_64): Primary platform (tested on Arch Linux, Fedora, Debian/Ubuntu).
- **Windows** (x86_64): Windows 10/11 support via native libmpv or PowerShell installer (`scripts/install_windows.ps1`). Also supported through WSL2.

Ensure the following tools and development libraries are installed on your system:

### Required Toolchains & Libraries
- **Rust toolchain**: 1.85+ (compatible with the Rust 2024 edition).
- **Python**: 3.11 or higher with development headers (`python3-dev` / `python3-devel`) for PyO3 linking (`yt-dlp` and `yt-dlp-ejs` are installed into `.venv` via `requirements.txt`).
- **C Compiler & Build Tools**:
  - Linux: `gcc` / `clang`, OpenSSL development headers (`libssl-dev` / `openssl-devel`), and `pkg-config`.
  - Windows: MSVC toolchain (C++ Build Tools with MSVC and Windows SDK) and `7z` (7-Zip on system PATH).
- **libmpv Development Libraries**:
  Native playback links directly to the C library API without spawning an external player process.
  - Linux: The shared library headers are required for compiling (`libmpv-dev` on Debian/Ubuntu, `mpv-libs-devel` on Fedora, or `mpv` on Arch Linux).
  - Windows: The dev archive and MSVC import library are set up automatically using `.\scripts\setup_mpv_windows.ps1`.
- **QuickJS runtime (`qjs`)**: Set up automatically using `./scripts/setup_qjs_linux.sh` or `.\scripts\setup_qjs_windows.ps1` (with fallback to system `deno`/`node`/`qjs`).
- **[mpv](https://mpv.io/)** (CLI binary): Only needed as an optional fallback when compiling with `--no-default-features`.

---

## Setting Up Your Development Environment

### Automated Setup (Recommended)

Run the installer for your operating system. It verifies and installs all prerequisites (including `libmpv` and pinned QuickJS), creates the Python virtual environment (`.venv`), installs Python packages (`yt-dlp`, `yt-dlp-ejs`, `ytmusicapi`, `spotifyscraper`, `pillow`, `requests`), and compiles the project:

**Linux:**
```bash
./scripts/install_linux.sh
```

**Windows (PowerShell):**
```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
.\scripts\install_windows.ps1
```

---

### Manual Setup

1. **Clone the repository**:
   ```bash
   git clone https://github.com/greenbugx/ANSImuz.git
   cd ANSImuz
   ```

2. **Create and activate a Python virtual environment**:

   **Linux**:
   ```bash
   python -m venv .venv
   source .venv/bin/activate
   ```

   **Windows (PowerShell)**:
   ```powershell
   python -m venv .venv
   .\.venv\Scripts\Activate.ps1
   ```

   **Windows (Command Prompt)**:
   ```cmd
   python -m venv .venv
   .\.venv\Scripts\activate.bat
   ```

3. **Install Python dependencies**:
   ```bash
   pip install --upgrade pip
   pip install -r requirements.txt
   ```

4. **Set up libmpv development libraries**:

   **Windows (PowerShell)**:
   ```powershell
   .\scripts\setup_mpv_windows.ps1
   ```
   This downloads the pinned libmpv developer package (`native/mpv/WINDOWS_LIBMPV`), verifies its SHA256 checksum, places the C headers and dynamic library in `native/mpv/`, and generates the MSVC import library `native/mpv/lib/mpv.lib`.

   **Linux (Debian / Ubuntu)**:
   ```bash
   sudo apt install -y libssl-dev libmpv-dev pkg-config
   ```

   **Linux (Fedora)**:
   ```bash
   sudo dnf install -y openssl-devel mpv-libs-devel pkg-config
   ```

   **Linux (Arch Linux)**:
   ```bash
   sudo pacman -S --needed openssl mpv pkgconf
   ```

5. **Verify the build and tests**:
   ```bash
   cargo fmt --check
   cargo check --all-targets
   cargo check --no-default-features --all-targets
   cargo clippy --all-targets -- -D warnings
   cargo clippy --no-default-features --all-targets -- -D warnings
   cargo test
   python -m unittest discover -s backend/tests -p "test_*.py"
   ```

6. **Run ANSImuz locally**:
   ```bash
   cargo run
   ```

> [!NOTE]
> When running from the repository root, `src/music/search.rs` automatically detects a local `.venv` site-packages directory even if your shell has not activated `.venv`. Activating `.venv` is still recommended when invoking Python test suites or linters directly.

---

## Source Builds vs. Packaged Installs

- **Source Builds (`cargo run` / `cargo build`)**:
  When developing from source, Python dependencies run inside the project-local `.venv` (`requirements.txt` or hash-locked `requirements.lock`). The application dynamically resolves `backend/`, `assets/`, and `runtime/` directly from your repository root.
- **Packaged Installs (Arch Linux & Fedora COPR)**:
  System packages install the compiled binary to `/usr/bin/ansimuz` and static runtime resources to `/usr/share/ansimuz/`. Arch Linux bundles `backend/`, `assets/`, `runtime/` (QuickJS), and `vendor/` (`yt-dlp` and `yt-dlp-ejs`), while Fedora COPR depends on `python3dist(yt-dlp)`, `python3dist(yt-dlp-ejs)`, and distro `quickjs` / `nodejs`.
- **Nix Flake (`flake.nix`, `nix/`)**:
  `nix build` installs the binary to `$out/bin/ansimuz` and `backend/` and `assets/` to `$out/share/ansimuz/`, baked in as the compile-time `ANSIMUZ_DATA_DIR`. Python dependencies come from a nixpkgs `python3.withPackages` environment (plus `nix/python-spotifyscraper.nix`) instead of `vendor/` or `.venv`, and the binary is wrapped to set `PYTHONHOME` to that environment and put nixpkgs' `quickjs-ng` (`qjs`) on `PATH` in place of the pinned prebuilt QuickJS in `runtime/`. Inside `nix develop`, `ANSIMUZ_DATA_DIR`, `PYO3_PYTHON`, and `PYTHONHOME` are exported so `cargo run` uses the same environment as the package.
- **Windows Portable Release**:
  Bundles `ansimuz.exe`, `libmpv-2.dll`, visual `assets/`, `backend/`, `runtime/qjs.exe` (`runtime/QUICKJS`), and an isolated embedded Python 3.14 runtime with pinned dependencies from `requirements.lock` installed into `Lib/site-packages`.

### Runtime Resource & Overlay Directories (`crate::paths`)

ANSImuz locates its embedded Python bridge (`backend/`), assets (`assets/`), QuickJS runtime (`runtime/`), vendored Python packages (`vendor/`), and portable site-packages (`Lib/site-packages`) via `crate::paths::data_dir()`, resolved in the following priority order:

1. `ANSIMUZ_DATA_DIR` environment variable set at runtime (explicit override).
2. The current working directory (development from project root).
3. The executable's parent directories (e.g. running from `target/debug/` or `target/release/`).
4. `ANSIMUZ_DATA_DIR` configured at compile time via `option_env!("ANSIMUZ_DATA_DIR")`.
5. `/usr/share/ansimuz` (standard system package install path).
6. Fallback to current directory (`.`).

User-writable `yt-dlp` wheel overlays live under `crate::paths::overlay_base_dir()` (`$XDG_DATA_HOME/ansimuz/ytdlp-overlay` or `~/.local/share/ansimuz/ytdlp-overlay` on Linux, `%APPDATA%\ansimuz\ytdlp-overlay` on Windows, overridable via `ANSIMUZ_USER_DATA_DIR` for tests). `active_overlay_dir()` checks `ANSIMUZ_OVERLAY_TEST_DIR` before reading the `current` pointer file, and `configure_python_home()` sets `PYTHONHOME` for portable Windows bundles before `Python::attach`.

---

## Cache Storage & Lifecycle

Runtime cache directories are stored under `$XDG_CACHE_HOME/ansimuz` (or `~/.cache/ansimuz` on Linux, `%LOCALAPPDATA%\ansimuz` on Windows):

- `audio/`: Cached audio stream segments and prefetch dumps.
- `artwork/`: Cached terminal album artwork thumbnails (`.img`).
- `lyrics/`: Cached synchronized and plain lyrics (`index.json` + `entries/*.json`).
- `discord/artwork/`: Cached Discord artwork images and upload records (`index.json`).

### Cache Safeguards & Architecture
- **Atomic Writes**: All cache entries are written to temporary `.part` files and renamed atomically upon completion.
- **Stale Cleanup**: Any incomplete `.part` files leftover from unexpected process kills or crashes are automatically cleaned up on application startup.
- **Bounded Disk Quota**: Cache directories are automatically pruned to configured thresholds (e.g. 512 MB for audio, 250 MB for Discord artwork, max byte quota for lyrics) on an LRU / least-recently-accessed basis.
- **Epoch Invalidation**: Triggering **Clear Caches** in Settings (`S` → Clear Caches) atomically clears cache directories and increments a cache epoch, guaranteeing in-flight requests discard their results rather than repopulating cleared storage.

---

## Project Architecture

The codebase is organized into clean, modular boundaries:

```text
ANSImuz/
├── native/
│   └── mpv/
│       ├── include/          # Native C headers
│       ├── lib/              # libmpv-2.dll, mpv.lib import library, mpv.def
│       ├── src/              # C bridge implementation
│       ├── tests/            # C bridge test suite
│       └── WINDOWS_LIBMPV    # Pinned archive URL and SHA256 checksum
├── runtime/
│   └── QUICKJS               # Pinned QuickJS release versions and SHA256 checksums
├── src/
│   ├── app/              # Application loop, state machine, and orchestration
│   │   ├── runner.rs         # Main event loop, warmup status, and terminal drawing
│   │   ├── playback.rs       # Playback lifecycle, queue sequencing & recovery, direct URL retry
│   │   ├── search.rs         # Search/playlist/URL result handling, refetching, and pagination
│   │   ├── events.rs         # Key/paste/clipboard event handling and input routing
│   │   ├── commands.rs       # Command palette actions and dispatch
│   │   ├── state.rs          # PlaybackState, debounced reorder prefetch, preview & scroll state
│   │   └── mod.rs            # App module re-exports
│   ├── artwork/          # Terminal image decoding, memory cache, resize cache, renderer
│   ├── config/           # Settings persistence (TOML), platform cache dirs, atomic writes
│   ├── discord/          # Discord Rich Presence subsystem
│   │   ├── activity.rs       # Activity builder, timestamps, buttons, UTF-8 truncation
│   │   ├── client.rs         # Low-level Discord IPC transport wrapper
│   │   ├── worker.rs         # Background worker actor, auto-reconnect backoff
│   │   └── artwork/          # Discord artwork resolution, normalization, and upload pipeline
│   ├── lyrics/           # Lyrics engine subsystem
│   │   ├── types.rs          # Data structures (Lyrics, LyricLine, LyricWord, LyricSyllable)
│   │   ├── worker.rs         # Dedicated lyrics worker thread, request deduplication & retry
│   │   ├── cache.rs          # Persistent disk cache (index.json, entries/), LRU pruning
│   │   ├── synchronizer.rs   # Real-time MPV playback synchronizer, duet/vocal separation
│   │   ├── provider.rs       # Bridge to Python lyrics retrieval pipeline
│   │   ├── model.rs          # Serialized lyrics models and converter helpers
│   │   └── mod.rs            # Lyrics module exports
│   ├── music/            # Track model, identity policy, backend PyO3 bridge execution & overlay checks
│   ├── playback/         # Audio playback subsystem
│   │   ├── events.rs         # PlayerEvent enum (Position, Ended, Failed)
│   │   ├── native_mpv.rs     # Safe Rust FFI wrapper around ansimuz_mpv_bridge
│   │   ├── native_backend.rs # NativeBackend implementation and stream prefetching
│   │   ├── native_adapter.rs # Zero-allocation event translator for native mpv events
│   │   ├── mpv.rs            # Fallback CLI player (CliPlayer) via IPC & shared header formatting
│   │   ├── ipc.rs            # Cross-platform local IPC endpoints and streams (interprocess)
│   │   ├── player.rs         # Unified AudioPlayer facade with automatic backend selection
│   │   ├── repeat.rs         # Repeat mode sequencing
│   │   └── mod.rs            # Playback module exports
│   ├── ytdlp/            # Embedded yt-dlp PyO3 client, circuit breaker, and URL cache
│   │   ├── python.rs         # PyResolver, warmup, self-test, updater bindings, circuit breaker
│   │   ├── cache.rs          # Bounded LRU/TTL direct stream URL cache
│   │   ├── types.rs          # ResolvedStream, ResolveFailure, StreamResolver trait, error classification
│   │   └── mod.rs            # ytdlp module exports
│   ├── terminal/         # Terminal raw mode setup and clean teardown
│   ├── ui/               # Ratatui components, screens, and themes
│   │   ├── components/       # Reusable UI widgets
│   │   ├── screens/
│   │   │   ├── about.rs          # About screen with resolver/yt-dlp status
│   │   │   ├── command_palette.rs # Command palette overlay
│   │   │   ├── lyrics.rs         # Karaoke display, duet alignment, zero-alloc word views
│   │   │   ├── player.rs         # Active playback display, collapsible keybinds & preview panels, visualizer
│   │   │   ├── quit_dialog.rs    # Quit confirmation overlay
│   │   │   └── settings.rs       # In-app settings configuration
│   │   └── theme.rs          # ANSI themes, colors, and truncation helpers
│   ├── paths.rs          # Runtime data, overlay, and portable PYTHONHOME resolution
│   ├── lib.rs            # Library interface for integration tests
│   └── main.rs           # Application entry point
├── backend/
│   ├── bridge.py         # PyO3 integration boundary
│   ├── exceptions.py     # Structured provider exception hierarchy
│   ├── artwork/          # Python thumbnail utilities and prewarming
│   ├── providers/        # Music and lyrics provider implementations
│   │   ├── ytmusic/          # YouTube Music API integration
│   │   ├── spotify/          # Spotify scraper integration
│   │   ├── ytdlp/            # Embedded yt-dlp resolver, JS runtime detection, and overlay updater
│   │   │   ├── __init__.py       # Re-exports public resolver, status, warmup, self-test, updater APIs
│   │   │   ├── errors.py         # Structured classification of yt-dlp / network / bot / outdated errors
│   │   │   ├── options.py        # Hermetic YoutubeDL params and two-tier player client lists
│   │   │   ├── resolver.py       # Two-tier direct stream extraction and status helpers
│   │   │   ├── runtime.py        # SHA-256 verified QuickJS detection and system JS runtime fallback
│   │   │   ├── self_test.py      # Offline deterministic solver and YoutubeDL sanity check
│   │   │   └── updater.py        # PyPI wheel download, SHA-256 verification, atomic overlay & rollback
│   │   └── lyrics/           # Multi-tier lyrics retrieval pipeline
│   │       ├── base.py           # Base provider ABC and timing constants
│   │       ├── lrc_red.py        # lrc.red provider (TTML & LRC)
│   │       ├── lyrics_plus.py    # LyricsPlus mirror racing provider
│   │       ├── lrclib.py         # LRCLIB REST API provider
│   │       ├── megalobiz.py      # Megalobiz community LRC provider
│   │       ├── better_lyrics.py  # BetterLyrics Apple Music TTML / Portato QRC
│   │       ├── genius.py         # Genius web scraper unsynced lyrics fallback
│   │       ├── matching.py       # Track similarity and candidate ranking
│   │       ├── normalization.py  # Response payload formatting
│   │       ├── timestamps.py     # Timestamp parsers and millisecond converters
│   │       ├── parsers/          # Specialized format parsers
│   │       │   ├── ttml.py           # Apple Music TTML with syllable & offset support
│   │       │   ├── lrc.py            # Multi-timestamp and offset-aware LRC parser
│   │       │   ├── qrc.py            # Portato QQ Music QRC parser
│   │       │   └── lyricsfile.py     # LRCLIB YAML lyricsfile parser
│   │       └── __init__.py       # Provider registry, health tracker, and get_lyrics
│   └── tests/            # Python unit and mock test suites
├── assets/               # Logo and visualizer animation frames
├── scripts/              # Linux/Windows installers, QuickJS/libmpv setup, sandbox smoke scripts
├── packaging/            # Packaging specs (Arch Linux PKGBUILD, Fedora RPM specs)
├── nix/                  # Nix derivations (package.nix, python-spotifyscraper.nix)
├── flake.nix             # Nix flake: package, overlay, dev shell, formatter (x86_64-linux)
├── flake.lock            # Pinned nixpkgs revision for the flake
├── vendor/               # Vendored crates (presenceforge)
├── requirements.lock     # Hash-locked Python dependencies for deterministic CI & release builds
└── tests/                # Rust integration test suites
```

---

## Code Guidelines & Best Practices

- **Non-blocking TUI**: Never block the main TUI rendering thread. Long-running tasks (network fetches, PyO3 queries, stream resolutions) must execute asynchronously on background worker threads and communicate via channels.
- **Queue & Playback Separation**: Search results (`app.tracks`) are strictly for track discovery. Playback sequencing (`Next`, `Previous`, `Shuffle`, `Repeat`) operates exclusively on the playback queue (`app.queue`) and session history (`app.history`), never cycling through search results.
- **Queue Deduplication**: Use `app.enqueue()` or `app.queue_contains()` to prevent duplicate tracks from being enqueued.
- **Queue Failure Recovery**: Preserve `QueueFailureFallback { pos, next_entry_id }` when removing or resolving queued entries so failures advance forward from the failed position instead of jumping back to queue index `0`.
- **Preview & UI Scroll Isolation**: Keep `SearchPreviewState`, preview artwork debouncing (`PREVIEW_ARTWORK_DEBOUNCE`), `search_scroll_offset`, and `queue_scroll_offset` purely UI-scoped so they never mutate queue playback order or prefetcher state, and clear/skip preview work completely when `settings.preview_window` is disabled.
- **Search Results Limit & Prewarm Isolation**: `ytmusic.search` (`backend/providers/ytmusic/ytmusic.py`) explicitly passes `limit=50` (overriding `ytmusicapi`'s 20-item default) and `SPOTIFY_LIMIT = 50` in `backend/providers/spotify/spotify.py` caps Spotify track searches at 50 (keep `YTMUSIC_LIMIT = 10` isolated for `resolve_playable` track matching). Reset `search_scroll_offset` in `handle_search_result` (`src/app/search.rs`) only after validating `response.generation == app.search_generation`, and leave `prewarm_artwork_cache` and `PREVIEW_ARTWORK_DEBOUNCE` artwork fetching unchanged.
- **Collapsible Panels & Shared Scroll Helper**: Both `render_track_list_with_scroll` (`src/ui/components/track_list.rs`) and `render_queue_list_with_scroll` (`src/ui/components/queue_list.rs`) reuse `compute_list_scroll_offset` over `Cell<usize>` offsets. `layout_player_with_options(area, show_preview, show_keybinds)` in `src/ui/screens/player.rs` (wrapped by `layout_player_with_preview` for callers) collapses `keybinds_area` to `0` height when `settings.keybinds_window` is `false` so `search_area` expands and re-clamps `search_scroll_offset`. Panel toggles (`Shift+P`, `Shift+K`) must match `'P'`/`'K'` or shifted lowercase `'p'`/`'k'` only in `action_for_nav_key` (`src/app/commands.rs`) so `Mode::Type` input and Lyrics `k`/`K` scrolling stay intact.
- **Playback Seeking & Sync Coalescing**: `Ctrl+←`/`Ctrl+→` dispatches `seek_playback` (`±5.0s`) in `src/app/playback.rs` -> `AudioPlayer::seek(f64)` (`ansimuz_mpv_seek` / CLI `SEEK`), ignores repeated seeks already clamped to the active `seek_sync` target, arms a `1500ms` `seek_sync` window to drop stale pre-seek `time-pos` events, updates `LyricsSynchronizer` immediately, and coalesces Discord Rich Presence updates in `SyncScheduler` (`SEEK_DEBOUNCE = 600ms`, `MIN_SEEK_SYNC_INTERVAL = 3s`, `MAX_IPC_UPDATES_PER_WINDOW = 4` per `20s`) in `src/discord/worker.rs`.
- **Unicode Safety**: Never slice strings by raw byte offsets when displaying text in the TUI. Use character-based bounds or the project's `truncate` helper (`crate::ui::theme::truncate`) to prevent panics on multibyte characters.
- **Runtime Data Paths**: Locate `backend/` and `assets/` only through `crate::paths::data_dir()`. Never use `env!("CARGO_MANIFEST_DIR")` or other compile-time paths for runtime assets, because that bakes the build directory into release binaries and breaks packaged installs. Use `option_env!` only for optional build-time overrides such as `ANSIMUZ_DATA_DIR`.
- **Cross-Platform IPC**: MPV communication uses `IpcEndpoint` and `IpcStream` (`crate::playback::ipc`). On Unix, endpoints use filesystem paths (`.sock`), and on Windows, endpoints use named pipes (`\\.\pipe\...`). Never invoke filesystem existence checks or deletions (`Path::exists()`, `fs::remove_file()`) on Windows named pipes.
- **Native libmpv Safety**: Never allocate dynamic heap structures or parse recursive property nodes across FFI in high-frequency event loops. All track transitions must use direct O(1) state correlation. Always disable internal script engines (`load-scripts=no`, `osc=no`, `input-default-bindings=no`) to ensure libmpv never corrupts terminal TUI drawing.
- **Observer Thread Concurrency & Reaping**: Decouple periodic query writing from continuous response reading. Background writer threads must always be wrapped in a RAII guard (`WriterThreadGuard`) and joined when the observer exits, and `AudioPlayer::stop()` must join the observer thread.
- **Test Concurrency & State Isolation**: Tests that mutate shared global caches (such as `RESIZE_CACHE`, `art_cache()`, or `lyrics::cache`) must acquire their respective test locks (`ARTWORK_TEST_LOCK` or `LYRICS_CACHE_TEST_LOCK`) to prevent race conditions during parallel test runs. Self-contained data structure tests must instantiate local, isolated instances. `Settings::load()` returns `Settings::default()` under `cfg!(test)` (matching `Settings::save()`) so local user config never breaks unit tests.

---

## Subsystem Architecture Deep Dives

### 1. Synchronized Lyrics Subsystem

The lyrics subsystem provides real-time word and syllable-synchronized lyrics with automatic fallback across 6 distinct services.

#### A. Python Retrieval Pipeline (`backend/providers/lyrics/`)
- **Tiered Provider Hierarchy**:
  1. `lrc.red`: Apple Music TTML with syllable timing and duet channels, with LRC fallback.
  2. `LyricsPlus`: Aggregated Apple Music, QQ Music, and Musixmatch syllable timings via bounded concurrent mirror racing.
  3. `LRCLIB`: Official database with Lyricsfile word sync & LRC line sync.
  4. `Megalobiz`: Community-synchronized LRC sheets via official REST API.
  5. `BetterLyrics`: Apple Music TTML syllable-timed & Portato QQ Music QRC fallback.
  6. `Genius`: Web scraper fallback providing unsynchronized plain lyrics with stanzas preserved.
- **Provider Registry (`LyricsProviderRegistry`)**: Thread-safe registry eliminating duplicated global singletons while supporting lazy instantiation and unit test mocking.
- **Resilient Health & Circuit Breakers (`ProviderHealthTracker`)**: Automatically tracks failures and enforces temporary backoffs (60s+ for HTTP 429, 30s+ for persistent network errors) to avoid blocking the retrieval chain.
- **Intra-Provider Deadline Budgeting**: Dynamically caps each provider's `self.timeout` to the remaining global retrieval deadline budget (with a safety floor of 1.0s and guaranteed restoration in a `finally` block), ensuring slow sequential queries never exceed the overall timeout.
- **Cooperative Cancellation**: Checks `CURRENT_CANCEL_TOKEN` before each provider and allows in-flight HTTP requests to terminate early when a track is skipped.
- **Specialized Parsers (`backend/providers/lyrics/parsers/`)**:
  - `ttml.py`: Preserves zero-millisecond timestamps (`is not None` vs falsy checks), handles container offset inheritance (`<body>`/`<div>`), supports parent-relative timings, and rejects invalid framerates.
  - `lrc.py`: Correctly handles multi-timestamp lines (`[00:10.00][00:25.00]`), global offset tags (`[offset:+/-ms]`), and empty instrumental lines.
  - `qrc.py` and `lyricsfile.py`: High-precision syllable and word timing parsers.

#### B. Rust Lyrics Engine (`src/lyrics/`)
- **Background Worker Actor (`worker.rs`)**:
  - Runs in an isolated background thread receiving `LyricsCommand::Fetch`, `Clear`, and `Shutdown`.
  - Dispatches requests using an atomic `generation` counter. Stale results from superseded tracks are dropped automatically.
  - Deduplicates repeated `Fetch` requests for the active track while tracking transient failures (`last_track_failed`), explicitly allowing retries after a failure without getting stuck in `Failed`.
- **Persistent Disk Cache (`cache.rs`)**:
  - SHA-256 content-hashed files stored under `$XDG_CACHE_HOME/ansimuz/lyrics/entries/`.
  - In-memory index (`index.json`) tracking LRU access and byte size.
  - Self-healing recovery: Automatically rebuilds or resets if the index file is corrupted or version-mismatched.
  - LRU pruning: Evicts oldest entries when total cache size exceeds configured bounds.
- **State-Preserving Synchronizer (`synchronizer.rs`)**:
  - Receives live playback position updates from MPV.
  - Handles seeking forwards and backwards, pause/resume, and repeat-one loops without losing position.
  - Enforces global chronological ordering across multi-vocal tracks (lead vocals, duets, and background channels).
  - Explicit failure reset: Distinguishes `PlayerEvent::Ended` from `PlayerEvent::Failed`, immediately resetting sync on errors instead of marking songs as completed.
- **Terminal UI (`src/ui/screens/lyrics.rs`)**:
  - Multi-vocal layout: Lead vocals left-aligned (`▶`), secondary duet singer right-aligned (`◀`), and background vocals styled in dim italics (`▷`).
  - Zero-allocation rendering: Uses borrowed `WordItem` and `WordSpan` slices rather than cloning word vectors every frame.
  - Explicit scroll policy: Viewport automatically follows the active lyric. When manual scroll is triggered (`k`/`j`/`PageUp`/`PageDown`), an indicator badge is shown, and pressing `c` re-centers and resumes auto-scroll.
  - Transition guard: `resolve_sync_point` verifies track and generation identity to prevent flashing stale active lyrics across song changes.

---

### 2. Discord Rich Presence (RPC) Subsystem

The Discord Rich Presence subsystem (`src/discord/`) integrates real-time playback state with Discord's desktop client over local Inter-Process Communication (IPC).

1. **Activity Builder (`src/discord/activity.rs`)**:
   - Constructs Discord `Activity` payloads (`ActivityType::Listening`).
   - Timestamps: Live start and end timestamps calculated for playing tracks, with timestamps omitted when paused.
   - Interactive Buttons: "Listen on YouTube Music" or "Listen on Spotify" (pointing to public canonical URLs) and "Get ANSImuz". Temporary streaming URLs are strictly rejected.
   - Truncation: Safe UTF-8 grapheme truncation preventing multibyte panic or Discord API rejection.
   
2. **IPC Client & Transport (`src/discord/client.rs` & `vendor/presenceforge/`)**:
   - Cross-platform local IPC: Unix-domain sockets (`/run/user/.../discord-ipc-0`) on Linux, and Windows Named Pipes (`\\.\pipe\discord-ipc-0`) on Windows.
   - Offline safety: If Discord is closed or unreachable, calls return `DiscordError::NotConnected` safely without blocking the application.

3. **Background Worker Actor (`src/discord/worker.rs`)**:
   - Supervised background thread receiving `DiscordCommand` events.
   - Delays initial presence publication briefly (`ARTWORK_GRACE_PERIOD`) for unresolved artwork before falling back to the default logo, syncing position cleanly afterward.
   - Coalesces rapid seeks via `SyncScheduler` (`SEEK_DEBOUNCE = 600ms`, `MIN_SEEK_SYNC_INTERVAL = 3s`, `MAX_IPC_UPDATES_PER_WINDOW = 4` per `RATE_LIMIT_WINDOW = 20s`) so Discord Gateway rate limits never drop final positions.
   - Auto-reconnection with exponential backoff: 5s → 10s → 20s → 40s → capped at 60s. Backoff resets immediately upon successful handshake.
   
4. **Artwork Pipeline (`src/discord/artwork/`)**:
   - Format detection, dimension checks, 1:1 square center-cropping + `Lanczos3` JPEG normalization (`JPEG_QUALITY = 92`), YouTube `maxresdefault` → `hqdefault` fallback, multipart uploaders (Imgdb, Catbox, Litterbox), SSRF validation, and persistent disk caching with LRU pruning.

---

### 3. Playback Subsystem Architecture (Native libmpv & CLI Fallback)

The playback subsystem (`src/playback/` and `native/mpv/`) manages audio playback, stream decoding, volume control, seeking, track transition lifecycles, and background stream prefetching.

#### A. Dual-Backend Strategy
ANSImuz supports two interchangeable playback engines behind a unified facade (`AudioPlayer` in `src/playback/player.rs`):
- **Native libmpv Backend (`NativeBackend` in `src/playback/native_backend.rs`)**:
  Enabled by default via the `native-mpv` Cargo feature. It links directly against `libmpv-2.dll` on Windows and `-lmpv` on Linux through an isolated C bridge. It eliminates process supervision overhead, removes external CLI binary requirements, and provides instantaneous track replacement. The command-line `mpv` executable is never invoked on either Windows or Linux.
- **CLI Fallback Backend (`CliPlayer` in `src/playback/mpv.rs`)**:
  Used when compiled with `--no-default-features`, or when runtime native initialization fails. It spawns an external `mpv` process and controls it via cross-platform JSON IPC (Unix domain sockets on Linux, Named Pipes on Windows).

#### B. The Native C Bridge (`native/mpv/src/mpv_bridge.c` and `native/mpv/include/ansimuz_mpv.h`)
- **ABI Isolation**: The C bridge encapsulates `mpv_handle` within an opaque pointer (`ansimuz_mpv`). This insulates the Rust FFI layer from upstream libmpv client header drift.
- **Zero-Allocation Track Correlation**:
  Rather than allocating heap ring buffers or traversing recursive playlist node trees, the bridge tracks `current_load_id`, `active_load_id`, `current_entry_id`, and `previous_entry_id` in O(1) storage.
  When a new track loads via `loadfile` replace mode, libmpv emits `MPV_EVENT_END_FILE` for the displaced track. The bridge correlates the displaced track's entry ID with `previous_entry_id` and tags it with `previous_load_id`. The Rust translator drops the displaced stop event without disrupting active track playback.
- **TUI Display & Playback Isolation**:
  Terminal music players are sensitive to background engine logs corrupting terminal cells or stale engine state across transitions. During `ansimuz_mpv_create`, the bridge explicitly sets:
  - `terminal=no` and `msg-level=all=no`: Silences console and stderr logging.
  - `load-scripts=no`: Stops user/external Lua/JS scripts from loading while keeping built-in hooks isolated.
  - `osc=no`, `input-default-bindings=no`, and `input-vo-keyboard=no`: Disables on-screen controllers and keyboard intercepts.
  - `reset-on-next-file=pause`: Clears pause mode automatically whenever a replacement track opens (matched in `NativeBackend::play` and `Translator::set_paused`).
  - `ao` fallback (`wasapi,null` on Windows, `pipewire,pulse,alsa,` on Linux): Respects `ANSIMUZ_MPV_AO` (via both `getenv` and Windows `GetEnvironmentVariableA`) and falls back to `null` audio on headless environments.
  - Direct playback with `ytdl=no` by default: `configure_ytdl(handle, 0, ...)` keeps `mpv`'s built-in `ytdl` hook disabled unless compiled with `--features legacy-ytdl` and configured for system `ytdl`. Direct resolved media URLs and headers flow through `ansimuz_mpv_loadfile_direct`, while `apply_http_headers` explicitly resets `user-agent` (back to the captured `default_user_agent`) and `http-header-fields` (to `""`) on every `ansimuz_mpv_loadfile` and `ansimuz_mpv_loadfile_direct` load so YouTube headers never leak onto subsequent streams.
- **Discrete Property Observation**:
  Registers discrete integer reply tags for `time-pos`, `duration`, `pause`, `volume`, and `mute`. Property change notifications are dispatched without string lookups.
- **Rust Event Translation (`src/playback/native_adapter.rs`)**:
  The `Translator` struct maps raw C event structs into high-level `PlayerEvent` variants (`Position`, `Ended`, `Failed`). It drops events belonging to superseded load IDs, filters high-frequency position ticks, and calls `reset_last_pos()` on `NativeBackend::seek` (`ansimuz_mpv_seek`) so small seeks emit updated positions immediately.

#### C. Headless Stream Prefetching
To ensure gapless transitions between queued tracks, ANSImuz prefetches upcoming songs into the local disk cache:
- When a queued song is scheduled for prefetch, `NativeBackend::prefetch_later` resolves the direct stream URL and HTTP headers via `ytdlp::resolve_stream(url, true)` and invokes `ansimuz_mpv_dump_stream_with_headers` (CLI fallback uses `start_dump_cancellable` with shared `format_mpv_http_headers` arguments).
- A dedicated secondary headless `mpv_handle` is initialized with `stream-dump`, `network-timeout=30`, `ytdl=no` (default), and per-dump `user-agent` / `http-header-fields`.
- The dump loop polls in a background thread while querying Rust's `AtomicBool` cancellation flag safely through an `extern "C"` callback (`ansimuz_mpv_cancel_fn`), avoiding unsynchronized cross-language pointer reads.
- Prefetching enforces CLI-equivalent safety bounds (`64 MiB` maximum dump size, `100 KiB` minimum cached size, and a `600s` timeout), terminating `mpv` via `mpv_terminate_destroy` and deleting incomplete `.part` files on cancellation or limit violations.
- Once completed, the file is atomically renamed into the audio cache directory (`~/.cache/ansimuz/audio/` or `%LOCALAPPDATA%\ansimuz\audio`). When the track plays, it loads instantly from disk.

#### D. Build Automation and DLL Deployment (`build.rs`)
- `build.rs` compiles `native/mpv/src/mpv_bridge.c` using the `cc` crate and links against `mpv.lib` (Windows) or `-lmpv` (Linux). Enabling `--features legacy-ytdl` defines `ANSIMUZ_LEGACY_YTDL=1`.
- On Windows, `build.rs` automatically detects the compiled output directory (`target/debug` or `target/release`) and copies `libmpv-2.dll` directly next to `ansimuz.exe`. Developers and users can run `cargo run` without manually modifying system PATH or copying DLLs.

---

### 4. Embedded yt-dlp & JS Runtime Subsystem (`src/ytdlp/` & `backend/providers/ytdlp/`)

ANSImuz resolves YouTube watch URLs in-process through PyO3 instead of spawning an external `yt-dlp` binary:

- **Two-Tier Client Resolution (`options.py`, `resolver.py`)**: Tier 1 attempts fast non-JS mobile clients (`TIER1_PLAYER_CLIENTS`) first and escalates to JS-backed clients (`FALLBACK_PLAYER_CLIENTS`) only on `StreamUnavailableError` or `ResolverOutdatedError`. Separate `interactive` and `background` locks prevent prefetching from blocking interactive playback.
- **Bundled QuickJS Verification (`runtime.py`)**: Prefers verified fast system runtimes (`deno`, `node`) when present, otherwise selects the SHA-256-verified bundled `qjs` / `qjs.exe` binary (`BUNDLED_QJS_SHA256` for `win32-x64` and `linux-x64`), falling back to system `quickjs`/`bun` or degraded `none` mode.
- **Stream Cache & Single Retry (`src/ytdlp/cache.rs`, `src/app/playback.rs`)**: Caches direct URLs and HTTP headers in a bounded LRU/TTL cache (capped at 30 minutes / expiry margin). On expired direct stream errors (`403`, `410`, `loading failed`, `-13`), playback evicts the cached entry and retries once.
- **Circuit Breaker Classification (`src/ytdlp/python.rs`, `src/ytdlp/types.rs`)**: Opens a 60-second cooldown after 3 resolver/service failures within 120 seconds, while excluding track-specific errors (`TrackNotFoundError`, `GeoBlockedError`, `StreamUnavailableError`, `ValueError`) so broken/geo-locked tracks never block unrelated playback.
- **Opt-In Overlay Updater & Self-Test (`updater.py`, `self_test.py`, `src/music/search.rs`)**: Downloads PyPI wheels verified by SHA-256, runs an offline JS challenge solver check (`--self-test` / `ANSIMUZ_OVERLAY_TEST_DIR`) before activation, guards child self-tests against recursion with `ANSIMUZ_SKIP_OVERLAY_CHECK=1`, and automatically rolls back failed overlays on startup.

---

## Packaging

### Arch Linux (`packaging/arch/`)
The `PKGBUILD` builds the latest `main` (or `ANSIMUZ_RELEASE_TAG`) as `ansimuz-git`. It verifies and extracts `yt-dlp` and `yt-dlp-ejs` wheels into `vendor/`, sets up pinned QuickJS in `runtime/`, installs the binary to `/usr/bin/ansimuz`, and installs `backend/`, `assets/`, `runtime/`, and `vendor/` into `/usr/share/ansimuz/` with `ANSIMUZ_DATA_DIR=/usr/share/ansimuz`. Keep `'!strip'` in `options=('!lto' '!debug' '!strip')` so `makepkg` preserves the pinned SHA-256 of `runtime/qjs`.

To test:
```bash
cd packaging/arch
makepkg -sf
namcap PKGBUILD
sudo pacman -U ansimuz-git-*.pkg.tar.zst
cd /tmp && ansimuz
```

### Fedora / COPR (`packaging/rpm/`)
`packaging/rpm/` contains two RPM specs built in the [`greenbugx/ansimuz`](https://copr.fedorainfracloud.org/coprs/greenbugx/ansimuz/) COPR project (beta SRPMs are built separately in [`greenbugx/ansimuz-beta`](https://copr.fedorainfracloud.org/coprs/greenbugx/ansimuz-beta/)):
- `ansimuz.spec`: Builds ANSImuz from a pinned commit with `python3dist(yt-dlp)`, `python3dist(yt-dlp-ejs)`, and `Recommends: (quickjs or nodejs)`.
- `python-spotifyscraper.spec`: Packages `spotifyscraper` for Fedora.

In `.github/workflows/release.yml`, stable tags validate strictly against `ansimuz.spec`, while SemVer prerelease tags (e.g. `v0.2.0-beta.1`) patch a temporary spec copy with an RPM tilde version (`0.2.0~beta.1`) and the tagged commit without modifying `ansimuz.spec` on `main`. Built RPMs on COPR are downloaded from the **Pulp results** link on each build directory page.

To test locally with `mock`:
```bash
cd packaging/rpm
spectool -g -R ansimuz.spec
rpmbuild -bs ansimuz.spec
mock -r fedora-rawhide-x86_64 --enable-network rebuild ~/rpmbuild/SRPMS/ansimuz-*.src.rpm
```

### Nix Flake (`flake.nix`, `nix/`)
`flake.nix` exposes `packages.x86_64-linux.default`, `overlays.default`, a `devShells.default` development shell, and `nixfmt` as the formatter. `nix/package.nix` builds the default `native-mpv` binary against nixpkgs `mpv-unwrapped`, runs `cargo test` single-threaded with `ANSIMUZ_MPV_AO=null` and `ANSIMUZ_REQUIRE_MPV=1` (mirroring CI), and runs `ansimuz --self-test` on the wrapped binary as an install check. `nix/python-spotifyscraper.nix` packages `spotifyscraper`, which is not in nixpkgs. Only x86_64-linux is supported.

The build source is a filtered fileset, so new files the build needs must be added to `src` in `flake.nix`, and flakes only see files tracked by git (`git add` them before building). When `Cargo.lock` or `requirements.txt` change, check that the nixpkgs Python packages still satisfy the pins (e.g. `yt-dlp-ejs<0.9.0`), or run `nix flake update` and rebuild.

To test:
```bash
nix fmt flake.nix nix/
nix build -L
nix flake check -L
./result/bin/ansimuz --self-test
nix develop -c cargo run -- --self-test
```

### Windows Portable Release
The Windows portable ZIP release embeds its own Python 3.14 runtime and QuickJS binary so users do not need Python or `yt-dlp` installed:
1. Compile release binary: `cargo build --release --features native-mpv`.
2. Extract the pinned Python 3.14.5 Windows Embeddable package into `dist/package`.
3. Install hash-locked dependencies into `Lib\site-packages` using `pip install --require-hashes --only-binary=:all: --target dist/package/Lib/site-packages -r requirements.lock`.
4. Configure `python314._pth` with `python314.zip`, `.`, `Lib/site-packages`, `backend`, and `import site`.
5. Copy `ansimuz.exe`, `native/mpv/lib/*.dll`, `LICENSE`, `THIRD-PARTY-LICENSES.md`, `backend/`, `assets/`, `runtime/qjs.exe`, and `runtime/QUICKJS`.
6. Package into `ansimuz-windows-x64.zip` and verify `& ./ansimuz.exe --self-test` in an isolated PATH.

---

## Validation Before Submitting

Before submitting a pull request, verify that all local checks pass cleanly:

```bash
# 1. Check code formatting
cargo fmt --check

# 2. Check compilation across feature combinations
cargo check --all-targets
cargo check --no-default-features --all-targets
cargo check --features "native-mpv legacy-ytdl" --all-targets

# 3. Run Clippy lints across both feature sets (warnings treated as errors)
cargo clippy --all-targets --features native-mpv -- -D warnings
cargo clippy --no-default-features --all-targets -- -D warnings

# 4. Run all Rust unit and integration tests
# Linux:
ANSIMUZ_MPV_AO=null ANSIMUZ_REQUIRE_MPV=1 cargo test --features native-mpv -- --test-threads=1
cargo test --no-default-features

# Windows PowerShell:
$env:ANSIMUZ_MPV_AO="null"
$env:ANSIMUZ_REQUIRE_MPV="1"
$nativeLib = (Resolve-Path "native/mpv/lib").Path
$env:PATH = [string]::Join([System.IO.Path]::PathSeparator, @($nativeLib, $env:PATH))
cargo test --features native-mpv -- --test-threads=1
cargo test --no-default-features -- --test-threads=1

# 5. Run native C bridge tests (Linux) and offline self-test
ANSIMUZ_MPV_AO=null gcc -Wall -Inative/mpv/include -Inative/mpv/tests native/mpv/tests/test_direct.c native/mpv/src/mpv_bridge.c $(pkg-config --cflags --libs mpv) -lm -pthread -o /tmp/bridge_test && /tmp/bridge_test
cargo run --features native-mpv -- --self-test

# 6. Run subsystem-specific test suites
cargo test lyrics                   # Lyrics unit and integration tests
cargo test ytdlp                    # Stream cache, classification, and circuit-breaker tests
cargo test --lib discord::          # Discord activity, worker, and cache tests
cargo test --lib playback::         # Playback engine and IPC transport tests
cargo test --test queue             # Queue operations and cursor focus
cargo test --test queue_playback    # Queue priority, repeat modes, error recovery
cargo test --test resolution        # Async track resolution, stale generation rejection
cargo test --test lifecycle         # Explicit Ended/Failed lifecycle events, track switching
cargo test --test memory_session    # Bounded cache capacities, memory stability
cargo test --test soak_and_concurrency # Soak and UI responsiveness concurrency tests
cargo test --test artwork           # Disk caching, format detection, corruption recovery

# 7. Verify Python syntax and run backend unit tests
python -m py_compile backend/bridge.py backend/exceptions.py backend/artwork/*.py backend/providers/spotify/*.py backend/providers/ytmusic/*.py backend/providers/ytdlp/*.py backend/providers/lyrics/*.py backend/providers/lyrics/parsers/*.py
python -m unittest discover -s backend/tests -p "test_*.py" -v
```

---

## Submitting Pull Requests

1. Create a descriptive feature branch:
   ```bash
   git checkout -b feature/my-new-feature
   ```
2. Make concise, focused commits with meaningful commit messages.
3. Push to your fork and submit a Pull Request targeting the `main` branch.
4. Ensure all CI checks pass. Provide a clear description of the problem, the solution, and how the changes were verified.
