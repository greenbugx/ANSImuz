use std::sync::mpsc::Sender;

use crossterm::event::{KeyCode, KeyEvent, KeyModifiers};

use super::{
    playback::{now_playing, play_next, play_previous, play_queue_item, play_search_result},
    search::refetch_if_needed,
    state::{App, ListFocus, Mode},
};
use crate::playback::{AudioPlayer, PlayerEvent, Repeat};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    PlayPause,
    NextTrack,
    PreviousTrack,
    ToggleShuffle,
    CycleRepeat,
    VolumeUp,
    VolumeDown,
    FocusSearch,
    OpenSettings,
    ToggleLyrics,
    ToggleAbout,
    OpenCommandPalette,
    ToggleProvider,
    ClearCache,
    Quit,
    ToggleFocus,
    TogglePreview,
    ToggleKeybinds,
    EnqueueTrack,
    RemoveQueueItem,
    MoveQueueUp,
    MoveQueueDown,
    UpdateYtdlp,
    SeekBackward,
    SeekForward,
}

pub struct CommandInfo {
    pub id: Action,
    pub name: &'static str,
    pub description: &'static str,
    pub shortcut: &'static str,
    pub category: &'static str,
}

pub const COMMANDS: &[CommandInfo] = &[
    CommandInfo {
        id: Action::PlayPause,
        name: "Play / Pause",
        description: "Toggle playback between play and pause",
        shortcut: "Space",
        category: "Playback",
    },
    CommandInfo {
        id: Action::NextTrack,
        name: "Next Track",
        description: "Skip to next track in queue or shuffle",
        shortcut: "→",
        category: "Playback",
    },
    CommandInfo {
        id: Action::PreviousTrack,
        name: "Previous Track",
        description: "Play previously played track",
        shortcut: "←",
        category: "Playback",
    },
    CommandInfo {
        id: Action::ToggleShuffle,
        name: "Toggle Shuffle",
        description: "Toggle random track shuffle mode",
        shortcut: "x",
        category: "Playback",
    },
    CommandInfo {
        id: Action::CycleRepeat,
        name: "Cycle Repeat",
        description: "Cycle repeat mode: Off → All → One",
        shortcut: "r",
        category: "Playback",
    },
    CommandInfo {
        id: Action::VolumeUp,
        name: "Volume Up",
        description: "Increase playback volume by 5%",
        shortcut: "+",
        category: "Playback",
    },
    CommandInfo {
        id: Action::VolumeDown,
        name: "Volume Down",
        description: "Decrease playback volume by 5%",
        shortcut: "-",
        category: "Playback",
    },
    CommandInfo {
        id: Action::FocusSearch,
        name: "Search Songs",
        description: "Focus search bar for songs or track/playlist URLs",
        shortcut: "/",
        category: "Navigation",
    },
    CommandInfo {
        id: Action::OpenSettings,
        name: "Settings",
        description: "Open the configuration settings menu",
        shortcut: "s",
        category: "Navigation",
    },
    CommandInfo {
        id: Action::ToggleLyrics,
        name: "Lyrics",
        description: "Show lyrics for the current track",
        shortcut: "l",
        category: "Navigation",
    },
    CommandInfo {
        id: Action::ToggleAbout,
        name: "About",
        description: "Show information about ANSImuz",
        shortcut: "?",
        category: "System",
    },
    CommandInfo {
        id: Action::ClearCache,
        name: "Clear Cache",
        description: "Remove cached artwork and audio from disk",
        shortcut: "",
        category: "System",
    },
    CommandInfo {
        id: Action::ToggleProvider,
        name: "Toggle Provider",
        description: "Switch music provider (YouTube Music / Spotify)",
        shortcut: "",
        category: "System",
    },
    CommandInfo {
        id: Action::UpdateYtdlp,
        name: "Update yt-dlp (:update-ytdlp)",
        description: "Check PyPI and install verified yt-dlp overlay update",
        shortcut: "",
        category: "System",
    },
    CommandInfo {
        id: Action::Quit,
        name: "Quit",
        description: "Exit ANSImuz",
        shortcut: "q",
        category: "System",
    },
    CommandInfo {
        id: Action::ToggleFocus,
        name: "Switch Focus (Search / Queue)",
        description: "Switch list focus between search results and queue",
        shortcut: "Tab",
        category: "Navigation",
    },
    CommandInfo {
        id: Action::TogglePreview,
        name: "Toggle Preview Window",
        description: "Show or hide focused Search/Queue track preview below queue",
        shortcut: "Shift+P",
        category: "Navigation",
    },
    CommandInfo {
        id: Action::ToggleKeybinds,
        name: "Toggle Keybinds Window",
        description: "Show or hide the keybinds reference panel below results",
        shortcut: "Shift+K",
        category: "Navigation",
    },
    CommandInfo {
        id: Action::EnqueueTrack,
        name: "Enqueue Track",
        description: "Add highlighted search track to queue",
        shortcut: "a",
        category: "Playback",
    },
    CommandInfo {
        id: Action::RemoveQueueItem,
        name: "Remove from Queue",
        description: "Remove highlighted track from playback queue",
        shortcut: "Delete",
        category: "Playback",
    },
    CommandInfo {
        id: Action::MoveQueueUp,
        name: "Move Queue Item Up",
        description: "Move highlighted queue track earlier",
        shortcut: "Alt+↑",
        category: "Playback",
    },
    CommandInfo {
        id: Action::MoveQueueDown,
        name: "Move Queue Item Down",
        description: "Move highlighted queue track later",
        shortcut: "Alt+↓",
        category: "Playback",
    },
];

pub const PANEL_KEYBINDS: &[(&str, &str)] = &[
    ("↑↓", "SELECT"),
    ("ENTER", "PLAY"),
    ("SPACE", "PAUSE"),
    ("←→", "TRACK"),
    ("CTRL+←→", "SEEK ±5s"),
    ("TAB", "FOCUS"),
    ("/", "SEARCH"),
    ("A", "QUEUE"),
    ("DEL", "REMOVE"),
    ("ALT+↑↓", "REORDER"),
    ("X", "SHUFFLE"),
    ("R", "REPEAT"),
    ("L", "LYRICS"),
    (":", "COMMANDS"),
    ("?", "ABOUT"),
    ("SHIFT+P", "PREVIEW"),
    ("SHIFT+K", "KEYBINDS"),
    ("Q", "QUIT"),
];

pub fn filtered_commands(query: &str) -> Vec<&'static CommandInfo> {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return COMMANDS.iter().collect();
    }

    COMMANDS
        .iter()
        .filter(|cmd| {
            cmd.name.to_lowercase().contains(&q)
                || cmd.description.to_lowercase().contains(&q)
                || cmd.shortcut.to_lowercase().contains(&q)
                || cmd.category.to_lowercase().contains(&q)
        })
        .collect()
}

pub fn action_for_nav_key(key: KeyEvent) -> Option<Action> {
    if key.modifiers.contains(KeyModifiers::ALT) {
        return match key.code {
            KeyCode::Up => Some(Action::MoveQueueUp),
            KeyCode::Down => Some(Action::MoveQueueDown),
            _ => None,
        };
    }

    if key.modifiers.contains(KeyModifiers::CONTROL) {
        return match key.code {
            KeyCode::Char('p') | KeyCode::Char('P') => Some(Action::OpenCommandPalette),
            KeyCode::Left => Some(Action::SeekBackward),
            KeyCode::Right => Some(Action::SeekForward),
            _ => None,
        };
    }

    match key.code {
        KeyCode::Char('q') | KeyCode::Char('Q') => Some(Action::Quit),
        KeyCode::Char(' ') => Some(Action::PlayPause),
        KeyCode::Left => Some(Action::PreviousTrack),
        KeyCode::Right => Some(Action::NextTrack),
        KeyCode::Char('x') | KeyCode::Char('X') => Some(Action::ToggleShuffle),
        KeyCode::Char('r') | KeyCode::Char('R') => Some(Action::CycleRepeat),
        KeyCode::Char('+') | KeyCode::Char('=') => Some(Action::VolumeUp),
        KeyCode::Char('-') => Some(Action::VolumeDown),
        KeyCode::Char('/') => Some(Action::FocusSearch),
        KeyCode::Char('s') | KeyCode::Char('S') => Some(Action::OpenSettings),
        KeyCode::Char('l') | KeyCode::Char('L') => Some(Action::ToggleLyrics),
        KeyCode::Char('?') => Some(Action::ToggleAbout),
        KeyCode::Char(':') => Some(Action::OpenCommandPalette),
        KeyCode::Char('P') => Some(Action::TogglePreview),
        KeyCode::Char('p') if key.modifiers.contains(KeyModifiers::SHIFT) => {
            Some(Action::TogglePreview)
        }
        KeyCode::Char('K') => Some(Action::ToggleKeybinds),
        KeyCode::Char('k') if key.modifiers.contains(KeyModifiers::SHIFT) => {
            Some(Action::ToggleKeybinds)
        }
        KeyCode::Tab | KeyCode::BackTab => Some(Action::ToggleFocus),
        KeyCode::Char('a') | KeyCode::Char('A') => Some(Action::EnqueueTrack),
        KeyCode::Delete => Some(Action::RemoveQueueItem),
        _ => None,
    }
}

pub fn dispatch_action(
    action: Action,
    app: &mut App,
    player: &mut AudioPlayer,
    player_tx: &Sender<PlayerEvent>,
    search_tx: &Sender<crate::music::SearchResponse>,
    resolve_tx: &Sender<crate::music::ResolveResponse>,
) {
    match action {
        Action::PlayPause => {
            if app.is_resolving() {
                app.cancel_pending_resolution();
                app.set_status("RESOLVE CANCELLED");
                return;
            }

            if app.playing.is_some() || app.current_track().is_some() {
                match player.toggle_pause() {
                    Ok(()) => {
                        let new_paused = !app.is_paused();
                        app.set_paused(new_paused);
                        app.lyrics_synchronizer.set_paused(new_paused);
                        if let Some(worker) = &app.discord_worker {
                            if new_paused {
                                worker.paused();
                            } else {
                                let pos = app.current_position.unwrap_or(std::time::Duration::ZERO);
                                worker.resumed(pos);
                            }
                        }
                        app.set_status(if app.is_paused() {
                            "PAUSED".to_string()
                        } else {
                            now_playing(app)
                        });
                    }
                    Err(error) => app.set_status(format!("PLAYER ERROR: {error}")),
                }
            } else if app.list_focus == ListFocus::Queue && !app.queue.is_empty() {
                play_queue_item(
                    app,
                    player,
                    player_tx.clone(),
                    resolve_tx.clone(),
                    app.queue_selected,
                );
            } else if !app.tracks.is_empty() {
                play_search_result(
                    app,
                    player,
                    player_tx.clone(),
                    resolve_tx.clone(),
                    app.selected,
                );
            }
        }

        Action::NextTrack => {
            play_next(app, player, player_tx.clone(), resolve_tx.clone());
        }

        Action::PreviousTrack => {
            play_previous(app, player, player_tx.clone(), resolve_tx.clone());
        }

        Action::SeekBackward => {
            super::playback::seek_playback(app, player, player_tx, -5.0);
        }

        Action::SeekForward => {
            super::playback::seek_playback(app, player, player_tx, 5.0);
        }

        Action::ToggleShuffle => {
            app.shuffle = !app.shuffle;
            if app.shuffle {
                app.shuffle_queue();
            }
            app.set_status(if app.shuffle {
                "SHUFFLE ON"
            } else {
                "SHUFFLE OFF"
            });
        }

        Action::CycleRepeat => {
            app.repeat = match app.repeat {
                Repeat::Off => Repeat::All,
                Repeat::All => Repeat::One,
                Repeat::One => Repeat::Off,
            };

            app.set_status(match app.repeat {
                Repeat::All => "REPEAT ALL",
                Repeat::One => "REPEAT ONE",
                Repeat::Off => "REPEAT OFF",
            });
        }

        Action::VolumeUp => {
            app.volume = app.volume.saturating_add(5).min(100);
            let _ = player.set_volume(app.volume);
        }

        Action::VolumeDown => {
            app.volume = app.volume.saturating_sub(5);
            let _ = player.set_volume(app.volume);
        }

        Action::FocusSearch => {
            app.close_command_palette();
            app.about_open = false;
            app.settings_open = false;
            app.lyrics_open = false;
            app.mode = Mode::Type;
        }

        Action::OpenSettings => {
            app.close_command_palette();
            app.about_open = false;
            app.settings_open = true;
        }

        Action::ToggleLyrics => {
            app.close_command_palette();
            app.about_open = false;
            if app.settings_open {
                app.settings_open = false;
                app.open_lyrics();
            } else {
                app.toggle_lyrics();
            }
        }

        Action::ToggleAbout => {
            app.toggle_about();
        }

        Action::OpenCommandPalette => {
            app.open_command_palette();
        }

        Action::ToggleProvider => {
            app.cancel_pending_resolution();
            app.settings.provider = app.settings.provider.toggle();
            if let Err(error) = app.settings.save() {
                app.set_status(format!("SETTINGS ERROR: {error}"));
            } else {
                app.set_status(format!("PROVIDER: {}", app.settings.provider.label()));
            }
            refetch_if_needed(app, search_tx);
        }
        Action::ClearCache => match crate::config::clear_caches() {
            Ok(()) => app.set_status("CACHES CLEARED"),
            Err(error) => app.set_status(format!("CACHE ERROR: {error}")),
        },

        Action::Quit => {
            app.open_quit_dialog();
        }
        Action::ToggleFocus => {
            app.toggle_focus();
        }
        Action::TogglePreview => {
            app.toggle_preview_window(true);
        }
        Action::ToggleKeybinds => {
            app.toggle_keybinds_window(true);
        }
        Action::EnqueueTrack => {
            if app.list_focus == ListFocus::Search {
                app.enqueue_selected();
            }
        }
        Action::RemoveQueueItem => {
            if app.list_focus == ListFocus::Queue
                && let Some(entry) = app.remove_queue_item(app.queue_selected)
            {
                app.set_status(format!("REMOVED: {}", entry.track.title));
            }
        }
        Action::MoveQueueUp => {
            if app.list_focus == ListFocus::Queue {
                app.move_selected_queue_item(-1);
            }
        }
        Action::MoveQueueDown => {
            if app.list_focus == ListFocus::Queue {
                app.move_selected_queue_item(1);
            }
        }
        Action::UpdateYtdlp => {
            if let Some(tx) = app.ytdlp_update_tx.clone() {
                app.set_status("Checking PyPI for yt-dlp updates...");
                crate::ytdlp::spawn_install_update(tx);
            } else {
                app.set_status("Updater worker is unavailable");
            }
        }
    }
}
