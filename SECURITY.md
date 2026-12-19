# Security Policy

## Scope

This policy describes the reporting guidance and implemented security controls in **ANSImuz** (`ansimuz` version `0.2.0-beta.1` in [Cargo.toml](Cargo.toml), licensed under [LICENSE](LICENSE)).

ANSImuz is a Rust terminal application built on the 2024 edition with a C FFI bridge to `libmpv`, a PyO3 (`abi3-py311`) bridge to an embedded Python backend (`backend/`), and a vendored Discord IPC crate (`vendor/presenceforge`).

## Reporting a Vulnerability

This repository does not define a dedicated security contact email address in [Cargo.toml](Cargo.toml), [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md), or `.github/`.

If you discover a security vulnerability:

1. Do not post exploit payloads, credentials, tokens, or reproduction instructions that could put users at risk in public GitHub issues.
2. Check whether Private Vulnerability Reporting is available on the repository at `https://github.com/greenbugx/ANSImuz` and submit the report privately if enabled.
3. If private advisory reporting is unavailable, open a minimal public issue asking maintainers for a private contact channel before sharing technical details.

Include affected file paths, commit hash or release tag, reproduction conditions, and potential impact.

## Implemented Security Controls

The following controls exist in the repository source code today:

### URL Allowlisting and Extraction Restrictions

- **Media URL classification (`src/music/search.rs`)**: `classify_media_url` accepts only `http` or `https` URLs without embedded usernames or passwords on explicit hostnames (`open.spotify.com`, `play.spotify.com`, `youtube.com`, `www.youtube.com`, `m.youtube.com`, `music.youtube.com`, and `youtu.be`).
- **Spotify URL parsing (`backend/providers/spotify/spotify.py`)**: `_parse_spotify_entity` restricts web links to `http` or `https` on `open.spotify.com` and `play.spotify.com`, rejects whitespace, accepts explicit `spotify:track:`, `spotify:playlist:`, and `spotify:album:` URIs, and rejects personal `collection` links rather than attempting authenticated scraping.
- **yt-dlp extraction guardrails (`backend/providers/ytdlp/options.py`)**:
  - `assert_allowed_url` permits only `https` URLs without embedded credentials on `youtube.com`, `www.youtube.com`, `m.youtube.com`, `music.youtube.com`, and `youtu.be`.
  - `apply_hermetic_globals` clears `yt_dlp.globals.plugin_dirs.value` and sets `yt_dlp.globals.all_plugins_loaded = True` to prevent external user plugin execution.
  - `build_params` sets `remote_components = []` and restricts `allowed_extractors` to `^youtube$` (`^youtube(?::(?:tab|playlist))?$` for flat playlist extraction, capped at `MAX_PLAYLIST_TRACKS = 500`).

### Cryptographic Integrity Checks

- **Bundled JavaScript runtime verification (`backend/providers/ytdlp/runtime.py`)**: Bundled QuickJS `v0.18.0` binaries (`qjs` on Linux, `qjs.exe` on Windows) are verified against pinned SHA-256 digests (`BUNDLED_QJS_SHA256`) via `_verify_sha256` before use.
- **Verified yt-dlp overlay updates (`backend/providers/ytdlp/updater.py`)**: Release metadata is fetched from `https://pypi.org/pypi/yt-dlp/json`, each downloaded wheel is checked against its 64-character hexadecimal SHA-256 digest before staging into the user overlay directory, and rollback is retained if verification or `self_test` fails.
- **Windows libmpv setup (`scripts/setup_mpv_windows.ps1`)**: Verifies the pinned `libmpv` archive checksum defined in `native/mpv/WINDOWS_LIBMPV`.

### Artwork Parsing, Bounds, and Upload Validation

- **Image decode limits (`src/artwork/decode.rs`, `src/discord/artwork/downloader.rs`)**: Downloaded images enforce `MAX_IMAGE_BYTES = 8 MB`, maximum width and height of `4096` pixels, `MAX_ALLOC_BYTES = 64 MB`, minimum dimension checks (`MIN_ARTWORK_SIDE = 200` for decoded terminal art, `MIN_DIMENSION = 10` for normalization), and gray placeholder rejection.
- **HTTPS artwork downloads (`src/discord/artwork/downloader.rs`)**: `ArtworkDownloader` accepts only `https://` source URLs.
- **SSRF protection on upload responses (`src/discord/artwork/uploader.rs`)**: `validate_public_host` rejects authorities containing `@`, rejects `localhost`, and blocks loopback, private, link-local, unspecified, multicast, CGNAT (`100.64.0.0/10`), benchmark (`198.18.0.0/15`), IPv4-mapped IPv6, and unique-local IPv6 (`fc00::/7`) targets.
- **Discord RPC button sanitization (`src/discord/activity.rs`)**: `is_valid_button_url` permits only `http://` or `https://` URLs within length bounds and without whitespace, and `public_track_url_from_track` prevents temporary CDN streaming URLs from being published as clickable Discord buttons.

### Cache and Process Hygiene

- **Atomic cache writes (`src/config/mod.rs`)**: Disk cache files are written to temporary `.part` files and renamed atomically, with stale `.part` files removed on startup.
- **Cache epoch invalidation (`src/config/mod.rs`, `src/artwork/cache.rs`)**: Clearing caches increments the global cache epoch so in-flight background downloads discard stale results instead of repopulating cleared directories.
- **File-only yt-dlp diagnostics (`backend/providers/ytdlp/options.py`)**: `_FileOnlyLogger` routes `yt-dlp` warnings and errors to rotating log files (`maxBytes = 524288`, `backupCount = 2`) away from stdout and stderr.
- **No external shell commands for native playback (`src/playback/native_mpv.rs`)**: Native playback invokes `libmpv` directly through C FFI rather than spawning a shell.

## Non-Goals and User Responsibility

- ANSImuz connects to third-party services (YouTube, YouTube Music, Spotify public web endpoints, lyrics providers, PyPI for optional `yt-dlp` updates, and Discord artwork upload hosts when Discord Rich Presence and Discord artwork are enabled) over the network.
- Enabling **Discord RPC** sends current track metadata and selected cover art to the configured Discord client and image hosts (`imgdb`, `catbox`, or `litterbox`). Users who do not want this network activity can keep `discord.enabled = false` or `discord.artwork_enabled = false` in `settings.toml`.
