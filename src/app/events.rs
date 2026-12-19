use std::sync::mpsc::Sender;

use crossterm::event::{KeyCode, KeyEvent, KeyModifiers};

use super::{
    commands::{Action, action_for_nav_key, dispatch_action, filtered_commands},
    playback::{play_queue_item, play_search_result},
    search::refetch_if_needed,
    state::{App, ListFocus, Mode},
};
use crate::music::{SearchResponse, spawn_search};
use crate::playback::{AudioPlayer, PlayerEvent};

#[cfg(target_os = "windows")]
fn read_windows_clipboard() -> Option<String> {
    use std::ffi::c_void;

    const CF_UNICODETEXT: u32 = 13;

    #[link(name = "user32")]
    unsafe extern "system" {
        fn OpenClipboard(h_wnd_new_owner: *mut c_void) -> i32;
        fn CloseClipboard() -> i32;
        fn GetClipboardData(u_format: u32) -> *mut c_void;
    }

    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GlobalLock(h_mem: *mut c_void) -> *const u16;
        fn GlobalUnlock(h_mem: *mut c_void) -> i32;
        fn GlobalSize(h_mem: *mut c_void) -> usize;
    }

    struct ClipboardGuard;
    impl Drop for ClipboardGuard {
        fn drop(&mut self) {
            // SAFETY: Constructed only after OpenClipboard succeeds.
            unsafe {
                CloseClipboard();
            }
        }
    }

    // SAFETY: Standard Win32 clipboard read
    //         handle belongs to the OS and is unlocked before closing.
    unsafe {
        if OpenClipboard(std::ptr::null_mut()) == 0 {
            return None;
        }
        let _guard = ClipboardGuard;
        let handle = GetClipboardData(CF_UNICODETEXT);
        if handle.is_null() {
            return None;
        }
        let max_u16 = GlobalSize(handle) / std::mem::size_of::<u16>();
        if max_u16 == 0 {
            return None;
        }
        let ptr = GlobalLock(handle);
        if ptr.is_null() {
            return None;
        }
        let raw_slice = std::slice::from_raw_parts(ptr, max_u16);
        let len = raw_slice.iter().position(|&c| c == 0).unwrap_or(max_u16);
        let text = String::from_utf16_lossy(&raw_slice[..len]);
        GlobalUnlock(handle);
        Some(text)
    }
}

fn read_system_clipboard() -> Option<String> {
    #[cfg(target_os = "windows")]
    {
        read_windows_clipboard()
    }
    #[cfg(target_os = "macos")]
    {
        let out = std::process::Command::new("pbpaste").output().ok()?;
        out.status
            .success()
            .then(|| String::from_utf8_lossy(&out.stdout).into_owned())
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        for (cmd, args) in [
            ("wl-paste", ["--no-newline"].as_slice()),
            ("xclip", ["-selection", "clipboard", "-o"].as_slice()),
            ("xsel", ["--clipboard", "--output"].as_slice()),
        ] {
            if let Ok(out) = std::process::Command::new(cmd).args(args).output()
                && out.status.success()
            {
                return Some(String::from_utf8_lossy(&out.stdout).into_owned());
            }
        }
        None
    }
    #[cfg(not(any(target_os = "windows", unix)))]
    {
        None
    }
}

fn trigger_clipboard_paste(app: &mut App) {
    if app.clipboard_in_flight {
        return;
    }
    let Some(tx) = app.clipboard_tx.clone() else {
        return;
    };
    app.clipboard_in_flight = true;
    std::thread::spawn(move || {
        let text = read_system_clipboard().unwrap_or_default();
        let _ = tx.send(text);
    });
}

pub fn handle_paste(app: &mut App, text: &str) {
    let cleaned: String = text
        .chars()
        .filter(|c| !c.is_control() || c.is_whitespace())
        .collect();
    let sanitized = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    if sanitized.is_empty() {
        return;
    }

    if app.quit_dialog_open {
        return;
    }

    if app.command_palette_open {
        app.command_palette_query.push_str(&sanitized);
        app.command_palette_cursor = 0;
        return;
    }

    if app.about_open || app.settings_open || app.lyrics_open {
        return;
    }

    app.mode = Mode::Type;
    if crate::music::is_supported_media_url(&sanitized) {
        app.query = sanitized;
    } else {
        app.query.push_str(&sanitized);
    }
}

pub fn handle_key(
    app: &mut App,
    player: &mut AudioPlayer,
    key: KeyEvent,
    search_tx: &Sender<SearchResponse>,
    player_tx: &Sender<PlayerEvent>,
    resolve_tx: &Sender<crate::music::ResolveResponse>,
) {
    if app.quit_dialog_open {
        match key.code {
            KeyCode::Esc | KeyCode::Char('n') | KeyCode::Char('N') => {
                app.close_quit_dialog();
            }

            KeyCode::Char('y') | KeyCode::Char('Y') => {
                app.close_quit_dialog();
                app.should_quit = true;
            }

            KeyCode::Left | KeyCode::Right | KeyCode::Tab | KeyCode::BackTab => {
                app.quit_dialog_choice = match app.quit_dialog_choice {
                    crate::app::state::QuitChoice::Yes => crate::app::state::QuitChoice::No,
                    crate::app::state::QuitChoice::No => crate::app::state::QuitChoice::Yes,
                };
            }

            KeyCode::Enter => {
                let choice = app.quit_dialog_choice;
                app.close_quit_dialog();
                if choice == crate::app::state::QuitChoice::Yes {
                    app.should_quit = true;
                }
            }

            _ => {}
        }
        return;
    }

    if matches!(key.code, KeyCode::Char('v') | KeyCode::Char('V'))
        && key.modifiers.contains(KeyModifiers::CONTROL)
    {
        if app.command_palette_open || (!app.about_open && !app.settings_open && !app.lyrics_open) {
            trigger_clipboard_paste(app);
        }
        return;
    }

    if app.command_palette_open {
        match key.code {
            KeyCode::Esc => app.close_command_palette(),

            KeyCode::Up => {
                let count = filtered_commands(&app.command_palette_query).len();
                if count > 0 {
                    if app.command_palette_cursor == 0 {
                        app.command_palette_cursor = count - 1;
                    } else {
                        app.command_palette_cursor -= 1;
                    }
                }
            }

            KeyCode::Down => {
                let count = filtered_commands(&app.command_palette_query).len();
                if count > 0 {
                    if app.command_palette_cursor + 1 >= count {
                        app.command_palette_cursor = 0;
                    } else {
                        app.command_palette_cursor += 1;
                    }
                }
            }

            KeyCode::Enter => {
                let commands = filtered_commands(&app.command_palette_query);
                if let Some(cmd) = commands.get(app.command_palette_cursor) {
                    let action = cmd.id;
                    app.close_command_palette();
                    dispatch_action(action, app, player, player_tx, search_tx, resolve_tx);
                }
            }

            KeyCode::Backspace => {
                app.command_palette_query.pop();
                app.command_palette_cursor = 0;
            }

            KeyCode::Char('u') | KeyCode::Char('U')
                if key.modifiers.contains(KeyModifiers::CONTROL) =>
            {
                app.command_palette_query.clear();
                app.command_palette_cursor = 0;
            }

            KeyCode::Char(ch) if !key.modifiers.contains(KeyModifiers::CONTROL) => {
                app.command_palette_query.push(ch);
                app.command_palette_cursor = 0;
            }

            _ => {}
        }
        return;
    }

    if app.about_open {
        match key.code {
            KeyCode::Esc
            | KeyCode::Char('?')
            | KeyCode::Char('q')
            | KeyCode::Char('Q')
            | KeyCode::Enter
            | KeyCode::Char(' ') => {
                app.about_open = false;
            }
            _ => {}
        }
        return;
    }

    if app.settings_open {
        match key.code {
            KeyCode::Up => app.settings_cursor = app.settings_cursor.saturating_sub(1),
            KeyCode::Down => {
                app.settings_cursor =
                    (app.settings_cursor + 1).min(crate::ui::screens::settings::SETTINGS_COUNT - 1)
            }
            KeyCode::Char(' ') | KeyCode::Enter => {
                let old_provider = app.settings.provider;
                app.apply_setting();
                if app.settings.provider != old_provider {
                    app.cancel_pending_resolution();
                    refetch_if_needed(app, search_tx);
                }
            }
            KeyCode::Char('/') => {
                app.settings_open = false;
                app.lyrics_open = false;
                app.mode = Mode::Type;
            }
            KeyCode::Esc | KeyCode::Char('s') | KeyCode::Char('S') => {
                app.settings_open = false;
                app.mode = Mode::Nav;
            }
            KeyCode::Char('?') => {
                app.toggle_about();
            }
            KeyCode::Char(':') => {
                app.open_command_palette();
            }
            _ => {}
        }

        return;
    }

    if app.lyrics_open {
        if key.code == KeyCode::Esc {
            app.lyrics_open = false;
            app.mode = Mode::Nav;
            return;
        }

        match key.code {
            KeyCode::Up | KeyCode::Char('k') | KeyCode::Char('K') => {
                app.scroll_lyrics_up();
                return;
            }
            KeyCode::Down | KeyCode::Char('j') | KeyCode::Char('J') => {
                app.scroll_lyrics_down();
                return;
            }
            KeyCode::PageUp => {
                app.scroll_lyrics_page_up();
                return;
            }
            KeyCode::PageDown => {
                app.scroll_lyrics_page_down();
                return;
            }
            KeyCode::Char('c') | KeyCode::Char('C') => {
                app.resume_lyrics_auto_scroll();
                return;
            }
            _ => {}
        }

        if let Some(action) = action_for_nav_key(key) {
            match action {
                Action::PlayPause
                | Action::NextTrack
                | Action::PreviousTrack
                | Action::SeekBackward
                | Action::SeekForward
                | Action::ToggleShuffle
                | Action::CycleRepeat
                | Action::VolumeUp
                | Action::VolumeDown
                | Action::OpenSettings
                | Action::ToggleLyrics
                | Action::ToggleAbout
                | Action::OpenCommandPalette
                | Action::Quit => {
                    dispatch_action(action, app, player, player_tx, search_tx, resolve_tx);
                }
                _ => {}
            }
        }

        return;
    }

    match app.mode {
        Mode::Type => match key.code {
            KeyCode::Esc => app.mode = Mode::Nav,

            KeyCode::Char('u') | KeyCode::Char('U')
                if key.modifiers.contains(KeyModifiers::CONTROL) =>
            {
                app.query.clear();
            }

            KeyCode::Enter if !app.loading => {
                let query = app.query.trim().to_string();
                let provider = app.settings.provider;

                if crate::music::detect_playlist_kind(&query).is_some() {
                    app.playlist_generation = app.playlist_generation.wrapping_add(1);
                    if let Some(tx) = app.playlist_tx.clone() {
                        app.loading = true;
                        app.set_status("FETCHING PLAYLIST…");
                        crate::music::spawn_playlist_import(query, app.playlist_generation, tx);
                    } else {
                        app.set_status("PLAYLIST WORKER UNAVAILABLE");
                    }
                } else if !query.is_empty() && query != app.last_query {
                    app.cancel_pending_resolution();
                    app.loading = true;
                    if crate::music::detect_track_kind(&query).is_some() {
                        app.set_status("FETCHING TRACK…");
                    } else {
                        app.set_status("SEARCHING…");
                    }

                    app.search_generation = app.search_generation.wrapping_add(1);
                    spawn_search(query, provider, app.search_generation, search_tx.clone());
                } else {
                    play_search_result(
                        app,
                        player,
                        player_tx.clone(),
                        resolve_tx.clone(),
                        app.selected,
                    );
                }
            }

            KeyCode::Up => app.move_selection(-1),
            KeyCode::Down => app.move_selection(1),

            KeyCode::Backspace => {
                app.query.pop();
            }

            KeyCode::Char(ch) if !key.modifiers.contains(KeyModifiers::CONTROL) => {
                app.query.push(ch);
            }

            _ => {}
        },

        Mode::Nav => {
            if let Some(action) = action_for_nav_key(key) {
                dispatch_action(action, app, player, player_tx, search_tx, resolve_tx);
                return;
            }

            match key.code {
                KeyCode::Esc => {
                    if app.is_resolving() {
                        app.cancel_pending_resolution();
                        app.set_status("RESOLVE CANCELLED");
                    } else if app.loading {
                        app.cancel_loading();
                        app.set_status("REQUEST CANCELLED");
                    } else {
                        app.query.clear();
                    }
                }
                KeyCode::Up => match app.list_focus {
                    ListFocus::Search => app.move_selection(-1),
                    ListFocus::Queue => app.move_queue_selection(-1),
                },
                KeyCode::Down => match app.list_focus {
                    ListFocus::Search => app.move_selection(1),
                    ListFocus::Queue => app.move_queue_selection(1),
                },
                KeyCode::PageUp => match app.list_focus {
                    ListFocus::Search => app.page_selection(-8),
                    ListFocus::Queue => app.page_queue_selection(-8),
                },
                KeyCode::PageDown => match app.list_focus {
                    ListFocus::Search => app.page_selection(8),
                    ListFocus::Queue => app.page_queue_selection(8),
                },
                KeyCode::Home => match app.list_focus {
                    ListFocus::Search => app.jump_selection(false),
                    ListFocus::Queue => app.jump_queue_selection(false),
                },
                KeyCode::End => match app.list_focus {
                    ListFocus::Search => app.jump_selection(true),
                    ListFocus::Queue => app.jump_queue_selection(true),
                },
                KeyCode::Enter => match app.list_focus {
                    ListFocus::Search => {
                        play_search_result(
                            app,
                            player,
                            player_tx.clone(),
                            resolve_tx.clone(),
                            app.selected,
                        );
                    }
                    ListFocus::Queue => {
                        if !app.queue.is_empty() {
                            play_queue_item(
                                app,
                                player,
                                player_tx.clone(),
                                resolve_tx.clone(),
                                app.queue_selected,
                            );
                        }
                    }
                },
                _ => {}
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use crossterm::event::{KeyCode, KeyEvent, KeyEventKind, KeyEventState, KeyModifiers};
    use std::sync::mpsc::channel;

    use super::*;
    use crate::app::App;
    use crate::playback::AudioPlayer;

    fn make_key(code: KeyCode) -> KeyEvent {
        KeyEvent {
            code,
            modifiers: KeyModifiers::empty(),
            kind: KeyEventKind::Press,
            state: KeyEventState::empty(),
        }
    }

    #[test]
    fn test_command_palette_wrap_around() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        app.open_command_palette();
        assert_eq!(app.command_palette_cursor, 0);

        let count = crate::app::commands::filtered_commands("").len();
        assert!(count > 1);

        // Up at top wraps to bottom
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Up),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert_eq!(app.command_palette_cursor, count - 1);

        // Down at bottom wraps to top
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Down),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert_eq!(app.command_palette_cursor, 0);

        // Down moves to 1
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Down),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert_eq!(app.command_palette_cursor, 1);

        // Up moves back to 0
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Up),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert_eq!(app.command_palette_cursor, 0);
    }

    #[test]
    fn test_command_palette_no_redundant_palette_option() {
        let commands = crate::app::commands::filtered_commands("");
        assert!(
            !commands
                .iter()
                .any(|cmd| cmd.name.eq_ignore_ascii_case("command palette")),
            "Command palette should not list itself"
        );
    }

    #[test]
    fn test_quit_dialog_open_on_q_and_cancel_or_confirm() {
        use crate::app::state::QuitChoice;

        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        // Pressing 'q' opens quit confirmation dialog instead of directly quitting
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('q')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.quit_dialog_open, "Quit dialog must open on 'q'");
        assert!(!app.should_quit, "Must not quit directly");
        assert_eq!(app.quit_dialog_choice, QuitChoice::Yes);

        // Arrow right toggles to No
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Right),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert_eq!(app.quit_dialog_choice, QuitChoice::No);

        // Enter on No cancels
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.quit_dialog_open, "Quit dialog must close on cancel");
        assert!(!app.should_quit, "Must not quit on cancel");

        // Re-open and cancel with Esc
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('q')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.quit_dialog_open);
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Esc),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.quit_dialog_open);
        assert!(!app.should_quit);

        // Re-open and confirm with Enter on Yes
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('q')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.quit_dialog_open);
        assert_eq!(app.quit_dialog_choice, QuitChoice::Yes);
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.quit_dialog_open);
        assert!(app.should_quit, "Must quit on confirming Yes");
    }

    #[test]
    fn test_lyrics_open_toggle_and_close() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        // Nav mode: 'l' opens lyrics
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('l')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.lyrics_open, "Pressing 'l' in nav mode must open lyrics");

        // While in lyrics: 'l' toggles lyrics closed
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('l')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(
            !app.lyrics_open,
            "Pressing 'l' in lyrics screen must close lyrics"
        );

        // 'l' opens lyrics again
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('l')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.lyrics_open);

        // Esc closes lyrics
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Esc),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.lyrics_open, "Esc must close lyrics screen");

        // Command palette opening
        app.open_command_palette();
        app.command_palette_query = "lyr".to_string();
        let filtered = filtered_commands(&app.command_palette_query);
        assert_eq!(filtered.len(), 1);
        assert_eq!(filtered[0].id, Action::ToggleLyrics);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.command_palette_open);
        assert!(app.lyrics_open, "Command palette must open lyrics");

        // Pressing '/' while in lyrics screen does nothing (search functionality removed)
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('/')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(
            app.lyrics_open,
            "Search key '/' must be ignored in lyrics screen"
        );
        assert_eq!(app.mode, Mode::Nav, "Mode must remain Nav in lyrics screen");

        // Pressing 's' switches from lyrics to settings (preserving lyrics_open)
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('s')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(
            app.lyrics_open,
            "lyrics_open must remain true while settings is open"
        );
        assert!(app.settings_open);

        // Going back from settings (Esc) returns to lyrics screen
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Esc),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.settings_open);
        assert!(
            app.lyrics_open,
            "Must return to lyrics screen when exiting settings"
        );

        // Opening settings via command palette from lyrics screen
        app.open_command_palette();
        app.command_palette_query = "settings".to_string();
        let filtered = filtered_commands(&app.command_palette_query);
        assert_eq!(filtered[0].id, Action::OpenSettings);
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.settings_open);
        assert!(app.lyrics_open);

        // Going back from settings using 's' returns to lyrics screen
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('s')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.settings_open);
        assert!(
            app.lyrics_open,
            "Must return to lyrics screen using 's' keybind"
        );

        // Now from home screen (close lyrics first)
        app.lyrics_open = false;
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('s')),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(app.settings_open);
        assert!(!app.lyrics_open);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Esc),
            &player_tx,
            &search_tx,
            &resolve_tx,
        );
        assert!(!app.settings_open);
        assert!(
            !app.lyrics_open,
            "Must return to home screen when settings was opened from home screen"
        );
    }

    #[test]
    fn test_playlist_url_in_search_routes_to_playlist_channel_not_search() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        let (playlist_tx, _playlist_rx) = channel();

        app.playlist_tx = Some(playlist_tx);
        app.mode = Mode::Type;
        app.query = "https://www.youtube.com/playlist?list=PL123456".into();
        app.last_query = "previous".into();

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );

        assert!(app.loading);
        assert_eq!(app.playlist_generation, 1);
        assert_eq!(app.search_generation, 0);
        assert_eq!(app.last_query, "previous");
        assert!(app.status.contains("FETCHING PLAYLIST"));
        assert!(search_rx.try_recv().is_err());
    }

    #[test]
    fn test_slash_types_into_search_bar_without_leaving_type_mode() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        app.mode = Mode::Type;
        for ch in "https://open.spotify.com/playlist/abc123".chars() {
            handle_key(
                &mut app,
                &mut player,
                make_key(KeyCode::Char(ch)),
                &search_tx,
                &player_tx,
                &resolve_tx,
            );
            assert_eq!(
                app.mode,
                Mode::Type,
                "typing URL char '{ch}' must stay in Mode::Type"
            );
        }
        assert_eq!(app.query, "https://open.spotify.com/playlist/abc123");

        let ctrl_u = KeyEvent {
            code: KeyCode::Char('u'),
            modifiers: KeyModifiers::CONTROL,
            kind: KeyEventKind::Press,
            state: KeyEventState::empty(),
        };
        handle_key(
            &mut app,
            &mut player,
            ctrl_u,
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.query.is_empty());
    }

    #[test]
    fn test_handle_paste_routes_urls_into_search_box_from_nav_or_type() {
        let mut app = App::new();
        app.mode = Mode::Nav;
        app.query = "stale query".into();

        handle_paste(
            &mut app,
            "  https://music.youtube.com/playlist?list=PL123\r\n",
        );
        assert_eq!(app.mode, Mode::Type);
        assert_eq!(app.query, "https://music.youtube.com/playlist?list=PL123");

        // Regular pasted words append in Type mode
        app.query = "hello ".into();
        handle_paste(&mut app, "world\n");
        assert_eq!(app.query, "hello world");

        // Open modals ignore paste into search bar
        app.about_open = true;
        handle_paste(&mut app, "https://open.spotify.com/playlist/ignored");
        assert_eq!(app.query, "hello world");
    }

    #[test]
    fn test_single_track_url_replaces_stale_query_on_paste_and_fetches_track() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        let (playlist_tx, playlist_rx) = channel();
        app.playlist_tx = Some(playlist_tx);

        app.mode = Mode::Nav;
        app.query = "stale query".into();
        handle_paste(
            &mut app,
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc",
        );
        assert_eq!(app.mode, Mode::Type);
        assert_eq!(
            app.query,
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc"
        );

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.loading);
        assert_eq!(app.search_generation, 1);
        assert_eq!(app.playlist_generation, 0);
        assert!(app.status.contains("FETCHING TRACK"));
        assert!(playlist_rx.try_recv().is_err());
    }

    #[test]
    fn test_ctrl_v_and_paste_work_in_command_palette_even_over_settings() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        let (clipboard_tx, clipboard_rx) = channel();
        app.clipboard_tx = Some(clipboard_tx);

        // Open command palette from inside settings (both flags true)
        app.settings_open = true;
        app.open_command_palette();
        app.command_palette_cursor = 2;

        let ctrl_v = KeyEvent {
            code: KeyCode::Char('v'),
            modifiers: KeyModifiers::CONTROL,
            kind: KeyEventKind::Press,
            state: KeyEventState::empty(),
        };
        handle_key(
            &mut app,
            &mut player,
            ctrl_v,
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.clipboard_in_flight);
        assert!(
            clipboard_rx
                .recv_timeout(std::time::Duration::from_secs(2))
                .is_ok()
        );

        app.clipboard_in_flight = false;
        handle_paste(&mut app, "  lyrics\n");
        assert_eq!(app.command_palette_query, "lyrics");
        assert_eq!(app.command_palette_cursor, 0);
        assert!(app.query.is_empty());

        let ctrl_u = KeyEvent {
            code: KeyCode::Char('u'),
            modifiers: KeyModifiers::CONTROL,
            kind: KeyEventKind::Press,
            state: KeyEventState::empty(),
        };
        handle_key(
            &mut app,
            &mut player,
            ctrl_u,
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.command_palette_query.is_empty());
        assert_eq!(app.command_palette_cursor, 0);
    }

    #[test]
    fn test_esc_in_nav_cancels_in_flight_loading_and_multiline_paste_preserves_spaces() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        app.mode = Mode::Nav;
        app.loading = true;
        app.playlist_generation = 3;
        app.search_generation = 2;

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Esc),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.loading);
        assert_eq!(app.playlist_generation, 4);
        assert_eq!(app.search_generation, 3);
        assert_eq!(app.status, "REQUEST CANCELLED");

        handle_paste(&mut app, "hello\r\nworld");
        assert_eq!(app.query, "hello world");
    }

    #[test]
    fn test_shift_p_command_palette_and_settings_toggle_preview_window() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        app.settings.preview_window = true;
        app.mode = Mode::Nav;

        // Plain lowercase 'p' must NOT toggle Shift+P shortcut
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('p')),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.preview_window);

        // Shift+P (uppercase 'P' with SHIFT or NONE, or 'p' with SHIFT) toggles preview window
        let shift_p = KeyEvent {
            code: KeyCode::Char('P'),
            modifiers: KeyModifiers::SHIFT,
            kind: KeyEventKind::Press,
            state: KeyEventState::empty(),
        };
        handle_key(
            &mut app,
            &mut player,
            shift_p,
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.settings.preview_window);
        assert_eq!(app.status, "PREVIEW: OFF");

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('P')),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.preview_window);
        assert_eq!(app.status, "PREVIEW: ON");

        // Command palette lists Toggle Preview Window and executing it toggles setting
        let matches = filtered_commands("preview");
        assert_eq!(matches.len(), 1);
        assert_eq!(matches[0].id, Action::TogglePreview);
        assert_eq!(matches[0].shortcut, "Shift+P");

        app.open_command_palette();
        app.command_palette_query = "preview".into();
        app.command_palette_cursor = 0;
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.command_palette_open);
        assert!(!app.settings.preview_window);
        assert_eq!(app.status, "PREVIEW: OFF");

        // Ctrl+P still opens command palette
        let ctrl_p = KeyEvent {
            code: KeyCode::Char('p'),
            modifiers: KeyModifiers::CONTROL,
            kind: KeyEventKind::Press,
            state: KeyEventState::empty(),
        };
        handle_key(
            &mut app,
            &mut player,
            ctrl_p,
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.command_palette_open);
        app.close_command_palette();

        // Settings menu allows navigating down to Clear Caches and toggling Preview Window (index 4)
        app.settings_open = true;
        app.settings_cursor = 0;
        for _ in 0..10 {
            handle_key(
                &mut app,
                &mut player,
                make_key(KeyCode::Down),
                &search_tx,
                &player_tx,
                &resolve_tx,
            );
        }
        assert_eq!(
            app.settings_cursor,
            crate::ui::screens::settings::SETTINGS_COUNT - 1
        );

        app.settings_cursor = 4;
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char(' ')),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.preview_window);
    }

    #[test]
    fn test_queue_page_navigation_does_not_interfere_with_playback() {
        use crate::music::Track;

        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        let playing =
            Track::new("Playing Now", "Artist").with_stream_url("https://stream.example.com/cur");
        app.tracks = vec![playing.clone()];
        crate::app::playback::play_search_result(
            &mut app,
            &mut player,
            player_tx.clone(),
            resolve_tx.clone(),
            0,
        );

        for i in 0..25 {
            app.enqueue(
                Track::new(format!("Queued {i}"), "Artist")
                    .with_stream_url(format!("https://stream.example.com/q/{i}")),
            );
        }
        app.mode = Mode::Nav;
        app.list_focus = ListFocus::Queue;
        app.queue_selected = 0;

        // PageDown / End / PageUp / Home scroll selection cleanly without affecting queue or playback
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::PageDown),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.queue_selected, 8);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::End),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.queue_selected, 24);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::PageUp),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.queue_selected, 16);

        // Head-of-queue order and currently playing song remain untouched
        assert_eq!(app.queue.len(), 25);
        assert_eq!(app.queue[0].track.title, "Queued 0");
        assert_eq!(
            app.now_playing().map(|t| t.title.as_str()),
            Some("Playing Now")
        );

        // Advancing playback with Right still plays index 0 ("Queued 0"), not scrolled cursor
        app.queue_scroll_offset.set(10);
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Right),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(
            app.now_playing().map(|t| t.title.as_str()),
            Some("Queued 0")
        );
        assert_eq!(app.queue_selected, 15);
        assert_eq!(app.queue_scroll_offset.get(), 9);
    }

    #[test]
    fn test_ctrl_left_right_seeks_five_seconds_and_not_in_command_palette() {
        use crate::discord::DiscordWorker;
        use crate::discord::worker::DiscordCommand;
        use crate::music::Track;
        use std::sync::mpsc::TryRecvError;
        use std::time::Duration;

        assert_eq!(
            action_for_nav_key(KeyEvent::new(KeyCode::Left, KeyModifiers::CONTROL)),
            Some(Action::SeekBackward)
        );
        assert_eq!(
            action_for_nav_key(KeyEvent::new(KeyCode::Right, KeyModifiers::CONTROL)),
            Some(Action::SeekForward)
        );
        assert!(
            crate::app::commands::PANEL_KEYBINDS
                .iter()
                .any(|(k, l)| *k == "CTRL+←→" && *l == "SEEK ±5s")
        );
        assert!(
            !crate::app::commands::COMMANDS
                .iter()
                .any(|c| matches!(c.id, Action::SeekBackward | Action::SeekForward))
        );

        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();
        let (worker, discord_rx) = DiscordWorker::spawn_test_recorder();
        app.discord_worker = Some(worker);

        // Seeking while stopped is a no-op
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Right, KeyModifiers::CONTROL),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.current_position, None);
        assert!(matches!(player_rx.try_recv(), Err(TryRecvError::Empty)));
        assert!(matches!(discord_rx.try_recv(), Err(TryRecvError::Empty)));

        let track = Track::new("Seekable Track", "Artist")
            .with_stream_url("https://stream.example.com/seekable")
            .with_duration_ms(180_000);
        app.set_playing(track);
        app.current_position = Some(Duration::from_secs(25));

        // Ctrl+Right advances +5s and updates Discord RPC
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Right, KeyModifiers::CONTROL),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.current_position, Some(Duration::from_secs(30)));
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::Seeked { position, duration })
                if position == Duration::from_secs(30)
                    && duration == Some(Duration::from_secs(180))
        ));

        // Ctrl+Left rewinds -5s
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Left, KeyModifiers::CONTROL),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.current_position, Some(Duration::from_secs(25)));
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::Seeked { position, .. }) if position == Duration::from_secs(25)
        ));

        // Rewinding past 0s clamps cleanly to 0s
        app.current_position = Some(Duration::from_secs(4));
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Left, KeyModifiers::CONTROL),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.current_position, Some(Duration::ZERO));
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::Seeked { position, .. }) if position == Duration::ZERO
        ));

        // Seeking while paused works and works in lyrics view as well
        app.set_paused(true);
        app.lyrics_open = true;
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Right, KeyModifiers::CONTROL),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.is_paused());
        assert_eq!(app.current_position, Some(Duration::from_secs(5)));
        assert!(matches!(
            discord_rx.try_recv(),
            Ok(DiscordCommand::Seeked { position, .. }) if position == Duration::from_secs(5)
        ));
    }

    #[test]
    fn test_search_results_50_items_scroll_and_page_navigation() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (search_tx, _search_rx) = channel();
        let (player_tx, _player_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        app.tracks = (0..50)
            .map(|i| crate::music::Track::new(format!("Result {i}"), "Artist"))
            .collect();
        app.mode = Mode::Nav;
        app.list_focus = ListFocus::Search;
        app.selected = 0;

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::PageDown),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.selected, 8);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::End),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.selected, 49);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::PageUp),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.selected, 41);

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Home),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.selected, 0);

        // Up from 0 wraps cleanly to the 50th result
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Up),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.selected, 49);
    }

    #[test]
    fn test_shift_k_command_palette_and_settings_toggle_keybinds_window() {
        let mut app = App::new();
        let mut player = AudioPlayer::new_mock();
        let (player_tx, _player_rx) = channel();
        let (search_tx, _search_rx) = channel();
        let (resolve_tx, _resolve_rx) = channel();

        app.settings.keybinds_window = true;
        app.mode = Mode::Nav;

        // Plain lowercase 'k' must NOT toggle Shift+K shortcut
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('k')),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.keybinds_window);

        // Ctrl+K and Alt+K must NOT trigger ToggleKeybinds either
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(
                KeyCode::Char('K'),
                KeyModifiers::CONTROL | KeyModifiers::SHIFT,
            ),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.keybinds_window);
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Char('K'), KeyModifiers::ALT | KeyModifiers::SHIFT),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.keybinds_window);

        // Shift+K ('K' with SHIFT, 'K' with NONE, or 'k' with SHIFT for CapsLock) toggles keybinds window
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Char('K'), KeyModifiers::SHIFT),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.settings.keybinds_window);
        assert_eq!(app.status, "KEYBINDS: OFF");

        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char('K')),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(app.settings.keybinds_window);
        assert_eq!(app.status, "KEYBINDS: ON");

        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Char('k'), KeyModifiers::SHIFT),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.settings.keybinds_window);
        assert_eq!(app.status, "KEYBINDS: OFF");

        // Typing 'K' in Type mode types into query instead of toggling keybinds window
        app.mode = Mode::Type;
        handle_key(
            &mut app,
            &mut player,
            KeyEvent::new(KeyCode::Char('K'), KeyModifiers::SHIFT),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert_eq!(app.query, "K");
        assert!(!app.settings.keybinds_window);
        app.mode = Mode::Nav;

        // Command palette lists Toggle Keybinds Window and executing it toggles setting
        let matches = filtered_commands("keybinds");
        assert_eq!(matches.len(), 1);
        assert_eq!(matches[0].id, Action::ToggleKeybinds);
        assert_eq!(matches[0].shortcut, "Shift+K");

        app.open_command_palette();
        app.command_palette_query = "keybinds".into();
        app.command_palette_cursor = 0;
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Enter),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.command_palette_open);
        assert!(app.settings.keybinds_window);
        assert_eq!(app.status, "KEYBINDS: ON");

        // Settings menu toggles Keybinds Window at index 5 and preserves scrolling to last row
        app.settings_open = true;
        app.settings_cursor = 0;
        for _ in 0..12 {
            handle_key(
                &mut app,
                &mut player,
                make_key(KeyCode::Down),
                &search_tx,
                &player_tx,
                &resolve_tx,
            );
        }
        assert_eq!(
            app.settings_cursor,
            crate::ui::screens::settings::SETTINGS_COUNT - 1
        );

        app.settings_cursor = 5;
        handle_key(
            &mut app,
            &mut player,
            make_key(KeyCode::Char(' ')),
            &search_tx,
            &player_tx,
            &resolve_tx,
        );
        assert!(!app.settings.keybinds_window);
    }
}
