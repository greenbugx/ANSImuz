use std::cell::Cell;

use ratatui::{
    Frame,
    layout::Rect,
    text::Line,
    widgets::{List, ListItem, ListState, Scrollbar, ScrollbarOrientation, ScrollbarState},
};

use crate::music::Track;
use crate::ui::components::queue_list::compute_list_scroll_offset;
use crate::ui::theme::{Theme, truncate};

pub fn render_track_list(
    frame: &mut Frame,
    area: Rect,
    tracks: &[Track],
    selected_idx: usize,
    empty_msg: Option<&str>,
    is_focused: bool,
    theme: &Theme,
) {
    let local_offset = Cell::new(0);
    render_track_list_with_scroll(
        frame,
        area,
        tracks,
        selected_idx,
        &local_offset,
        empty_msg,
        is_focused,
        theme,
    );
}

#[allow(clippy::too_many_arguments)]
pub fn render_track_list_with_scroll(
    frame: &mut Frame,
    area: Rect,
    tracks: &[Track],
    selected_idx: usize,
    scroll_offset: &Cell<usize>,
    empty_msg: Option<&str>,
    is_focused: bool,
    theme: &Theme,
) {
    if area.width < 3 || area.height == 0 {
        return;
    }

    if tracks.is_empty() {
        scroll_offset.set(0);
        let items: Vec<ListItem> = empty_msg
            .map(|m| ListItem::new(Line::from(m).centered().style(theme.dim)))
            .into_iter()
            .collect();
        frame.render_widget(List::new(items), area);
        return;
    }

    let viewport_h = area.height as usize;
    let needs_scrollbar = tracks.len() > viewport_h && area.width >= 6 && viewport_h >= 2;
    let list_area = if needs_scrollbar {
        Rect {
            width: area.width.saturating_sub(1),
            ..area
        }
    } else {
        area
    };

    let selected = selected_idx.min(tracks.len() - 1);
    let offset =
        compute_list_scroll_offset(scroll_offset.get(), selected, tracks.len(), viewport_h);
    scroll_offset.set(offset);

    let num_width = tracks.len().to_string().len().max(2);
    let prefix_chars = num_width + 4; // " " + number + ". " + trailing margin
    let available = (list_area.width as usize).saturating_sub(prefix_chars);
    let title_w = (available * 3 / 5).max(10);
    let artist_w = available.saturating_sub(title_w + 3).max(4);

    let items: Vec<ListItem> = tracks
        .iter()
        .enumerate()
        .map(|(i, track)| {
            let title = truncate(&track.title, title_w).to_uppercase();
            let artist = truncate(&track.artist, artist_w).to_uppercase();
            let label = if available > 18 && !artist.is_empty() {
                format!(" {:>num_width$}. {} | {}", i + 1, title, artist)
            } else {
                format!(" {:>num_width$}. {}", i + 1, title)
            };

            let style = if is_focused {
                if i == selected {
                    theme.highlight
                } else {
                    theme.primary
                }
            } else {
                theme.dim
            };

            ListItem::new(label).style(style)
        })
        .collect();

    let mut list_state = ListState::default();
    *list_state.offset_mut() = offset;
    list_state.select(Some(selected));

    frame.render_stateful_widget(List::new(items), list_area, &mut list_state);

    if needs_scrollbar {
        let max_offset = tracks.len().saturating_sub(viewport_h);
        let mut scrollbar_state = ScrollbarState::new(max_offset + 1)
            .viewport_content_length(viewport_h)
            .position(offset);
        let scrollbar = Scrollbar::new(ScrollbarOrientation::VerticalRight)
            .begin_symbol(None)
            .end_symbol(None)
            .track_symbol(Some("│"))
            .thumb_symbol("█")
            .track_style(theme.dim)
            .thumb_style(if is_focused {
                theme.bold_primary
            } else {
                theme.primary
            });
        frame.render_stateful_widget(scrollbar, area, &mut scrollbar_state);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ratatui::Terminal;
    use ratatui::backend::TestBackend;

    #[test]
    fn test_track_list_scrolls_smoothly_with_scrollbar_for_50_results() {
        let theme = Theme::new(None);
        let backend = TestBackend::new(36, 10);
        let mut terminal = Terminal::new(backend).unwrap();

        let tracks: Vec<Track> = (1..=50)
            .map(|i| Track::new(format!("Track {i}"), format!("Artist {i}")))
            .collect();
        let scroll_offset = Cell::new(0);

        terminal
            .draw(|frame| {
                render_track_list_with_scroll(
                    frame,
                    frame.area(),
                    &tracks,
                    18,
                    &scroll_offset,
                    None,
                    true,
                    &theme,
                );
            })
            .unwrap();

        assert_eq!(scroll_offset.get(), 9);
        let buf = terminal.backend().buffer();
        let row_0 = (0..35).map(|x| buf[(x, 0)].symbol()).collect::<String>();
        let row_9 = (0..35).map(|x| buf[(x, 9)].symbol()).collect::<String>();
        assert!(
            row_0.contains("10.") && row_0.contains("TRACK 10"),
            "{row_0}"
        );
        assert!(
            row_9.contains("19.") && row_9.contains("TRACK 19"),
            "{row_9}"
        );

        let scrollbar_col: Vec<&str> = (0..10).map(|y| buf[(35, y)].symbol()).collect();
        assert!(
            scrollbar_col.contains(&"█") && scrollbar_col.contains(&"│"),
            "Overflowing search results must display scrollbar on right column: {scrollbar_col:?}"
        );

        // Moving up within visible window keeps scroll_offset steady (no jerky snap)
        terminal
            .draw(|frame| {
                render_track_list_with_scroll(
                    frame,
                    frame.area(),
                    &tracks,
                    14,
                    &scroll_offset,
                    None,
                    true,
                    &theme,
                );
            })
            .unwrap();
        assert_eq!(scroll_offset.get(), 9);

        // Short list fitting within viewport renders no scrollbar and resets offset
        terminal
            .draw(|frame| {
                render_track_list_with_scroll(
                    frame,
                    frame.area(),
                    &tracks[..5],
                    2,
                    &scroll_offset,
                    None,
                    true,
                    &theme,
                );
            })
            .unwrap();
        assert_eq!(scroll_offset.get(), 0);
        let short_buf = terminal.backend().buffer();
        let no_scrollbar_col: Vec<&str> = (0..10).map(|y| short_buf[(35, y)].symbol()).collect();
        assert!(
            !no_scrollbar_col.contains(&"█") && !no_scrollbar_col.contains(&"│"),
            "Short result list should not draw scrollbar: {no_scrollbar_col:?}"
        );
    }
}
