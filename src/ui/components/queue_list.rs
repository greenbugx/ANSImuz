use std::cell::Cell;

use ratatui::{
    Frame,
    layout::{Alignment, Rect},
    text::Line,
    widgets::{
        List, ListItem, ListState, Paragraph, Scrollbar, ScrollbarOrientation, ScrollbarState,
    },
};

use crate::app::QueueEntry;
use crate::ui::theme::{Theme, truncate};

pub fn compute_list_scroll_offset(
    prev_offset: usize,
    selected: usize,
    len: usize,
    viewport_h: usize,
) -> usize {
    if len == 0 || viewport_h == 0 || len <= viewport_h {
        return 0;
    }
    let selected = selected.min(len - 1);
    let max_offset = len - viewport_h;
    let mut offset = prev_offset.min(max_offset);
    if selected < offset {
        offset = selected;
    } else if selected >= offset + viewport_h {
        offset = selected + 1 - viewport_h;
    }
    offset
}

pub fn render_queue_list(
    frame: &mut Frame,
    area: Rect,
    queue: &[QueueEntry],
    selected_idx: usize,
    is_focused: bool,
    theme: &Theme,
) {
    let local_offset = Cell::new(0);
    render_queue_list_with_scroll(
        frame,
        area,
        queue,
        selected_idx,
        &local_offset,
        is_focused,
        theme,
    );
}

pub fn render_queue_list_with_scroll(
    frame: &mut Frame,
    area: Rect,
    queue: &[QueueEntry],
    selected_idx: usize,
    scroll_offset: &Cell<usize>,
    is_focused: bool,
    theme: &Theme,
) {
    if area.width < 3 || area.height == 0 {
        return;
    }

    if queue.is_empty() {
        scroll_offset.set(0);
        let lines = if area.height >= 4 && area.width >= 16 {
            if is_focused {
                vec![
                    Line::from("Queue is empty").centered().style(theme.dim),
                    Line::from("Tab → Search").centered().style(theme.dim),
                    Line::from("A → Add to queue").centered().style(theme.dim),
                ]
            } else {
                vec![
                    Line::from("Queue is empty").centered().style(theme.dim),
                    Line::from("Press 'A' to add").centered().style(theme.dim),
                ]
            }
        } else if area.height >= 3 && area.width >= 16 {
            vec![
                Line::from("Queue is empty").centered().style(theme.dim),
                Line::from(if is_focused {
                    "Tab → Search | A → Add"
                } else {
                    "Press 'A' to add"
                })
                .centered()
                .style(theme.dim),
            ]
        } else if area.width >= 14 {
            vec![Line::from("Queue is empty").centered().style(theme.dim)]
        } else if area.width >= 7 {
            vec![Line::from("Empty").centered().style(theme.dim)]
        } else {
            vec![Line::from("…").centered().style(theme.dim)]
        };

        let y_offset = area.height.saturating_sub(lines.len() as u16) / 2;
        let centered_area = Rect {
            x: area.x,
            y: area.y + y_offset,
            width: area.width,
            height: area.height.saturating_sub(y_offset),
        };
        frame.render_widget(
            Paragraph::new(lines).alignment(Alignment::Center),
            centered_area,
        );
        return;
    }

    let viewport_h = area.height as usize;
    let needs_scrollbar = queue.len() > viewport_h && area.width >= 6 && viewport_h >= 2;
    let list_area = if needs_scrollbar {
        Rect {
            width: area.width.saturating_sub(1),
            ..area
        }
    } else {
        area
    };

    let selected = selected_idx.min(queue.len() - 1);
    let offset = compute_list_scroll_offset(scroll_offset.get(), selected, queue.len(), viewport_h);
    scroll_offset.set(offset);

    let num_width = queue.len().to_string().len().max(2);
    let prefix_chars = num_width + 3; // " " + number + ". "
    let available = (list_area.width as usize).saturating_sub(prefix_chars);
    let title_w = (available * 3 / 5).max(6);
    let artist_w = available.saturating_sub(title_w + 3).max(4);

    let items: Vec<ListItem> = queue
        .iter()
        .enumerate()
        .map(|(i, entry)| {
            let title = truncate(&entry.track.title, title_w).to_uppercase();
            let artist = truncate(&entry.track.artist, artist_w).to_uppercase();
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
        let max_offset = queue.len().saturating_sub(viewport_h);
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
    fn test_empty_queue_vertically_centered() {
        let theme = Theme::new(None);
        let backend = TestBackend::new(30, 10);
        let mut terminal = Terminal::new(backend).unwrap();

        terminal
            .draw(|frame| {
                render_queue_list(frame, frame.area(), &[], 0, false, &theme);
            })
            .unwrap();

        let buffer = terminal.backend().buffer();

        // Row 0 should NOT contain "Queue is empty" because it is vertically centered
        let row_0 = (0..30).map(|x| buffer[(x, 0)].symbol()).collect::<String>();
        assert!(
            !row_0.contains("Queue is empty"),
            "Top row 0 must not contain empty text when centered, got: {row_0}"
        );

        // Center row (around row 4) should contain "Queue is empty"
        let center_row = (0..30).map(|x| buffer[(x, 4)].symbol()).collect::<String>();
        assert!(
            center_row.contains("Queue is empty"),
            "Center row 4 must contain 'Queue is empty', got: {center_row}"
        );
    }

    #[test]
    fn test_queue_list_scrolls_smoothly_with_scrollbar_for_long_queue() {
        use crate::music::Track;

        let theme = Theme::new(None);
        let queue: Vec<QueueEntry> = (0..30)
            .map(|i| QueueEntry {
                id: i as u64 + 1,
                track: Track::new(format!("Song {:02}", i + 1), "Artist"),
            })
            .collect();

        // Compact 10-row viewport (e.g. half-height queue when preview window is active)
        let backend = TestBackend::new(34, 10);
        let mut terminal = Terminal::new(backend).unwrap();
        let scroll_offset = Cell::new(0);

        // At selection 15, offset scrolls smoothly to 6..=15
        terminal
            .draw(|frame| {
                render_queue_list_with_scroll(
                    frame,
                    frame.area(),
                    &queue,
                    15,
                    &scroll_offset,
                    true,
                    &theme,
                );
            })
            .unwrap();
        assert_eq!(scroll_offset.get(), 6);

        let buf = terminal.backend().buffer();
        let row_0: String = (0..33).map(|x| buf[(x, 0)].symbol()).collect();
        let row_9: String = (0..33).map(|x| buf[(x, 9)].symbol()).collect();
        assert!(row_0.contains("7. SONG 07"), "got: {row_0}");
        assert!(row_9.contains("16. SONG 16"), "got: {row_9}");

        let scrollbar_col: Vec<&str> = (0..10).map(|y| buf[(33, y)].symbol()).collect();
        assert!(
            scrollbar_col.contains(&"█") && scrollbar_col.contains(&"│"),
            "Overflowing queue must display scrollbar on right column: {scrollbar_col:?}"
        );

        // Moving up within visible window keeps scroll_offset steady (no jerky snap)
        terminal
            .draw(|frame| {
                render_queue_list_with_scroll(
                    frame,
                    frame.area(),
                    &queue,
                    12,
                    &scroll_offset,
                    true,
                    &theme,
                );
            })
            .unwrap();
        assert_eq!(scroll_offset.get(), 6);

        // When queue fits within viewport, no scrollbar is rendered
        let short_queue = &queue[..5];
        terminal
            .draw(|frame| {
                render_queue_list_with_scroll(
                    frame,
                    frame.area(),
                    short_queue,
                    0,
                    &scroll_offset,
                    true,
                    &theme,
                );
            })
            .unwrap();
        assert_eq!(scroll_offset.get(), 0);
        let short_buf = terminal.backend().buffer();
        let short_col: Vec<&str> = (0..10).map(|y| short_buf[(33, y)].symbol()).collect();
        assert!(!short_col.contains(&"█") && !short_col.contains(&"│"));
    }
}
