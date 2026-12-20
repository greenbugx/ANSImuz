# Android

This directory contains the Android implementation of ANSImuz and its embedded JavaScript runtime powered by QuickJS.

## Overview

ANSImuz uses [QuickJS](https://bellard.org/quickjs/) as its JavaScript engine. QuickJS is compiled as a native Android extension and integrated into the application through [Chaquopy](https://chaquo.com/chaquopy/), which provides an embedded Python runtime.

The Android implementation uses Python as the runtime integration layer between the native QuickJS engine and the Android application. Java and Kotlin code interact with the runtime through a dedicated host API.

## QuickJS

The project uses a custom-built QuickJS 1.19.4 Android wheel.

| Property | Value |
|---|---|
| Engine | QuickJS 1.19.4 |
| Python ABI | CPython 3.14 |
| Android ABI | arm64-v8a |
| Minimum Android API | 24 |
| Integration | Chaquopy 17.2.0 |
| Native format | Android-compatible Python wheel |

The compiled wheel is maintained as a native dependency. Rebuilding the engine is not required when packaging applications that use the existing wheel.

## Build Environment

The verified Android build configuration uses:

| Component | Version |
|---|---|
| JDK | 21 |
| Gradle | 9.8.1 |
| Android Gradle Plugin | 9.4.1 |
| Chaquopy | 17.2.0 |
| Python | 3.14 |

The existing native wheel can be consumed directly by the Windows Android build environment.

## Runtime Capabilities

The Android runtime provides:

- Independent JavaScript execution contexts
- Persistent JavaScript state
- JavaScript evaluation and result conversion
- Synchronous Java and Python callbacks
- Asynchronous Android callbacks
- JavaScript Promise and async/await support
- Memory and stack limits
- JavaScript execution time limits
- Asynchronous evaluation cancellation
- Context destruction and resource cleanup

The runtime uses a dedicated execution thread to serialize QuickJS operations and maintain context thread ownership.

## Compatibility

The native QuickJS library and packaged native dependencies have been inspected for 16 KB ELF segment alignment. APK native-library ZIP alignment has also been verified.

The Android implementation targets the ARM64 Android ABI and supports Android API 24 and later.

## Architecture Documentation

For the complete technical explanation, including runtime architecture, component responsibilities, execution flow, native compilation, Android integration, compatibility and implementation details, see:

**[Android Architecture](../docs/ARCHITECTURE.md)**

## License and Third-Party Software

QuickJS is distributed under its applicable upstream license. Chaquopy and other third-party components remain subject to their respective licenses. Check [THIRD-PARTY LICENSES](THIRD-PARTY-LICENSES.md) for more details.
