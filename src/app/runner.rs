use std::{
    io::{self, Write},
    sync::mpsc::{self, Receiver, Sender},
    time::Duration,
};

use crossterm::{
    cursor::MoveTo,
    event::{self, Event, KeyCode, KeyEventKind, KeyModifiers},
    queue,
    style::{
        Attribute, Color as CrosstermColor, Colors as CrosstermColors, Print, SetAttribute,
        SetColors,
    },
    terminal::{BeginSynchronizedUpdate, EndSynchronizedUpdate},
};
use ratatui::{
    Terminal,
    backend::{Backend, CrosstermBackend},
    buffer::{Buffer, Cell, CellDiffOption},
    layout::Rect,
    style::Color,
};

use super::{
    events::{handle_key, handle_paste},
    state::App,
};
use crate::music::{PlaylistResponse, PrefetchResolveResponse, ResolveResponse, SearchResponse};
use crate::playback::{AudioPlayer, PlayerEvent};

pub use super::playback::{
    advance_playback, handle_playback_ended, handle_playback_failed, handle_player_event,
    handle_prefetch_response, handle_resolve_response, now_playing, play_next, play_next_queued,
    play_previous, play_queue_item, play_search_result, play_track, recover_queue_failure,
    refill_queue_from_repeat_all, start_playback,
};
pub use super::search::{handle_playlist_result, handle_search_result, refetch_if_needed};

pub fn run(
    terminal: &mut Terminal<CrosstermBackend<std::io::Stdout>>,
) -> Result<(), Box<dyn std::error::Error>> {
    let mut app = App::new();
    app.init_discord();
    let mut warmup_rx = Some(crate::ytdlp::spawn_warmup());
    let mut player = AudioPlayer::from_backend(app.settings.backend);
    if let Some(msg) = player.startup_message() {
        crate::playback::player::log_playback(msg);
    }

    let (search_tx, search_rx): (Sender<SearchResponse>, Receiver<SearchResponse>) =
        mpsc::channel();
    let (playlist_tx, playlist_rx): (Sender<PlaylistResponse>, Receiver<PlaylistResponse>) =
        mpsc::channel();
    app.playlist_tx = Some(playlist_tx);
    let (clipboard_tx, clipboard_rx): (Sender<String>, Receiver<String>) = mpsc::channel();
    app.clipboard_tx = Some(clipboard_tx);
    let (player_tx, player_rx): (Sender<PlayerEvent>, Receiver<PlayerEvent>) = mpsc::channel();
    let (resolve_tx, resolve_rx): (Sender<ResolveResponse>, Receiver<ResolveResponse>) =
        mpsc::channel();
    let (prefetch_tx, prefetch_rx): (
        Sender<PrefetchResolveResponse>,
        Receiver<PrefetchResolveResponse>,
    ) = mpsc::channel();
    app.prefetch_tx = Some(prefetch_tx);
    let (update_tx, update_rx): (
        Sender<crate::ytdlp::UpdateEvent>,
        Receiver<crate::ytdlp::UpdateEvent>,
    ) = mpsc::channel();
    app.ytdlp_update_tx = Some(update_tx.clone());
    let (lyrics_worker, lyrics_rx) = crate::lyrics::LyricsWorker::spawn();
    app.lyrics_worker = Some(lyrics_worker);

    let mut playback: Option<(f64, Option<f64>)> = None;

    let mut render_state = FrameRenderState::default();

    loop {
        while let Ok(response) = search_rx.try_recv() {
            handle_search_result(&mut app, response);
        }

        while let Ok(response) = playlist_rx.try_recv() {
            handle_playlist_result(&mut app, response);
        }

        while let Ok(text) = clipboard_rx.try_recv() {
            app.clipboard_in_flight = false;
            handle_paste(&mut app, &text);
        }

        if let Some(rx) = warmup_rx.as_ref()
            && let Ok(res) = rx.try_recv()
        {
            match res {
                Ok(status) => {
                    app.apply_resolver_status(&status);
                    if app.settings.auto_update_ytdlp != crate::config::AutoUpdateMode::Off {
                        crate::ytdlp::spawn_update_check(update_tx.clone());
                    }
                }
                Err(err) => {
                    app.apply_resolver_warmup_error(&err);
                }
            }
            warmup_rx = None;
        }

        while let Ok(update_event) = update_rx.try_recv() {
            app.handle_update_event(update_event, Some(&update_tx));
        }

        let _ = player.poll_events();

        while let Ok(response) = resolve_rx.try_recv() {
            handle_resolve_response(&mut app, &mut player, &player_tx, &resolve_tx, response);
        }

        while let Ok(response) = prefetch_rx.try_recv() {
            handle_prefetch_response(&mut app, &player, response);
        }

        app.flush_scheduled_prefetch();

        while let Ok(event) = lyrics_rx.try_recv() {
            app.handle_lyrics_event(event);
        }

        while let Ok(event) = player_rx.try_recv() {
            handle_player_event(
                &mut app,
                &mut player,
                &player_tx,
                &resolve_tx,
                event,
                &mut playback,
            );
        }
        if app.current_track().is_none() {
            playback = None;
        }

        let can_show_preview = app.settings.preview_window
            && !app.settings_open
            && !app.lyrics_open
            && terminal.size().is_ok_and(|sz| {
                crate::ui::screens::player::layout_player_with_preview(
                    Rect::new(0, 0, sz.width, sz.height),
                    true,
                )
                .preview_area
                .width
                    >= 8
            });
        app.sync_preview_artwork(can_show_preview);

        draw_frame_clean(terminal, &app, playback, &mut render_state)?;

        if event::poll(Duration::from_millis(80))? {
            match event::read()? {
                Event::Key(key) => {
                    if key.kind == KeyEventKind::Release {
                        continue;
                    }

                    if key.code == KeyCode::Char('c')
                        && key.modifiers.contains(KeyModifiers::CONTROL)
                    {
                        app.should_quit = true;
                    } else {
                        handle_key(
                            &mut app,
                            &mut player,
                            key,
                            &search_tx,
                            &player_tx,
                            &resolve_tx,
                        );
                    }
                }
                Event::Paste(text) => {
                    handle_paste(&mut app, &text);
                }
                _ => {}
            }
        }

        if app.should_quit {
            break;
        }
    }

    player.stop();

    if let Some(mut worker) = app.discord_worker.take() {
        worker.shutdown();
    }

    if let Some(mut worker) = app.lyrics_worker.take() {
        worker.shutdown();
    }

    Ok(())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct ScreenModeSnapshot {
    settings_open: bool,
    lyrics_open: bool,
    quit_dialog_open: bool,
    about_open: bool,
    command_palette_open: bool,
}

impl ScreenModeSnapshot {
    fn from_app(app: &App) -> Self {
        Self {
            settings_open: app.settings_open,
            lyrics_open: app.lyrics_open,
            quit_dialog_open: app.quit_dialog_open,
            about_open: app.about_open,
            command_palette_open: app.command_palette_open,
        }
    }

    fn is_solo_lyrics(self) -> bool {
        self.lyrics_open
            && !self.settings_open
            && !self.quit_dialog_open
            && !self.about_open
            && !self.command_palette_open
    }
}

#[derive(Default)]
struct FrameRenderState {
    screen_mode: Option<ScreenModeSnapshot>,
    prev_lyrics_area: Option<Rect>,
    prev_lyrics_cells: Vec<Cell>,
}

fn is_plain_empty_cell(cell: &Cell) -> bool {
    cell.symbol() == " "
        && cell.fg == Color::Reset
        && cell.bg == Color::Reset
        && cell.modifier.is_empty()
        && matches!(cell.diff_option, CellDiffOption::None)
}

fn prepare_lyrics_scrub(
    buf: &mut Buffer,
    area: Rect,
    is_solo_lyrics: bool,
    state: &mut FrameRenderState,
) -> Option<Rect> {
    if !is_solo_lyrics || area.width < 40 || area.height < 24 {
        state.prev_lyrics_area = None;
        state.prev_lyrics_cells.clear();
        return None;
    }

    let lyrics_area = crate::ui::screens::lyrics::layout_lyrics(area).col_lyrics;
    if lyrics_area.width == 0 || lyrics_area.height == 0 {
        state.prev_lyrics_area = None;
        state.prev_lyrics_cells.clear();
        return None;
    }

    let count = usize::from(lyrics_area.width) * usize::from(lyrics_area.height);
    let mut snapshot = Vec::with_capacity(count);
    for y in lyrics_area.top()..lyrics_area.bottom() {
        for x in lyrics_area.left()..lyrics_area.right() {
            snapshot.push(buf[(x, y)].clone());
        }
    }

    let changed =
        state.prev_lyrics_area != Some(lyrics_area) || state.prev_lyrics_cells != snapshot;

    state.prev_lyrics_area = Some(lyrics_area);
    state.prev_lyrics_cells = snapshot;

    if !changed {
        return None;
    }

    // Complex graphemes whose unicode-width exceeds terminal glyph width skip trailing cells in
    // BufferDiff, so clearing the lyrics column before repainting avoids stale leftover glyphs.
    for y in lyrics_area.top()..lyrics_area.bottom() {
        for x in lyrics_area.left()..lyrics_area.right() {
            let cell = &mut buf[(x, y)];
            if !is_plain_empty_cell(cell) {
                cell.set_diff_option(CellDiffOption::AlwaysUpdate);
            }
        }
    }

    Some(lyrics_area)
}

fn scrub_terminal_rect(writer: &mut impl Write, rect: Rect) -> io::Result<()> {
    let blank_row = " ".repeat(rect.width as usize);
    queue!(
        writer,
        SetAttribute(Attribute::Reset),
        SetColors(CrosstermColors::new(
            CrosstermColor::Reset,
            CrosstermColor::Reset,
        ))
    )?;
    for y in rect.top()..rect.bottom() {
        queue!(writer, MoveTo(rect.left(), y), Print(&blank_row))?;
    }
    Ok(())
}

fn draw_frame_clean(
    terminal: &mut Terminal<CrosstermBackend<io::Stdout>>,
    app: &App,
    playback: Option<(f64, Option<f64>)>,
    render_state: &mut FrameRenderState,
) -> io::Result<()> {
    let mode = ScreenModeSnapshot::from_app(app);
    if render_state.screen_mode != Some(mode) {
        terminal.clear()?;
        render_state.screen_mode = Some(mode);
        render_state.prev_lyrics_area = None;
        render_state.prev_lyrics_cells.clear();
    }

    terminal.autoresize()?;

    let area = {
        let mut frame = terminal.get_frame();
        crate::ui::render(app, &mut frame, playback);
        frame.area()
    };

    let scrub_rect = prepare_lyrics_scrub(
        terminal.current_buffer_mut(),
        area,
        mode.is_solo_lyrics(),
        render_state,
    );

    if let Some(rect) = scrub_rect {
        queue!(terminal.backend_mut(), BeginSynchronizedUpdate)?;
        scrub_terminal_rect(terminal.backend_mut(), rect)?;
    }

    terminal.flush()?;
    terminal.hide_cursor()?;
    terminal.swap_buffers();

    if scrub_rect.is_some() {
        queue!(terminal.backend_mut(), EndSynchronizedUpdate)?;
    }
    Backend::flush(terminal.backend_mut())?;

    Ok(())
}
