use std::sync::mpsc::Sender;

use super::state::{App, ListFocus, Mode};
use crate::music::{PlaylistResponse, SearchResponse};

pub fn handle_search_result(app: &mut App, response: SearchResponse) -> bool {
    if response.generation != app.search_generation {
        return false;
    }

    app.loading = false;
    app.cancel_pending_resolution();

    match response.result {
        Ok(tracks) => {
            let count = tracks.len();
            app.tracks = tracks;
            app.last_query = response.query;
            app.mode = Mode::Nav;
            app.list_focus = ListFocus::Search;

            if let Some(now) = app.current_track() {
                app.playing = app.tracks.iter().position(|t| t.same_identity(now));
            } else {
                app.playing = None;
            }

            app.selected = app.playing.unwrap_or(0);
            app.search_scroll_offset.set(0);

            app.set_status(if count == 0 {
                "NO RESULTS".into()
            } else {
                format!("{} RESULTS ({})", count, app.settings.provider.label())
            });
            true
        }
        Err(error) => {
            // Preserve the latest valid results when a newer search fails
            app.set_status(format!("SEARCH ERROR: {}", error));
            false
        }
    }
}

pub fn refetch_if_needed(app: &mut App, search_tx: &Sender<SearchResponse>) {
    let query = if !app.last_query.is_empty() {
        app.last_query.clone()
    } else {
        let draft = app.query.trim();
        if crate::music::detect_playlist_kind(draft).is_some() {
            return;
        }
        draft.to_string()
    };

    if !query.is_empty() {
        app.cancel_pending_resolution();
        app.loading = true;
        let provider = app.settings.provider;
        app.set_status(format!("REFETCHING ({})…", provider.label()));

        app.search_generation = app.search_generation.wrapping_add(1);
        crate::music::spawn_search(query, provider, app.search_generation, search_tx.clone());
    }
}

pub fn handle_playlist_result(app: &mut App, response: PlaylistResponse) -> bool {
    if response.generation != app.playlist_generation {
        return false;
    }

    app.loading = false;

    match response.result {
        Ok(playlist) => {
            let total = playlist.tracks.len();
            let title = playlist.title;
            let added = app.enqueue_playlist(playlist.tracks);
            app.query.clear();
            app.mode = Mode::Nav;
            app.list_focus = ListFocus::Queue;

            if added == 0 {
                app.set_status("ALL PLAYLIST TRACKS ALREADY IN QUEUE");
            } else if added < total {
                app.set_status(format!(
                    "QUEUED {added} TRACKS ({} ALREADY IN QUEUE)",
                    total - added
                ));
            } else if title.trim().is_empty() {
                app.set_status(format!("QUEUED {added} TRACKS"));
            } else {
                app.set_status(format!("QUEUED {added} FROM {}", title));
            }
            true
        }
        Err(error) => {
            app.set_status(format!("PLAYLIST ERROR: {error}"));
            false
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::music::{PlaylistImport, Track};

    fn sample_track(id: &str, title: &str) -> Track {
        Track::new(title, "Artist")
            .with_provider("spotify")
            .with_spotify_id(id)
    }

    #[test]
    fn test_handle_playlist_result_queues_tracks_focuses_queue_and_rejects_stale() {
        let mut app = App::new();
        app.mode = Mode::Type;
        app.query = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M".into();
        app.last_query = "previous search".into();
        app.tracks = vec![sample_track("search_1", "Search Song")];
        app.loading = true;
        app.playlist_generation = 2;

        // Stale response must be ignored without clearing loading or modifying queue
        let stale = PlaylistResponse {
            generation: 1,
            url: "https://open.spotify.com/playlist/old".into(),
            result: Ok(PlaylistImport {
                title: "Old".into(),
                tracks: vec![sample_track("old_1", "Old Song")],
            }),
        };
        assert!(!handle_playlist_result(&mut app, stale));
        assert!(app.loading);
        assert!(app.queue.is_empty());

        let fresh = PlaylistResponse {
            generation: 2,
            url: app.query.clone(),
            result: Ok(PlaylistImport {
                title: "Chill Mix".into(),
                tracks: vec![
                    sample_track("p1", "Track One"),
                    sample_track("p2", "Track Two"),
                    sample_track("p1", "Track One"),
                ],
            }),
        };
        assert!(handle_playlist_result(&mut app, fresh));
        assert!(!app.loading);
        assert!(app.query.is_empty());
        assert_eq!(app.last_query, "previous search");
        assert_eq!(app.tracks.len(), 1);
        assert_eq!(app.mode, Mode::Nav);
        assert_eq!(app.list_focus, ListFocus::Queue);
        assert_eq!(app.queue_selected, 0);
        assert_eq!(app.queue.len(), 2);
        assert_eq!(app.queue[0].track.title, "Track One");
        assert_eq!(app.queue[1].track.title, "Track Two");
        assert!(app.status.contains("QUEUED 2"));

        // Verify reorder and removal remain intact
        assert!(app.move_selected_queue_item(1));
        assert_eq!(app.queue[0].track.title, "Track Two");
        assert_eq!(app.queue[1].track.title, "Track One");
        assert!(app.remove_queue_item(1).is_some());
        assert_eq!(app.queue.len(), 1);
    }

    #[test]
    fn test_handle_playlist_result_shuffles_when_shuffle_enabled() {
        let mut app = App::new();
        app.shuffle = true;
        app.playlist_generation = 1;
        app.loading = true;

        let tracks = (0..12)
            .map(|i| sample_track(&format!("sp_{i}"), &format!("Song {i}")))
            .collect();
        let resp = PlaylistResponse {
            generation: 1,
            url: "https://www.youtube.com/playlist?list=PL123".into(),
            result: Ok(PlaylistImport {
                title: "Big List".into(),
                tracks,
            }),
        };

        assert!(handle_playlist_result(&mut app, resp));
        assert_eq!(app.queue.len(), 12);
        assert_eq!(app.list_focus, ListFocus::Queue);
    }

    #[test]
    fn test_handle_search_result_restores_search_focus_after_playlist_import() {
        let mut app = App::new();
        app.list_focus = ListFocus::Queue;
        app.loading = true;
        app.search_generation = 1;

        let resp = SearchResponse {
            generation: 1,
            query: "song query".into(),
            result: Ok(vec![sample_track("s1", "Found Song")]),
        };

        assert!(handle_search_result(&mut app, resp));
        assert!(!app.loading);
        assert_eq!(app.list_focus, ListFocus::Search);
        assert_eq!(app.tracks.len(), 1);
    }

    #[test]
    fn test_refetch_if_needed_skips_unsubmitted_playlist_url() {
        let mut app = App::new();
        let (search_tx, search_rx) = std::sync::mpsc::channel();
        app.query = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M".into();

        refetch_if_needed(&mut app, &search_tx);
        assert!(!app.loading);
        assert!(search_rx.try_recv().is_err());
    }

    #[test]
    fn test_handle_search_result_accepts_50_tracks_resets_scroll_and_rejects_stale() {
        let mut app = App::new();
        app.loading = true;
        app.search_generation = 3;
        app.search_scroll_offset.set(17);
        app.tracks = vec![sample_track("old", "Old Track")];

        let stale = SearchResponse {
            generation: 2,
            query: "old query".into(),
            result: Ok(vec![sample_track("stale", "Stale Track")]),
        };
        assert!(!handle_search_result(&mut app, stale));
        assert!(app.loading);
        assert_eq!(app.search_scroll_offset.get(), 17);
        assert_eq!(app.tracks[0].title, "Old Track");

        let fifty_tracks: Vec<Track> = (0..50)
            .map(|i| sample_track(&format!("id_{i}"), &format!("Track {i}")))
            .collect();
        let fresh = SearchResponse {
            generation: 3,
            query: "fifty query".into(),
            result: Ok(fifty_tracks),
        };
        assert!(handle_search_result(&mut app, fresh));
        assert!(!app.loading);
        assert_eq!(app.tracks.len(), 50);
        assert_eq!(app.selected, 0);
        assert_eq!(app.search_scroll_offset.get(), 0);
        assert_eq!(
            app.status,
            format!("50 RESULTS ({})", app.settings.provider.label())
        );
    }
}
