# Android

This directory contains the Android implementation of ANSImuz. It reuses the existing Python YouTube resolver (`backend/providers/ytdlp`) through [Chaquopy](https://chaquo.com/chaquopy/) and executes `yt-dlp-ejs` JavaScript challenges using a packaged **QuickJS-NG `v0.18.0`** ARM64 executable (`libqjs.so`).

An earlier embedded **QuickJS 1.19.4** Python wheel integration (`ansimuz.runtime.quickjs` / `ChaquopyQuickJSRuntime`) is currently retained in the repository for experimental runtime tests, but it is **not** used by the music backend.

## Music Backend Overview

```text
Kotlin (MusicBackendClient on ansimuz-music-backend thread)
  -> Chaquopy (CPython 3.14.8)
  -> ansimuz.music.bridge (narrow JSON boundary)
  -> backend/exceptions.py + backend/providers/ytdlp/* (synced by Gradle)
  -> yt-dlp 2026.11.23 + yt-dlp-ejs 0.8.0
  -> QuickJS-NG v0.18.0 (applicationInfo.nativeLibraryDir/libqjs.so)
```

- **Single source of truth:** Gradle's `syncBackendPythonSources` task packages `backend/exceptions.py` and `backend/providers/ytdlp/*.py` directly from the parent repo without duplicating resolver logic or bundling desktop-only providers (`spotify`, `ytmusic`, `lyrics`, `artwork`).
- **Pinned dependencies** (from `../requirements.lock`): `yt-dlp==2026.11.23`, `yt-dlp-ejs==0.8.0`, `requests==2.34.2`, `urllib3==2.8.0`, `certifi==2026.11.20`, `idna==3.20`, `charset-normalizer==3.5.3`.
- **Android paths:** `cacheDir/ytdlp` (`XDG_CACHE_HOME`), `filesDir/ansimuz` (`ANSIMUZ_DATA_DIR`, `HOME`), `cacheDir/tmp` (`TMPDIR`, `tempfile.tempdir`), `filesDir/logs/ytdlp.log`, and `nativeLibraryDir/libqjs.so`.
- **Executable packaging:** `packaging.jniLibs.useLegacyPackaging = true` (`android:extractNativeLibs="true"`) allows Android to extract `libqjs.so` into `applicationInfo.nativeLibraryDir` with execute permission under `targetSdk = 35` without root or writable-dir execution.
- **Security hygiene:** Signed stream URLs and HTTP headers are redacted in `ResolvedAudioStream.toString()` and never logged.

## JavaScript Runtimes

| Artifact | Engine / Version | Role | Packaging |
|---|---|---|---|
| `app/src/main/jniLibs/arm64-v8a/libqjs.so` | QuickJS-NG `v0.18.0` | Active `yt-dlp-ejs` challenge solver executable | Native lib (`1,225,680` bytes, 16 KB `LOAD` aligned, SHA-256 verified at runtime) |
| `third_party/quickjs/quickjs-1.19.4-cp314-cp314-android_24_arm64_v8a.whl` | QuickJS `1.19.4` | Retained experimental Python `quickjs.Context` runtime (unused by `ansimuz.music`) | Chaquopy Python wheel (`arm64-v8a`, API 24+) |

To rebuild `libqjs.so` reproducibly from pinned upstream `quickjs-ng` `v0.18.0` source:

```powershell
.\scripts\build_qjs_android.ps1
```

Its pinned SHA-256 checksum is recorded in [`third_party/quickjs-ng/SHA256SUMS`](third_party/quickjs-ng/SHA256SUMS) and `../runtime/QUICKJS` (`QJS_ANDROID_ARM64_SHA256`).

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

Run the live YouTube stream resolution test with an explicit public URL:

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.music.MusicBackendIntegrationTest#liveYouTubeStreamResolutionPreservesHeadersAndRepeatsCleanly `
  -e youtube_url "https://www.youtube.com/watch?v=jNQXAC9IVRw" `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

Run the isolated shutdown test for the retained experimental `ChaquopyQuickJSRuntime`:

```powershell
adb shell am instrument -w -r `
  -e class com.greenbugx.ansimuz.runtime.quickjs.ChaquopyQuickJSShutdownTest `
  -e runShutdownTest true `
  com.greenbugx.ansimuz.test/androidx.test.runner.AndroidJUnitRunner
```

## Compatibility

Both `libqjs.so` (QuickJS-NG `v0.18.0`, linked only against `libm.so`, `libdl.so`, and `libc.so`) and the retained QuickJS `1.19.4` native extension are built with 16 KB ELF `LOAD` segment alignment (`-Wl,-z,max-page-size=16384`). The Android implementation targets `arm64-v8a` and Android API 24+.

## Architecture Documentation

For the full technical reference covering both the music backend integration and the retained experimental QuickJS Python runtime, see:

**[Android Architecture](../docs/ARCHITECTURE.md)**

## License and Third-Party Software

QuickJS, QuickJS-NG, `yt-dlp`, `yt-dlp-ejs`, Chaquopy, and other third-party components remain subject to their respective licenses. Check [THIRD-PARTY LICENSES](THIRD-PARTY-LICENSES.md) for more details.
