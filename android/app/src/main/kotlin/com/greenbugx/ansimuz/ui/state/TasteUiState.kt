package com.greenbugx.ansimuz.ui.state

import androidx.compose.runtime.Immutable
import com.greenbugx.ansimuz.taste.ArtistSearchState
import com.greenbugx.ansimuz.taste.TasteArtistOption
import com.greenbugx.ansimuz.taste.TastePickerCatalog
import com.greenbugx.ansimuz.taste.TastePreferences
import com.greenbugx.ansimuz.taste.TasteSelection

/** Persisted taste setup/profile state observed by Home and Settings. */
@Immutable
data class TasteUiState(
    val preferencesLoaded: Boolean = false,
    val historyLoaded: Boolean = false,
    val preferences: TastePreferences = TastePreferences(),
    val selection: TasteSelection = TasteSelection(),
    val selectionLoaded: Boolean = false,
    val hasListeningHistory: Boolean = false,
    val isSaving: Boolean = false,
    val saveError: String? = null,
) {
    /**
     * First-start users without listening history and without a completed or
     * skipped setup are gated into the flow before Home.
     */
    val shouldForceSetup: Boolean
        get() =
            preferencesLoaded &&
                historyLoaded &&
                !preferences.setupCompleted &&
                !preferences.setupSkipped &&
                !hasListeningHistory

    /** Existing users can dismiss the Home invitation card. */
    val showHomeInvite: Boolean
        get() =
            preferencesLoaded &&
                historyLoaded &&
                !preferences.setupCompleted &&
                !preferences.inviteDismissed
}

/** Picker catalog, artist suggestions, and debounced search UI state. */
@Immutable
data class TastePickerUiState(
    val isLoadingCatalog: Boolean = false,
    val catalogLoaded: Boolean = false,
    val catalog: TastePickerCatalog = TastePickerCatalog(),
    val isLoadingArtists: Boolean = false,
    val artistSuggestions: List<TasteArtistOption> = emptyList(),
    val artistSearchState: ArtistSearchState = ArtistSearchState.Idle,
    val searchQuery: String = "",
)
