# Accessibility

Everyone should be able to search, manage playback queues, read lyrics, configure settings, and contribute to **ANSImuz**. This document covers our accessibility priorities, contributor expectations, supported environments, known limitations, and how to report barriers in the ANSImuz terminal application or the project website (`website/`).

We aim to keep plain language front and center so anyone hitting a barrier can describe what stopped them and how to reproduce it.

## Priorities

- **Full keyboard operation**: Every core feature in the TUI, including search (`/`), track and playlist URL input (`Ctrl+V`), search and queue navigation (`Tab`, `↑`/`↓`, `PageUp`/`PageDown`, `Home`/`End`, `Alt+↑`/`Alt+↓`), playback and seeking (`Enter`, `Space`, `←`, `→`, `Ctrl+←`, `Ctrl+→`), preview and keybinds panel toggling (`Shift+P`, `Shift+K`), lyrics viewing (`L`), settings (`S`), and the command palette (`:` or `Ctrl+P`), works without requiring a mouse.
- **Responsive terminal sizing**: Layouts adapt across wide, medium, and compact terminal sizes down to `40x24` cells, keeping core controls visible and avoiding clipped multibyte text.
- **Readable visual states**: Album color tinting (`Art Palette`) and graphics protocol artwork (`Art Mode`) can be toggled in Settings (`S`), and terminal text selection remains uncaptured so users can copy text normally.

No formal accessibility evaluation or WCAG conformance audit has been completed on ANSImuz or `website/`. References to accessibility goals here describe ongoing priorities rather than verified conformance claims.

## Contributor expectations

Contributors making UI, input, or documentation changes should uphold these practices:

- Register new interactive features as keyboard actions (`src/app/commands.rs`, `src/app/events.rs`) and expose them in the Command Palette (`COMMANDS`) with clear names and descriptions.
- Keep text truncation Unicode-safe (`crate::ui::theme::truncate`) and verify layouts across compact (`40x24`), medium (`75..99` columns), and wide (`120+` columns) test cases in `src/ui/`.
- Do not steal terminal mouse capture in a way that blocks native terminal text selection or copy.
- Run the formatting, lint, and test suites documented in [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request. Note that current CI workflows (`.github/workflows/ci.yml` and `.github/workflows/web_ci.yml`) verify compilation, lints, and functional/UI tests, and do not currently run an automated accessibility scanner.
- In pull requests that change UI or controls, summarize how keyboard navigation and compact layouts were tested.

## Reporting accessibility issues

You can report an accessibility barrier or request a keyboard or layout improvement by opening an issue at `https://github.com/greenbugx/ANSImuz/issues` using the bug report or feature request templates in `.github/ISSUE_TEMPLATE/`.

Helpful details to include when reporting:

- Affected screen, command, or `website/` page URL
- Task you were trying to complete and what happened instead
- Operating system and terminal emulator (with approximate columns x rows if relevant), or browser version for `website/`
- Any keyboard-only workflow or assistive technology in use

Screenshots or terminal recordings are optional. Do not share personal medical details or disclose a disability.

### Severity

The repository issue templates use standard `bug` and feature labels rather than separate accessibility severity tags. Reporters do not need to classify severity. During triage, maintainers prioritize issues based on practical user impact:

- **Blocking**: A user cannot complete a core task (such as searching, playing, navigating, or exiting) by keyboard or within supported terminal sizes.
- **Degraded**: A task is still possible via another path (such as using the Command Palette `:` instead of a panel shortcut, or turning off `Art Palette`), but the primary workflow has friction or confusing output.
- **Minor**: Text clarity, focus labeling, or spacing issues that do not block task completion.

### How we respond

All accessibility reports are tracked publicly on GitHub Issues (`https://github.com/greenbugx/ANSImuz/issues`). After an issue is opened, maintainers review it as availability permits, share any immediate keyboard or configuration workarounds in the thread, and link candidate fixes or pull requests so reporters can verify the change if they choose.

## Ownership and maintenance

Accessibility maintenance, issue triage, and updates to this policy are handled by the ANSImuz repository maintainers (`greenbugx/ANSImuz`). Maintainers review this file alongside UI, input, and website updates. When maintainership changes in the repository, responsibility for triage and keeping this document accurate transfers to the active maintainers.

## Supported environments

Based on current project configuration and testing:

- **Operating systems**: Linux (`x86_64`, tested on Arch Linux, Fedora, Debian/Ubuntu, and NixOS `x86_64-linux`) and Windows 10/11 (`x86_64`, standalone portable build and WSL2).
- **Terminal sizes**: Minimum `40` columns by `24` rows (`40x24`), with three-panel Search/Player/Queue+Preview view starting at `108+` columns.
- **Input**: Full keyboard navigation and bracketed clipboard paste (`Ctrl+V` or terminal paste).
- **Assistive technologies**: Screen readers (such as NVDA, Windows Narrator, Orca, or VoiceOver) and browser assistive technologies on `website/` have not yet been systematically evaluated.

## Known limitations

The following user-facing limitations exist in the current implementation:

- **Frequent terminal redraws for screen readers**: Status spinners, playback progress bars, and live karaoke lyrics redraw on the main loop (`80ms` poll interval in `src/app/runner.rs`), which can create noisy or repeated announcements in terminal screen readers.
- **Graphical artwork without spoken descriptions**: Album covers in the main Player panel, the Preview Window, and the About logo use terminal graphics protocols or Unicode half-block characters rather than text alternatives, though track title, artist, and status text remain visible in text cells.
- **Minimum viewport threshold**: Terminals smaller than `40x24` display `"TERMINAL TOO SMALL"` instead of reflowing controls (`src/ui/mod.rs`). Below `100` columns, Queue and Preview are not displayed alongside Search, so users switch between Search and Queue using `Tab`.
- **Untested assistive technology combinations**: No dedicated screen-reader evaluation or automated web accessibility audit has been run yet on ANSImuz or `website/`.

## Feedback and improvements

To suggest improvements to this document or the project's accessibility workflow, open an issue or pull request in the repository referencing [ACCESSIBILITY.md](ACCESSIBILITY.md) and [CONTRIBUTING.md](CONTRIBUTING.md). To report an active barrier while using ANSImuz or `website/`, use the issue reporting steps above.
