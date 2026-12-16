pub mod components;
pub mod screens;
pub mod theme;

use ratatui::{Frame, layout::Alignment, widgets::Paragraph};

use crate::app::App;
use screens::{
    about::render_about, command_palette::render_command_palette, lyrics::render_lyrics,
    player::render_player, quit_dialog::render_quit_dialog, settings::render_settings,
};

fn current_palette_color(app: &App) -> Option<(u8, u8, u8)> {
    if !app.settings.art_palette {
        return None;
    }

    let current = app
        .current_track()
        .or(app.pending_track())
        .or_else(|| app.tracks.get(app.selected));

    current.and_then(|track| {
        track
            .art_url
            .as_deref()
            .and_then(crate::artwork::dominant_color)
    })
}

pub fn render(app: &App, frame: &mut Frame, playback: Option<(f64, Option<f64>)>) {
    let area = frame.area();

    if area.width < 40 || area.height < 24 {
        frame.render_widget(
            Paragraph::new("TERMINAL TOO SMALL").alignment(Alignment::Center),
            area,
        );
        return;
    }

    let palette = current_palette_color(app);
    let theme = theme::Theme::new(palette);
    let effective_playback = if app.seek_sync.is_some()
        && let Some(pos) = app.current_position
    {
        let dur = playback.and_then(|(_, d)| d).or_else(|| {
            app.current_track()
                .and_then(|t| t.duration_ms)
                .filter(|&ms| ms > 0)
                .map(|ms| ms as f64 / 1000.0)
        });
        Some((pos.as_secs_f64(), dur))
    } else {
        playback
    };

    if app.settings_open {
        render_settings(frame, area, &app.settings, app.settings_cursor, &theme);
    } else if app.lyrics_open {
        render_lyrics(frame, area, app, effective_playback, &theme);
    } else {
        render_player(frame, area, app, effective_playback, &theme);
    }

    if app.quit_dialog_open {
        render_quit_dialog(frame, area, app.quit_dialog_choice, &theme);
    } else if app.about_open {
        render_about(frame, area, app.resolver_status.as_ref(), &theme);
    } else if app.command_palette_open {
        render_command_palette(
            frame,
            area,
            &app.command_palette_query,
            app.command_palette_cursor,
            &theme,
        );
    }
}
