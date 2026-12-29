package com.greenbugx.ansimuz.music

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Concrete audio extraction quality passed to stream extraction.
 * User-selected [AudioQualityPreference.AUTO] must always be resolved into
 * [HIGH] or [LOW] before calling [com.greenbugx.ansimuz.music.stream.AudioStreamResolver].
 */
enum class EffectiveAudioQuality {
    HIGH,
    LOW,
}

/**
 * User-facing persisted stream quality preference in Settings.
 */
enum class AudioQualityPreference(
    val label: String,
) {
    AUTO("AUTO"),
    HIGH("HIGH"),
    LOW("LOW"),
    ;

    fun resolveEffectiveQuality(isMetered: Boolean): EffectiveAudioQuality =
        when (this) {
            AUTO -> if (isMetered) EffectiveAudioQuality.LOW else EffectiveAudioQuality.HIGH
            HIGH -> EffectiveAudioQuality.HIGH
            LOW -> EffectiveAudioQuality.LOW
        }

    companion object {
        fun fromStorageValue(raw: String?): AudioQualityPreference {
            val normalized = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return AUTO
            return entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) } ?: AUTO
        }
    }
}

/**
 * Single authoritative application-level source of truth for the saved
 * [AudioQualityPreference]. Shared by Settings UI/ViewModel and the music backend.
 */
interface AudioQualityPreferenceStore {
    val currentPreference: StateFlow<AudioQualityPreference>

    fun getPreference(): AudioQualityPreference = currentPreference.value

    fun setPreference(preference: AudioQualityPreference)
}

/**
 * [AudioQualityPreferenceStore] backed by the existing `ansimuz_ui_prefs`
 * [SharedPreferences] file under [KEY_AUDIO_QUALITY_PREFERENCE].
 */
class SharedPrefsAudioQualityPreferenceStore(
    private val prefs: SharedPreferences,
) : AudioQualityPreferenceStore {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val preferenceFlow =
        MutableStateFlow(
            AudioQualityPreference.fromStorageValue(
                prefs.getString(KEY_AUDIO_QUALITY_PREFERENCE, null),
            ),
        )

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
            if (key == KEY_AUDIO_QUALITY_PREFERENCE) {
                preferenceFlow.value =
                    AudioQualityPreference.fromStorageValue(
                        sharedPreferences.getString(KEY_AUDIO_QUALITY_PREFERENCE, null),
                    )
            }
        }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    override val currentPreference: StateFlow<AudioQualityPreference> = preferenceFlow.asStateFlow()

    override fun getPreference(): AudioQualityPreference = preferenceFlow.value

    override fun setPreference(preference: AudioQualityPreference) {
        preferenceFlow.value = preference
        prefs.edit().putString(KEY_AUDIO_QUALITY_PREFERENCE, preference.name).apply()
    }

    companion object {
        const val PREFS_NAME = "ansimuz_ui_prefs"
        const val KEY_AUDIO_QUALITY_PREFERENCE = "audio_quality_preference"
    }
}
