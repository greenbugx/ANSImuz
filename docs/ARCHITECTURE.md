# Android

This section documents the Android Architecture, covering the following parts:

- [QuickJS Runtime Architecture](#quickjs-runtime-architecture)
- [Music Backend Integration](#music-backend-integration-yt-dlp-yt-dlp-ejs-and-quickjs-ng)

## QuickJS Runtime Architecture

This document describes the Android implementation of the embedded QuickJS runtime. It is written as a platform architecture reference and focuses on how the Android integration works, how the native engine is built, how the application communicates with JavaScript, and what has been validated.

## Contents

1. [Purpose and scope](#1-purpose-and-scope)
2. [Architecture at a glance](#2-architecture-at-a-glance)
3. [Android host API](#3-android-host-api)
4. [Chaquopy and the Python runtime](#4-chaquopy-and-the-python-runtime)
5. [Runtime and context management](#5-runtime-and-context-management)
6. [JavaScript execution and values](#6-javascript-execution-and-values)
7. [Synchronous host callbacks](#7-synchronous-host-callbacks)
8. [Promises and pending JavaScript jobs](#8-promises-and-pending-javascript-jobs)
9. [Asynchronous Android callbacks](#9-asynchronous-android-callbacks)
10. [Threading and execution order](#10-threading-and-execution-order)
11. [Resource limits, cancellation, and cleanup](#11-resource-limits-cancellation-and-cleanup)
12. [How the native QuickJS build was produced](#12-how-the-native-quickjs-build-was-produced)
13. [Android packaging and build configuration](#13-android-packaging-and-build-configuration)
14. [16 KB page-size compatibility](#14-16-kb-page-size-compatibility)
15. [Functional validation](#15-functional-validation)
16. [Production security and operational boundaries](#16-production-security-and-operational-boundaries)
17. [Known-good technical baseline](#17-known-good-technical-baseline)

---

## 1. Purpose and scope

The Android integration embeds the QuickJS JavaScript engine inside an Android application. The application can create isolated JavaScript environments, execute scripts, receive results, and expose selected Android capabilities to JavaScript.

The native engine is accessed through its Python binding. Chaquopy supplies CPython inside the Android application and connects Java or Kotlin code to Python. A controlled host API sits above this integration so Android application code does not need to manage native QuickJS objects directly.

The design separates application code, the Java-to-Python boundary, runtime coordination, and the native JavaScript engine. This separation keeps the native engine independent from Android screens and user interface lifecycle code.

The host controls the capabilities available to JavaScript. Scripts do not receive automatic or unrestricted access to Android classes, services, storage, or application data. The application makes specific operations available by registering named callbacks.

## 2. Architecture at a glance

The Android runtime has four main layers.

1. **Android application layer**. Application code creates contexts, submits scripts, registers callbacks, receives results, and controls shutdown.
2. **Java host API**. The host API initializes Chaquopy and sends runtime operations through a single-thread execution queue. Its public operations return `CompletableFuture` values so callers do not need to block the Android UI thread.
3. **Chaquopy and Python runtime layer**. Chaquopy runs CPython on Android. Python coordinates contexts, callback registrations, JSON conversion, Promise completion, and QuickJS resource controls.
4. **Native QuickJS layer**. The compiled Python extension connects CPython to the native QuickJS engine and provides JavaScript execution.

```mermaid
flowchart TB
    APP[Android application code<br/>Java or Kotlin]
    HOST[Java host API]
    QUEUE[Single-thread execution queue]
    CHAQUOPY[Chaquopy<br/>Java and Python bridge]
    PYTHON[Python runtime coordinator]
    REGISTRY[Named context registry]
    CONTEXT[JavaScript contexts]
    CALLBACKS[Registered host callbacks]
    BINDING[QuickJS Python binding]
    ENGINE[Native QuickJS engine<br/>Android shared library]

    APP --> HOST
    HOST --> QUEUE
    QUEUE --> CHAQUOPY
    CHAQUOPY --> PYTHON
    PYTHON --> REGISTRY
    REGISTRY --> CONTEXT
    CONTEXT --> BINDING
    CONTEXT <--> CALLBACKS
    BINDING --> ENGINE
```

The Java host API is the entry point for Android code. Python owns the runtime and its contexts. QuickJS owns JavaScript execution and JavaScript global state. Chaquopy connects these layers without requiring the application to implement its own JNI interface.

## 3. Android host API

The Java-facing host API is the application boundary for runtime operations. It initializes the Python environment, obtains the runtime service through Chaquopy, and submits each operation to a dedicated single-thread executor.

The API provides these operations:

- Create a named JavaScript context, optionally with memory, CPU-time, and stack limits.
- Evaluate JavaScript and receive a JSON result.
- Evaluate asynchronous JavaScript and receive a `CompletableFuture` which completes when the top-level Promise settles.
- Execute a JavaScript source file.
- Register and unregister synchronous Android callbacks.
- Register and unregister asynchronous Android callbacks.
- Complete an asynchronous Android callback using its request ID.
- Cancel a pending asynchronous JavaScript evaluation.
- Destroy an individual context.
- Shut down the runtime and release its contexts.

A synchronous Android callback receives its arguments as a JSON array and returns JSON text. An asynchronous Android callback receives a request ID and a JSON argument array. It starts the Android operation and returns control. When the operation finishes, the application reports success or failure through the host API using the request ID.

The host API returns futures instead of requiring the caller to wait synchronously. This is important because JavaScript execution can take time, and Android UI code must not block while waiting for it.

## 4. Chaquopy and the Python runtime

Chaquopy embeds CPython in the Android application. Java starts Python with the Android platform integration, obtains the Python runtime, loads the runtime coordinator, and invokes operations through Chaquopy's Python object interface.

The Windows CPython 3.14 installation is used for build-time Python operations. It is not the interpreter running inside the installed Android application. On Android, Chaquopy packages and runs its own CPython 3.14 runtime.

The Python layer manages one runtime instance and a registry of named JavaScript contexts. It translates operations from Java into context operations and converts return values and errors back into values which Java can consume.

> [!WARNING]
> Chaquopy does not compile QuickJS in this arrangement. The native QuickJS extension is cross-compiled separately into an Android wheel. Chaquopy installs that prebuilt wheel into the application and provides the Python runtime which loads it.

## 5. Runtime and context management

The runtime coordinator maintains a registry which maps context names to independent JavaScript contexts. Each context owns its own QuickJS execution state, global environment, callback registrations, configuration, and asynchronous evaluation state.

A context is created on the dedicated runtime thread. It records the thread which created it and checks that later operations use the same thread. Calling a context from another thread raises a context-thread error.

Separate contexts have separate JavaScript global environments. Variables, functions, and other global state created in one context are not visible in another context.

The context lifecycle is:

1. Android requests a named context.
2. The host API queues the request on the runtime thread.
3. Chaquopy passes the request into Python.
4. The runtime coordinator creates the context and stores it in the context registry.
5. The context initializes its native QuickJS state, applies configured resource limits, and installs its callback bridge.
6. The application evaluates scripts and uses callbacks through that context.
7. On destruction, the runtime removes the context from the registry, clears callback references, runs QuickJS garbage collection, and releases its reference to the native context.

```mermaid
sequenceDiagram
    participant App as Android application
    participant Host as Java host API
    participant Queue as Runtime thread
    participant Python as Python coordinator
    participant Registry as Context registry
    participant Context as JavaScript context

    App->>Host: Create named context
    Host->>Queue: Queue creation request
    Queue->>Python: Create context
    Python->>Registry: Add context by name
    Registry->>Context: Initialize native context
    Context-->>Queue: Context ready
    Queue-->>App: Complete future
    App->>Host: Destroy context
    Host->>Queue: Queue destruction request
    Queue->>Python: Destroy named context
    Python->>Registry: Remove context
    Registry->>Context: Clear references and release state
    Queue-->>App: Complete future
```

The runtime can close all registered contexts during shutdown. In a production application, ownership of the runtime should be managed independently from short-lived Activity instances. A screen should use the runtime rather than being responsible for owning native execution state.

## 6. JavaScript execution and values

For synchronous evaluation, Android submits a context name and JavaScript source. The request is placed on the runtime thread, passed through Chaquopy, and evaluated in the selected QuickJS context. The result is converted to JSON text and returned through the future.

For example, JavaScript can return an object:

```javascript
({
    message: "Hello from QuickJS",
    answer: 42
})
```

The Android host receives JSON text:

```json
{"message":"Hello from QuickJS","answer":42}
```

The current host boundary uses JSON-compatible values. Strings, numbers, booleans, arrays, objects, and `null` can cross the boundary. A JavaScript object is serialized before it is returned to Java. Functions, live JavaScript object handles, arbitrary Java objects, and native QuickJS pointers are not transferred directly.

Errors are propagated to the host as failed futures or exceptions. The JavaScript error message and stack information are preserved where available.

## 7. Synchronous host callbacks

Each JavaScript context exposes two controlled namespaces.

```javascript
const pythonResult = Python.call("calculate", 10, 20)
const androidResult = Android.call("deviceInfo")
```

`Python.call()` invokes a Python function registered by the runtime. `Android.call()` invokes a callback registered by the Android application.

When JavaScript invokes a callback, the bridge serializes the arguments into a JSON array and dispatches the call through a Python callable installed in the context. Python looks up the registered name, invokes the matching function, and serializes the result into a response envelope.

A successful response contains a success indicator and a JSON-compatible value. A failed response contains an error message. The JavaScript wrapper returns the value or throws a JavaScript error.

```mermaid
sequenceDiagram
    participant JS as JavaScript
    participant Bridge as Callback bridge
    participant Python as Python callback registry
    participant Host as Android application

    JS->>Bridge: Android.call(name, arguments)
    Bridge->>Python: Dispatch name and JSON arguments
    Python->>Python: Find registered callback
    Python->>Host: Invoke Java callback
    Host-->>Python: Return JSON result
    Python-->>Bridge: JSON response envelope
    Bridge-->>JS: Return value or throw error
```

The application controls which callback names are available. Each callback must validate its argument count and types, enforce application permissions, and avoid exposing operations which the calling script should not be allowed to perform.

## 8. Promises and pending JavaScript jobs

QuickJS is an embedded JavaScript engine. It does not automatically provide the browser event loop. The host must execute pending JavaScript jobs so Promise reactions and other queued JavaScript work can run.

The runtime uses the QuickJS pending-job execution API to drain this queue. Asynchronous evaluation wraps the submitted source in an async function and observes its returned Promise. When the Promise settles, the runtime records either a JSON-compatible result or an error. The host then receives the final result through its future.

This supports JavaScript-native Promises, Promise chains, `Promise.all`, nested async functions, and `await` when the Promise can settle using jobs available to QuickJS.

```mermaid
flowchart TD
    START[Android submits asynchronous source]
    WRAP[Wrap source in an async function]
    EXECUTE[Execute in QuickJS]
    PUMP[Drain pending QuickJS jobs]
    SETTLED{Top-level Promise settled?}
    MORE{Another pending job available?}
    WAIT[Keep evaluation pending]
    SERIALIZE[Serialize result or error]
    COMPLETE[Complete Java future]

    START --> WRAP --> EXECUTE --> PUMP --> SETTLED
    SETTLED -- Yes --> SERIALIZE --> COMPLETE
    SETTLED -- No --> MORE
    MORE -- Yes --> PUMP
    MORE -- No --> WAIT
```

The pending-job pump has a maximum job count to prevent an unbounded drain. One context supports one active top-level asynchronous evaluation at a time. That evaluation may still issue multiple concurrent Android callback requests.

## 9. Asynchronous Android callbacks

`Android.callAsync(name, ...args)` returns a JavaScript Promise. It is intended for Android operations which finish later, including work scheduled on a background executor.

The callback bridge creates a unique request ID and invokes the registered Android asynchronous callback. The callback receives the request ID and JSON arguments, starts the operation, and returns control. When the Android operation finishes, the application submits the result to the host API with the request ID, a success indicator, and a JSON payload.

The host API queues this completion on the same runtime thread which owns the QuickJS context. The JavaScript bridge finds the Promise handlers associated with the request ID and resolves or rejects the Promise. QuickJS then processes the pending Promise jobs. The future associated with the top-level evaluation completes when the JavaScript execution settles.

```mermaid
sequenceDiagram
    participant JS as JavaScript
    participant Bridge as Callback bridge
    participant Host as Android callback
    participant Work as Background operation
    participant Queue as Runtime thread
    participant Context as QuickJS context

    JS->>Bridge: await Android.callAsync(name)
    Bridge->>Host: Invoke with request ID and arguments
    Host->>Work: Start background operation
    Host-->>Bridge: Return control
    Bridge-->>JS: Create pending Promise
    Work-->>Host: Operation completes
    Host->>Queue: Submit completion with request ID
    Queue->>Context: Resolve or reject Promise
    Context->>Context: Execute pending Promise jobs
    Context-->>Queue: Top-level evaluation settles
    Queue-->>JS: Complete host future
```

Background Android work must never access QuickJS or its Python context directly. It reports completion through the host API, which returns execution to the thread that owns the context.

Cancellation rejects pending JavaScript callback Promises and resumes the JavaScript evaluation. It does not automatically terminate the Android operation which was already started. The underlying operation must support cancellation separately if the application needs to stop it.

## 10. Threading and execution order

Each runtime instance uses a single-thread executor for Python and QuickJS operations. Contexts are created and used on this thread. The context's thread check prevents accidental access from another thread.

Android callbacks may start work on background threads. Those workers must not evaluate JavaScript, manipulate a QuickJS context, or call the Python runtime directly. They return their results by submitting a completion operation through the host API.

Public host operations return `CompletableFuture` values. Android UI code should attach completion handlers and dispatch UI changes to the main thread. It should not synchronously wait for JavaScript execution.

The single-thread model serializes operations across all contexts managed by one runtime instance. It preserves context thread ownership and simplifies callback completion. It does not execute different contexts in parallel.

## 11. Resource limits, cancellation, and cleanup

Each context can be configured with three native QuickJS resource limits.

- **Memory limit**. Configured in bytes. It limits memory allocated by the QuickJS runtime.
- **CPU time limit**. Configured in seconds. It interrupts JavaScript execution when the configured limit is reached.
- **Stack limit**. Configured in bytes. It limits JavaScript stack use and helps stop excessive recursion.

The memory limit is not a total application memory limit. It does not include all allocations made by Python, Java, Android, or unrelated native libraries.

> [!NOTE]
>There is a restriction in the current QuickJS Python binding. When a CPU time limit is enabled, the binding refuses calls from JavaScript into Python and reports `InternalError: Can not call into Python with a time limit set.` As a result, a context which uses the Python or Android callback bridge must not enable the CPU time limit with this binding. CPU-time interruption was validated separately with JavaScript execution which did not call Python. Memory and stack limits were validated on contexts using the runtime.

Cancellation is implemented for an active top-level asynchronous evaluation. It rejects outstanding JavaScript Promises associated with Android callback requests and processes the resulting Promise jobs. Cancellation of the JavaScript evaluation does not itself stop the Android work that originally created those requests.

Context cleanup removes the context from the registry, clears callback references, runs QuickJS garbage collection, and releases the context reference. A destroyed context can no longer be retrieved by its previous name. The same name can be used for a newly created context.

## 12. How the native QuickJS build was produced

The QuickJS Python package was cross-compiled for Android in Ubuntu 24.04 under WSL. The build used a dedicated CPython 3.14 virtual environment. The system Python installation in Ubuntu was left unchanged.

The build toolchain used:

| Component | Configuration |
|---|---|
| Build environment | Ubuntu 24.04 under WSL |
| Build Python | CPython 3.14 |
| Wheel builder | cibuildwheel 4.4.0 |
| Android NDK | r27d, version `27.3.13750724` |
| Target ABI | `arm64-v8a` |
| Minimum Android API in wheel tag | API 24 |
| QuickJS Python package | 1.19.4 |

The Android NDK provides the cross-compiler and Android system libraries required to build the native extension for ARM64 Android. The wheel builder runs the package build with the Android cross-compilation environment rather than producing a Windows or Linux library.

The linker was configured with a 16 KB maximum page-size option:

```text
-Wl,-z,max-page-size=16384
```

The resulting wheel was:

```text
quickjs-1.19.4-cp314-cp314-android_24_arm64_v8a.whl
```

Its native extension was:

```text
_quickjs.cpython-314-aarch64-linux-android.so
```

The wheel was approximately 471.2 KB. Its recorded SHA-256 checksum was:

```text
b81a39f64b6ffb10cf667b2d0c3047d9f7436987d4fdf578c46ffe84700b0176
```

The wheel targets CPython 3.14, Android API 24 or later, and the ARM64 Android ABI. The wheel is a prebuilt binary artifact. The Windows Android application build installs this wheel and does not compile the QuickJS engine again.

Chaquopy did not compile QuickJS in this workflow. The QuickJS extension was cross-compiled in the Linux build environment. Chaquopy installs the finished Android wheel and supplies the Python runtime inside the application.

## 13. Android packaging and build configuration

The Android application was packaged from Windows 11 with this toolchain:

| Component | Version or configuration |
|---|---|
| Build operating system | Windows 11 |
| JDK | Eclipse Temurin 21 |
| Gradle | 9.8.1 |
| Android Gradle Plugin | 9.4.1 |
| Chaquopy | 17.2.0 |
| Build-time Python | CPython 3.14 |
| Android Python runtime | CPython 3.14.8 |
| Android SDK platform | 35 |
| Android Build Tools | 35.0.0 |
| Application ABI | `arm64-v8a` |

The Windows CPython installation is used by the Android build process. At runtime, the application uses the CPython runtime packaged by Chaquopy. The local Android QuickJS wheel is installed as a binary dependency.

The application build uses the Android SDK and Gradle to package the Python runtime, QuickJS extension, Java code, and required native libraries into the APK. The ARM64 ABI configuration matches the architecture of the compiled QuickJS wheel.

The verified debug build command was:

```powershell
.\gradlew.bat --no-daemon :app:assembleDebug
```

## 14. 16 KB page-size compatibility

The native extension was built with a 16 KB maximum page-size linker option. The APK and native libraries were then inspected independently.

### APK ZIP alignment

The APK passed Android ZIP alignment verification with a 16 KB page-size requirement. The uncompressed native libraries in the APK were reported as correctly aligned.

The verification command was:

```powershell
zipalign.exe -c -P 16 -v 4 app-debug.apk
```

The tool completed with `Verification successful`.

### ELF LOAD segments

The native shared libraries packaged in the APK were inspected with the Android LLVM object inspection tools. The inspection included the native libraries under the application ABI directory and the native Python bootstrap libraries.

The QuickJS extension was extracted from the Android wheel and inspected separately. Every inspected LOAD segment in the QuickJS extension reported:

```text
align 2**14
```

This is 16,384-byte alignment. The inspected Chaquopy and Python native libraries also reported 16 KB LOAD segment alignment.

### GNU RELRO

The QuickJS extension's GNU_RELRO range was inspected. Its virtual address and memory size were checked together. The end of the range falls on a 16 KB boundary.

### Runtime execution

The ARM64 application was also executed successfully in a 16 KB page-size Android environment. The runtime test confirmed that the application could load the native QuickJS extension and execute JavaScript in that environment.

The APK ZIP alignment, ELF LOAD alignment, QuickJS GNU_RELRO boundary, and 16 KB runtime execution were all reported as successful.

## 15. Functional validation

The Android runtime completed 34 functional checks across six areas. The original smoke checks were not counted again where they overlapped with later runtime checks.

### Runtime behaviour: 8 checks

1. Create a QuickJS context.
2. Evaluate JavaScript and return a result.
3. Preserve JavaScript state between evaluations.
4. Invoke a registered Python function from JavaScript.
5. Return JSON-compatible data from Python to JavaScript.
6. Keep separate contexts isolated from one another.
7. Propagate JavaScript exceptions through the Python boundary.
8. Propagate Python callback exceptions through the bridge.

### Java host integration: 1 check

1. Create a context and evaluate JavaScript through the Java host API, then receive the JSON result in Java.

### Synchronous Android callbacks: 6 checks

1. Retrieve Android device information through a registered callback.
2. Pass numeric arguments to Java and return the calculated result.
3. Reject an unregistered callback name.
4. Convert a Java exception into a JavaScript error.
5. Confirm callbacks execute away from the Android main thread.
6. Unregister a callback and confirm it is no longer accessible.

### JavaScript Promises: 7 checks

1. Await an immediately resolved Promise.
2. Execute a Promise chain.
3. Execute `Promise.all`.
4. Await a nested async function.
5. Catch a rejected Promise in JavaScript.
6. Propagate an unhandled rejection to Java.
7. Detect a Promise which remains pending when no QuickJS jobs are available.

### Asynchronous Android callbacks: 6 checks

1. Await an Android callback which completes later.
2. Convert a JSON response from Java into a JavaScript object.
3. Complete multiple asynchronous Android callbacks through `Promise.all`.
4. Catch an asynchronous Android failure in JavaScript.
5. Reject an unknown asynchronous callback name.
6. Propagate an unhandled asynchronous rejection to Java.

### Runtime safety and lifecycle: 6 checks

1. Enforce a QuickJS memory limit.
2. Interrupt JavaScript execution with the configured CPU time limit in a context which does not call Python.
3. Enforce the JavaScript stack limit.
4. Cancel a pending asynchronous evaluation and reject its unresolved JavaScript callback Promise.
5. Destroy a context, reject access after destruction, and create a new context using the same name.
6. Create, evaluate, and destroy 100 contexts in sequence.

All 34 functional checks passed in the recorded Android test runs.

## 16. Production security and operational boundaries

The implementation provides a working embedded JavaScript runtime and a controlled Android bridge. The following boundaries are important when integrating it into a production application.

- **CPU time limit and callbacks**. The current Python binding does not permit Python callbacks while a CPU time limit is enabled. Do not enable that limit on a context which uses the Python or Android callback bridge.
- **Total memory use**. The QuickJS memory limit does not cap total process memory. Python, Java, Android, and other native allocations require separate controls.
- **Cancellation propagation**. Cancelling a JavaScript Promise does not automatically stop the Android operation which created it. Connect cancellation to the underlying operation when that operation supports it.
- **Context destruction**. Define how outstanding background operations are handled when their owning context is destroyed or the runtime shuts down.
- **Concurrent evaluations**. A context supports one active top-level asynchronous evaluation at a time. One evaluation can make multiple concurrent asynchronous Android requests.
- **JSON boundary**. Values cross the host bridge as JSON. Live functions, arbitrary Java objects, and native QuickJS object handles are not transferred.
- **Host permissions**. Every registered callback is a capability exposed to JavaScript. Register only operations which the script is allowed to use, and validate all arguments.
- **Untrusted scripts**. The callback bridge is not, by itself, a complete security sandbox for hostile scripts. Scripts from untrusted sources require stronger isolation, explicit permissions, resource policy, and security review.
- **Browser features**. QuickJS does not automatically provide a DOM, browser timers, `fetch`, or a browser event loop. Such APIs must be implemented and exposed by the host when required.
- **Release qualification**. A signed release build, code shrinking, native packaging, application lifecycle, memory use, and the functional regression suite must be validated before public release.

## 17. Known-good technical baseline

| Area | Verified baseline |
|---|---|
| QuickJS Python package | 1.19.4 |
| Python ABI | CPython 3.14 |
| Android wheel target | `android_24_arm64_v8a` |
| Native extension | `_quickjs.cpython-314-aarch64-linux-android.so` |
| Linux build environment | Ubuntu 24.04 under WSL |
| Build NDK | r27d, `27.3.13750724` |
| Wheel builder | cibuildwheel 4.4.0 |
| Android integration | Chaquopy 17.2.0 |
| Android Gradle Plugin | 9.4.1 |
| Gradle | 9.8.1 |
| JDK | 21 |
| Android SDK platform | 35 |
| Android Build Tools | 35.0.0 |
| Android application ABI | `arm64-v8a` |
| Android Python runtime | CPython 3.14.8 |
| Functional checks | 34 passed |
| APK ZIP alignment | 16 KB alignment verified |
| Native ELF LOAD segments | 16 KB alignment verified |
| QuickJS GNU_RELRO boundary | 16 KB alignment verified |
| 16 KB runtime execution | Passed |

> [!NOTE]
> The QuickJS 1.19.4 Python wheel architecture documented above is currently **retained as experimental runtime infrastructure** and is **not** used by the ANSImuz music backend.

---

## Music Backend Integration (`yt-dlp`, `yt-dlp-ejs`, and QuickJS-NG)

### Contents

1. [Overview and Strategy](#overview-and-strategy)
2. [QuickJS-NG `v0.18.0` Android Build & Packaging](#quickjs-ng-v0180-android-build--packaging)
3. [Backend Packaging & Python Dependencies](#backend-packaging--python-dependencies)
4. [Android Filesystem Configuration](#android-filesystem-configuration)
5. [Kotlin-to-Python API (`ansimuz.music`)](#kotlin-to-python-api-ansimuzmusic)
6. [Physical-Device Verification (`b477c2af`, Android 16 / API 36)](#physical-device-verification-b477c2af-android-16--api-36)
7. [Remaining Limitations](#remaining-limitations)

---

### Overview and Strategy

ANSImuz is a music streaming application whose existing Python backend handles YouTube stream resolution through `yt-dlp` and `yt-dlp-ejs`. `yt-dlp`'s built-in `QuickJsRuntime` and `QuickJSJCP` invoke a standalone `qjs`-compatible executable (`[path, '--help']` for version detection and `[path, '--script', temp_file.name]` for EJS challenge solving), rather than the Python `quickjs.Context` API exposed by the retained QuickJS 1.19.4 wheel.

The Android app therefore packages a cross-compiled **QuickJS-NG `v0.18.0`** ARM64 executable as `libqjs.so` alongside the existing Python `providers.ytdlp` resolver—matching the desktop TUI's pinned QuickJS-NG version without introducing Deno, Node, or a custom EJS provider.

```mermaid
flowchart TB
    KT["Kotlin MusicBackendClient<br/>(ansimuz-music-backend thread)"]
    CH["Chaquopy 17.2.0<br/>(CPython 3.14.8)"]
    BR["ansimuz.music.bridge<br/>(JSON-only boundary)"]
    PY["Synced backend modules<br/>(exceptions.py, providers/ytdlp/*)"]
    YTDLP["yt-dlp 2026.11.23 +<br/>yt-dlp-ejs 0.8.0"]
    QJS["QuickJS-NG v0.18.0<br/>(nativeLibraryDir/libqjs.so)"]

    KT --> CH --> BR --> PY --> YTDLP --> QJS
```

### QuickJS-NG `v0.18.0` Android Build & Packaging

- **Build script:** `android/scripts/build_qjs_android.ps1`
- **Upstream source:** `quickjs-ng/quickjs` tag `v0.18.0` (`quickjs-ng-v0.18.0.tar.gz`, SHA-256 `28BCD89AA3683FD2A946537E5CE3F11CC46B5CBF3383C7561AAEF3DF5FF9F1DD`)
- **Toolchain:** Android NDK `28.2.13676358` (r28c, Clang `19.0.1`), CMake + Ninja
- **Build flags:** `ANDROID_ABI=arm64-v8a`, `ANDROID_PLATFORM=android-24`, `CMAKE_BUILD_TYPE=Release`, `BUILD_SHARED_LIBS=OFF`, `QJS_BUILD_CLI_STATIC=OFF`, `QJS_ENABLE_INSTALL=OFF`, `CMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384"`, target `qjs_exe`, stripped with `llvm-strip --strip-unneeded`
- **Artifact:** `android/app/src/main/jniLibs/arm64-v8a/libqjs.so` (`1,225,680` bytes uncompressed, `610,491` bytes compressed in APK)
- **ELF inspection:** `ELF64`, `DYN` (PIE), `AArch64`, `NEEDED` only `[libm.so, libdl.so, libc.so]`, all three `LOAD` segments aligned to `0x4000` (16 KB)
- **Pinned SHA-256:** `ddced5462f08f5fbaaec1d926c631a5ccee14d572523a45766c6d73e404a48ca` (recorded in `android/third_party/quickjs-ng/SHA256SUMS`, `runtime/QUICKJS`, and `backend/providers/ytdlp/runtime.py`)
- **Execution under `targetSdk = 35`:** `packaging.jniLibs.useLegacyPackaging = true` sets `android:extractNativeLibs="true"` in the merged manifest so Android extracts `libqjs.so` to `applicationInfo.nativeLibraryDir` with execute permission. No root access, lowered `targetSdk`, or execution from writable app directories is used.
- **Runtime selection:** On Android (`sys.platform == "android" or hasattr(sys, "getandroidapilevel")`), `backend/providers/ytdlp/runtime.py` disables `PATH` scanning, requires `os.access(..., os.X_OK)`, and verifies the pinned `android-arm64` SHA-256 against the explicit path passed via `resolver.configure(..., qjs_path=...)`.

### Backend Packaging & Python Dependencies

- Gradle's `syncBackendPythonSources` task copies only `backend/exceptions.py` and `backend/providers/ytdlp/*.py` (plus a minimal `providers/__init__.py`) into Chaquopy's source set so Android shares the repository's single source of truth without pulling desktop-only providers (`spotify`, `ytmusic`, `lyrics`, `artwork`) or tests.
- Exact resolver dependencies from `requirements.lock` installed by Chaquopy for Python 3.14 / `arm64-v8a`:
  - `yt-dlp==2026.11.23` (`py3-none-any`)
  - `yt-dlp-ejs==0.8.0` (`py3-none-any`)
  - `requests==2.34.2` (`py3-none-any`)
  - `urllib3==2.8.0` (`py3-none-any`)
  - `certifi==2026.11.20` (`py3-none-any`)
  - `idna==3.20` (`py3-none-any`)
  - `charset-normalizer==3.5.3` (`cp314-cp314-android_24_arm64_v8a`)
- `android.permission.INTERNET` is declared in `AndroidManifest.xml`.

### Android Filesystem Configuration

`MusicBackendClient.initialize()` configures explicit app-private paths without relying on `Path.cwd()` or `__file__`:

| Purpose | Android Path / Env Var |
|---|---|
| `yt-dlp` cache | `cacheDir/ytdlp` (`XDG_CACHE_HOME`) |
| App data / home | `filesDir/ansimuz` (`ANSIMUZ_DATA_DIR`, `HOME`) |
| Temporary EJS `.js` scripts | `cacheDir/tmp` (`TMPDIR`, `tempfile.tempdir`) |
| Resolver logs | `filesDir/logs/ytdlp.log` |
| QuickJS-NG executable | `applicationInfo.nativeLibraryDir/libqjs.so` |
| TLS CA bundle | `certifi.where()` (`SSL_CERT_FILE`, `REQUESTS_CA_BUNDLE`) |

### Kotlin-to-Python API (`ansimuz.music`)

- **Python (`ansimuz.music.bridge`):** `initialize_backend`, `get_resolver_status`, `run_self_test`, `resolve_youtube_stream`. All return JSON strings with structured error types (`errorType`, `error`), never expose raw Python objects or arbitrary script execution, and never log signed stream URLs or HTTP headers.
- **Kotlin (`com.greenbugx.ansimuz.music.MusicBackendClient`):** Exposed lazily on `AnsimuzApplication.musicBackend`. Runs all Python and subprocess calls on a dedicated daemon thread (`ansimuz-music-backend`), returning `CompletableFuture`s with structured `MusicBackendException` / `MusicBackendErrorType` errors and a redacted `ResolvedAudioStream.toString()`.

### Physical-Device Verification (`b477c2af`, Android 16 / API 36)

- **Instrumentation tests (`28/28` unique passed, `0` failures):**
  - `MusicBackendIntegrationTest`: 3 offline tests passed (`backendInitializesImportsPinnedVersionsAndDetectsPackagedQuickJsNg`, `offlineEjsSolverFixturePassesWithPackagedQuickJsNg`, `missingOrInvalidRuntimeAndInvalidUrlsReportStructuredErrors`) + live test `liveYouTubeStreamResolutionPreservesHeadersAndRepeatsCleanly` passed when passed `-e youtube_url https://www.youtube.com/watch?v=jNQXAC9IVRw` (skipped without `-e youtube_url`).
  - Retained experimental QuickJS tests: `ChaquopyQuickJSAsyncTest` (9/9), `ChaquopyQuickJSCallbackTest` (7/7), `ChaquopyQuickJSRuntimeTest` (7/7), and isolated `ChaquopyQuickJSShutdownTest` (1/1).
- **Measured timings & footprint (`b477c2af`):**
  - APK size: `32,393,577` bytes (~30.89 MiB) with `useLegacyPackaging = true` (down from `33,851,370` bytes prior baseline because native libs are ZIP-deflated).
  - `requirements-common.imy`: `7,195,273` bytes; `app.imy`: `79,098` bytes.
  - Cold backend init (fresh process): `789 ms`; warm init: `32 ms`–`43 ms`.
  - Offline `yt-dlp-ejs` solver fixture (`solver=abc123_ok`): `129 ms`.
  - Live YouTube resolution (`jNQXAC9IVRw`, `ext=webm`, `acodec=opus`, `abr=106.064`, 4 HTTP headers): `#1` `2940 ms`, `#2` (warm) `1825 ms`.
  - Peak process RSS (`VmHWM`): `257,456 kB` (init), `268,824 kB` (live resolve), `271,840 kB` (self-test).
- **Host unit tests:** `python -m unittest discover -s backend/tests -p test_ytdlp.py -v` (`8` passed, `6` skipped because `yt_dlp` is not installed on host).

### Remaining Limitations

- Spotify, YouTube Music search (`ytmusicapi`), playlists, lyrics, artwork, playback engine (Media3/`libmpv`), and Compose player UI are not yet integrated.
- Live resolution of `jNQXAC9IVRw` succeeded through the resolver's normal tiering (Tier 1 clients run before the JS-backed fallback tier); actual `yt-dlp-ejs` challenge execution with `libqjs.so` on device is independently verified by the offline solver fixture rather than forced live.
- Cancellation on `MusicBackendClient.resolveYouTubeStream` is cooperative only and cannot forcibly interrupt an in-flight `yt-dlp` socket read or running `libqjs.so` subprocess.
- The retained QuickJS 1.19.4 wheel (`~1.06 MB` uncompressed in `requirements-common.imy`) and its Kotlin adapter remain unused by `ansimuz.music` and are scheduled for later cleanup.
