<!--
Thanks for your contribution to ANSImuzic!

ANSImuz has two apps in one repository:
  - TUI: a terminal client written in Rust (src/, native/) with a Python backend (backend/).
  - Android: a native Kotlin app (android/).

Pick the app this PR belongs to in the first section. Then fill in the sections that
match your app. Delete the sections that do not apply.
-->

## Which app does this PR belong to?

Select one or more:

- [ ] **TUI** (Rust + Python) - `src/`, `native/`, `backend/`, `assets/`, `runtime/`, `tests/`
- [ ] **Android** (Kotlin) - `android/`
- [ ] **Website** (TypeScript) - `website/`
- [ ] **Shared / Multiple** - more than one of the above, or shared files such as `Cargo.toml`, `requirements*.txt`, `flake.nix`, `packaging/`, `.github/`

**App / component touched:** 

<!-- e.g. "TUI - playback subsystem", "Android - Queue screen", "Android + backend - search provider" -->

## Related issue

<!-- Link an issue this PR fixes or relates to. -->
Closes #
Related to #

## Summary

<!-- 1-3 short paragraphs. What does this PR do, and why? -->

## Problem / Motivation

<!-- What was wrong or missing before this change? What pain does it remove? -->

## What changed

<!-- A short, ordered list of the main changes. Name the files or modules. -->
- 
- 
- 

## Type of change

- [ ] Bug fix (no behavior change for other users)
- [ ] New feature
- [ ] Performance improvement
- [ ] Refactor (no behavior change)
- [ ] Documentation
- [ ] Build / CI / packaging
- [ ] Dependency or licensing change

## How was this verified?

<!-- Tell us exactly what you ran and what you saw. "It works" is not enough. -->

### TUI (Rust + Python) - fill in if selected

Commands run:
```bash
cargo fmt --check
cargo check --all-targets
cargo clippy --all-targets --features native-mpv -- -D warnings
cargo test --features native-mpv -- --test-threads=1
python -m unittest discover -s backend/tests -p "test_*.py"
```

- [ ] `cargo fmt --check` passes
- [ ] `cargo check --all-targets` passes (default and `--no-default-features`)
- [ ] Clippy passes with `-D warnings` (default and `native-mpv`)
- [ ] Rust unit and integration tests pass
- [ ] Python backend tests pass
- [ ] Ran the TUI by hand and checked the changed screen or behavior
- [ ] `ANSIMUZ_MPV_AO=null ANSIMUZ_REQUIRE_MPV=1` used for headless test runs

What I ran and saw:
<!-- e.g. "cargo run, searched '...', pressed Enter, the queue advanced to the next track." -->

### Android (Kotlin) - fill in if selected

Commands run:
```bash
cd android
./gradlew :app:ktlintCheck :app:detekt :app:lint :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:compileDebugAndroidTestKotlin
```

- [ ] `:app:ktlintCheck` passes (ktlint official style from `android/.editorconfig`)
- [ ] `:app:detekt` passes using `android/config/lint/detekt.yml` and `android/config/lint/detekt-baseline.xml`
- [ ] `:app:lint` passes with no errors
- [ ] `:app:testDebugUnitTest` passes
- [ ] `:app:assembleDebug` succeeds
- [ ] `:app:assembleRelease` succeeds
- [ ] Instrumented tests still compile (`:app:compileDebugAndroidTestKotlin`)
- [ ] Installed the build on a device or emulator and checked the change
- [ ] No FATAL or unhandled exception in `logcat` after the check
- [ ] The Android app makes **zero** Python, Chaquopy or yt-dlp calls
- [ ] No signed stream URL, header, cookie or token is persisted to disk, logs or prefs

Device / emulator checked:
<!-- e.g. "Pixel 7, Android 15 (API 35), release APK" -->

### Website (TypeScript) - fill in if selected

- [ ] `npm ci` in `website/`
- [ ] `npm run typecheck` passes
- [ ] `npm run build` passes
- [ ] Looked at the changed page in a browser

### Shared / Multiple - fill in if selected

- [ ] All affected apps were built and checked
- [ ] Shared contracts (queue, settings, provider responses) stay compatible

## Screenshots / recordings

<!--
UI changes need a before/after or an "after" image.
TUI: a terminal screenshot, and say the terminal size (cols x rows).
Android: a device screenshot. Website: a browser screenshot.
Write "N/A" if this PR has no visual change.
-->

## Anything a reviewer should know

<!-- Tricky parts, trade-offs, follow-up work, or parts you could not test. -->

## Breaking changes

- [ ] This PR has no breaking changes
- [ ] This PR breaks something (describe below)

<!-- Describe the break, who is affected, and the migration path. -->

## Checklist

- [ ] I read [CONTRIBUTING.md](../CONTRIBUTING.md), or the Android notes where they apply.
- [ ] My commits are focused and have clear messages.
- [ ] I added or updated tests where the change needs them.
- [ ] I updated the docs, comments or `THIRD-PARTY-LICENSES.md` where needed.
- [ ] I did not commit secrets, `.env` files, keystores, API keys or signed media URLs.
- [ ] New dependencies are compatible with the project license(s).
