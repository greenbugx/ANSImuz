package com.greenbugx.ansimuz.taste

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Narrow persistence boundary for the first-run taste setup flags and name. */
interface TastePreferencesStore {
    val preferences: Flow<TastePreferences>

    fun snapshot(): TastePreferences

    fun update(preferences: TastePreferences)
}

/**
 * Stores taste setup flags in the existing `ansimuz_ui_prefs` preferences file
 * without touching unrelated keys (theme, liked tracks, ...).
 */
class SharedPrefsTastePreferencesStore(
    context: Context,
    prefsName: String = PREFS_NAME,
) : TastePreferencesStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override val preferences: Flow<TastePreferences> =
        callbackFlow {
            trySend(snapshot())
            val listener =
                SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == null || key in PREF_KEYS) {
                        trySend(snapshot())
                    }
                }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.distinctUntilChanged()

    override fun snapshot(): TastePreferences =
        TastePreferences(
            userName =
                prefs
                    .getString(KEY_USER_NAME, TastePreferences.DEFAULT_USER_NAME)
                    .orEmpty()
                    .trim()
                    .ifEmpty { TastePreferences.DEFAULT_USER_NAME },
            setupCompleted = prefs.getBoolean(KEY_SETUP_COMPLETED, false),
            setupSkipped = prefs.getBoolean(KEY_SETUP_SKIPPED, false),
            inviteDismissed = prefs.getBoolean(KEY_INVITE_DISMISSED, false),
        )

    override fun update(preferences: TastePreferences) {
        prefs
            .edit()
            .putString(
                KEY_USER_NAME,
                preferences.userName.trim().ifEmpty { TastePreferences.DEFAULT_USER_NAME },
            ).putBoolean(KEY_SETUP_COMPLETED, preferences.setupCompleted)
            .putBoolean(KEY_SETUP_SKIPPED, preferences.setupSkipped)
            .putBoolean(KEY_INVITE_DISMISSED, preferences.inviteDismissed)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "ansimuz_ui_prefs"
        const val KEY_USER_NAME = "taste_user_name"
        const val KEY_SETUP_COMPLETED = "taste_setup_completed"
        const val KEY_SETUP_SKIPPED = "taste_setup_skipped"
        const val KEY_INVITE_DISMISSED = "taste_invite_dismissed"

        private val PREF_KEYS =
            setOf(
                KEY_USER_NAME,
                KEY_SETUP_COMPLETED,
                KEY_SETUP_SKIPPED,
                KEY_INVITE_DISMISSED,
            )
    }
}
