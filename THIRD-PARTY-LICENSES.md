## PresenceForge

Copyright (c) Sreehari425

Source: https://github.com/Sreehari425/presenceforge

Licensed under either the [Apache License 2.0](./vendor/presenceforge/LICENSE-APACHE) or [MIT License](./vendor/presenceforge/LICENSE-MIT).

Vendored and modified by GreenBugX(0xNA) for ANSImuz.

## libmpv

Copyright (c) mpv developers

Source: https://github.com/mpv-player/mpv

Binary distribution packages (Windows dev builds): https://github.com/shinchiro/mpv-winbuild-cmake

Licensed under the GNU Lesser General Public License version 2.1 or later (LGPL-2.1-or-later) or GNU General Public License version 2 or later (GPL-2.0-or-later).

## QuickJS-NG

Copyright (c) 2017-2026 Fabrice Bellard, Charlie Gordon, Ben Noordhuis, and Saul Ibarra Corretge

Source: https://github.com/quickjs-ng/quickjs

Pinned binary release: v0.18.0 (`qjs-windows-x86_64.exe` and `qjs-linux-x86_64`, verified by SHA-256).

Licensed under the [MIT License](https://github.com/quickjs-ng/quickjs/blob/v0.18.0/LICENSE).

## yt-dlp

Authors and contributors: yt-dlp project

Source: https://github.com/yt-dlp/yt-dlp

Distributed as pure-Python package (`yt-dlp` wheel) without standalone GPL-bundled binaries.

Released under [The Unlicense](https://github.com/yt-dlp/yt-dlp/blob/master/LICENSE).

## yt-dlp-ejs

Authors and contributors: yt-dlp project

Source: https://github.com/yt-dlp/ejs

License expression: `Unlicense AND MIT AND ISC` (solver package under The Unlicense, bundled `meriyah` under ISC License, bundled `astring` under MIT License).

## CPython (Windows Embedded Distribution)

Copyright (c) 2001-2026 Python Software Foundation

Source: https://www.python.org/downloads/windows/

Licensed under the [Python Software Foundation License Version 2](https://docs.python.org/3/license.html).

## JetBrains Annotations

Copyright (c) 2000-2016 JetBrains s.r.o.

Source: https://github.com/JetBrains/java-annotations

Dependency: `org.jetbrains:annotations-java5:15.0`

Licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).

## SQLite

Source: https://www.sqlite.org/

The SQLite core library is dedicated to the public domain.

## zlib

Copyright (C) 1995-2026 Jean-loup Gailly and Mark Adler

Source: https://zlib.net/

Compression library used by the Python runtime.

Licensed under the [zlib License](https://zlib.net/zlib_license.html).

## bzip2

Copyright (C) 1996-2019 Julian R Seward

Source: https://sourceware.org/bzip2/

Compression library used by the Python runtime.

Licensed under the bzip2 License.

## XZ Utils (liblzma)

Source: https://github.com/tukaani-project/xz

Library used by Python's LZMA compression support.

Licensed under the BSD Zero Clause License (0BSD).

## libffi

Copyright (c) 1996-2026 Anthony Green, Red Hat, Inc and others.

Source: https://github.com/libffi/libffi

Foreign Function Interface library used by Python's ctypes implementation.

Licensed under the MIT License.

## Android App Dependencies

The Android app is a Kotlin-native implementation and ships the following third-party software. Versions are pinned in `[libs.versions.toml](./android/gradle/libs.versions.toml)`.

### AndroidX / Jetpack

Source: https://developer.android.com/jetpack

Includes Jetpack Compose, Material 3, Activity Compose, Media3 (`1.11.1`), Room (`2.8.5`), Test Ext JUnit, and Test Runner.

Licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).

### Kotlin and kotlinx.coroutines

Source: https://github.com/JetBrains/kotlin and https://github.com/Kotlin/kotlinx.coroutines

Kotlin standard library, Compose compiler plugin, KSP-generated code, and `kotlinx-coroutines-android` (`1.11.0`).

Licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).

### Ktor and OkHttp

Source: https://github.com/ktorio/ktor and https://square.github.io/okhttp/

Ktor client (`3.6.2`, core/OkHttp/content-negotiation/kotlinx-json) and the OkHttp HTTP engine transitively shipped with it.

Licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).

### Coil

Source: https://github.com/coil-kt/coil

Version: `2.7.0` (`coil-compose`, used for artwork loading and caching).

Licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).

### org.json

Source: https://github.com/stleary/JSON-java

Version: `20160810` (unit-test JSON parsing dependency).

Licensed under the JSON License.

### InnerTubeX

Source: https://github.com/MetrolistGroup/innertubex

Pinned version: `c49be6d7f7e00763bbe2879e0e16c0ef01ab3b2e` (post-`v0.14.0` commit containing the visionOS connection/visitor recovery and refused-response HTTP status fixes; commit `c49be6d7f7e00763bbe2879e0e16c0ef01ab3b2e`).

Used for YouTube Music catalog page APIs and audio stream extraction.

Licensed under the GNU General Public License version 3 (GPL-3.0).

### quackjs

Source: https://github.com/MetrolistGroup/quackjs

Version: `0.1.4` (hosted JavaScript runtime transitively bundled by InnerTubeX).

Licensed under the GNU General Public License version 3 (GPL-3.0).

### Monochrome

Source: https://github.com/monochrome-music/monochrome

Monochrome's discovery service (`conductor.monochrome.st`) powers the Android Home feed recommendations. Monochrome was also used as read-only workflow research for recommendation seeding and provider metadata normalization.

Licensed under the Apache License 2.0.
