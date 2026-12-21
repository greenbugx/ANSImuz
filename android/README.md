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

## Compatibility

`libqjs.so` (QuickJS-NG `v0.18.0`, PIE `AArch64`) links only against Android system libraries (`libm.so`, `libdl.so`, `libc.so`) and is built with 16 KB ELF `LOAD` segment alignment (`-Wl,-z,max-page-size=16384`). The Android application targets `arm64-v8a` and Android API 24+.

## License and Third-Party Software

QuickJS-NG, `yt-dlp`, `yt-dlp-ejs`, Chaquopy, and other third-party components remain subject to their respective licenses. Check [THIRD-PARTY LICENSES](THIRD-PARTY-LICENSES.md) for more details.
