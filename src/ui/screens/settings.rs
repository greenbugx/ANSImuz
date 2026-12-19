use ratatui::{
    Frame,
    layout::{Alignment, Constraint, Layout, Rect},
    style::{Color, Modifier, Style},
    text::{Line, Span},
    widgets::Paragraph,
};

use crate::config::{Provider, Settings};
use crate::ui::theme::Theme;

pub const SETTINGS_COUNT: usize = 9;

pub fn render_settings(
    frame: &mut Frame,
    area: Rect,
    settings: &Settings,
    cursor: usize,
    theme: &Theme,
) {
    let primary = theme.primary;
    let bold_primary = theme.bold_primary;
    let dim = theme.dim;

    let cache_state = if settings.audio_cache { "ON" } else { "OFF" };
    let cache_style = if settings.audio_cache {
        bold_primary
    } else {
        dim
    };

    let palette_state = if settings.art_palette { "ON" } else { "OFF" };
    let palette_style = if settings.art_palette {
        bold_primary
    } else {
        dim
    };
    let preview_state = if settings.preview_window { "ON" } else { "OFF" };
    let preview_style = if settings.preview_window {
        bold_primary
    } else {
        dim
    };
    let keybinds_state = if settings.keybinds_window {
        "ON"
    } else {
        "OFF"
    };
    let keybinds_style = if settings.keybinds_window {
        bold_primary
    } else {
        dim
    };
    let discord_on = settings.discord.enabled;
    let discord_state = if discord_on { "ON" } else { "OFF" };
    let discord_style = if discord_on { bold_primary } else { dim };

    let mode = if settings.art_hq { "HQ" } else { "PIXEL" };
    let mode_style = if settings.art_hq { bold_primary } else { dim };

    let cache_size = crate::config::cache_bytes();
    let size_text = if cache_size > 0 {
        crate::config::human_size(cache_size)
    } else {
        "EMPTY".to_string()
    };
    let size_style = if cache_size > 0 { bold_primary } else { dim };

    let provider_desc = match settings.provider {
        Provider::YtMusic => "Stream directly from YouTube Music".to_string(),
        Provider::Spotify => "Search Spotify with lazy YouTube resolution".to_string(),
    };

    let auto_update_state = settings.auto_update_ytdlp.label();
    let auto_update_style = match settings.auto_update_ytdlp {
        crate::config::AutoUpdateMode::Off => dim,
        _ => bold_primary,
    };

    let setting_rows = [
        (
            "Provider:".to_string(),
            settings.provider.label().to_string(),
            bold_primary,
            provider_desc,
        ),
        (
            "Audio Cache:".to_string(),
            cache_state.to_string(),
            cache_style,
            "Save played songs to cache for instant replays".to_string(),
        ),
        (
            "Art Mode:".to_string(),
            mode.to_string(),
            mode_style,
            "HQ uses true graphics, pixel uses unicode blocks".to_string(),
        ),
        (
            "Art Palette:".to_string(),
            palette_state.to_string(),
            palette_style,
            "Tint the selected track with the artwork colors".to_string(),
        ),
        (
            "Preview Window:".to_string(),
            preview_state.to_string(),
            preview_style,
            "Preview focused Search/Queue artwork below queue while playing".to_string(),
        ),
        (
            "Keybinds Window:".to_string(),
            keybinds_state.to_string(),
            keybinds_style,
            "Show or hide the keybinds panel below search results".to_string(),
        ),
        (
            "Discord RPC:".to_string(),
            discord_state.to_string(),
            discord_style,
            "Share listening activity to Discord Rich Presence".to_string(),
        ),
        (
            "yt-dlp Updates:".to_string(),
            auto_update_state.to_string(),
            auto_update_style,
            "Overlay update policy (ASK / ON / OFF)".to_string(),
        ),
        (
            "Clear Caches:".to_string(),
            size_text,
            size_style,
            "Removes cached artwork and audio".to_string(),
        ),
    ];

    let cursor = cursor.min(setting_rows.len() - 1);
    let block_height = setting_rows.len() as u16 + 4;
    let top = area.y + (area.height - block_height) / 2;

    let name_width = setting_rows
        .iter()
        .map(|(name, value, ..)| name.chars().count() + value.chars().count() + 1)
        .max()
        .unwrap_or(0) as u16;
    let description_width = setting_rows
        .iter()
        .map(|(.., description)| description.chars().count())
        .max()
        .unwrap_or(0) as u16;

    let table_width = (name_width + 2 + description_width).min(area.width);
    let table_x = area.x + (area.width - table_width) / 2;

    frame.render_widget(
        Paragraph::new("SETTINGS")
            .style(bold_primary)
            .alignment(Alignment::Center),
        Rect {
            x: area.x,
            y: top,
            width: area.width,
            height: 1,
        },
    );

    for (offset, (name, value, value_style, description)) in setting_rows.iter().enumerate() {
        let active = offset == cursor;
        let row = Rect {
            x: table_x,
            y: top + 2 + offset as u16,
            width: table_width,
            height: 1,
        };

        let columns = Layout::horizontal([
            Constraint::Length(name_width),
            Constraint::Length(2),
            Constraint::Min(description_width),
        ])
        .split(row);

        let cell_style = if active {
            Style::default().bg(theme.accent)
        } else {
            Style::default()
        };

        let name_style = if active {
            Style::default().fg(Color::Black)
        } else {
            primary
        };

        let value_style = if active {
            Style::default()
                .fg(Color::Black)
                .add_modifier(Modifier::BOLD)
        } else {
            *value_style
        };

        frame.render_widget(
            Paragraph::new(Line::from(vec![
                Span::styled(name.as_str(), name_style),
                Span::raw(" "),
                Span::styled(value.as_str(), value_style),
            ]))
            .style(cell_style)
            .alignment(Alignment::Right),
            columns[0],
        );

        let description_style = if active {
            Style::default().fg(Color::Black)
        } else {
            dim
        };

        frame.render_widget(
            Paragraph::new(description.as_str()).style(description_style),
            columns[2],
        );
    }

    frame.render_widget(
        Paragraph::new("↑↓ SELECT   SPACE TOGGLE   ESC BACK")
            .style(dim)
            .alignment(Alignment::Center),
        Rect {
            x: area.x,
            y: top + block_height - 1,
            width: area.width,
            height: 1,
        },
    );
}

#[cfg(test)]
mod tests {
    use super::*;
    use ratatui::Terminal;
    use ratatui::backend::TestBackend;

    #[test]
    fn test_render_settings_shows_keybinds_window_option() {
        let settings = Settings {
            keybinds_window: false,
            ..Default::default()
        };
        let theme = Theme::new(None);
        let area = Rect::new(0, 0, 100, 28);
        let backend = TestBackend::new(area.width, area.height);
        let mut terminal = Terminal::new(backend).unwrap();

        terminal
            .draw(|frame| {
                render_settings(frame, area, &settings, 5, &theme);
            })
            .unwrap();

        let buf = terminal.backend().buffer();
        let text: String = (0..area.height)
            .map(|y| {
                (0..area.width)
                    .map(|x| buf[(x, y)].symbol())
                    .collect::<String>()
            })
            .collect();
        assert!(text.contains("Preview Window:"));
        assert!(text.contains("Keybinds Window:"));
        assert!(text.contains("OFF"));
    }
}
