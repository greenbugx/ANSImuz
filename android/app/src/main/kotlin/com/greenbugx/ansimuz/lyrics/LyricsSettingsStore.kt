package com.greenbugx.ansimuz.lyrics

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persisted configuration for lyrics provider ordering, visibility/enabled flags,
 * and sync-preference behavior so a future Settings screen can attach directly.
 */
interface LyricsSettingsStore {
    val providerConfigs: StateFlow<List<LyricsProviderConfig>>
    val syncPreference: StateFlow<SyncPreference>

    fun getProviderConfigs(): List<LyricsProviderConfig>

    fun updateProviderConfigs(configs: List<LyricsProviderConfig>)

    fun setProviderHidden(
        provider: LyricsProviderId,
        hidden: Boolean,
    )

    fun setProviderEnabled(
        provider: LyricsProviderId,
        enabled: Boolean,
    )

    fun moveProvider(
        provider: LyricsProviderId,
        toPosition: Int,
    )

    fun getSyncPreference(): SyncPreference

    fun setSyncPreference(preference: SyncPreference)

    fun resetDefaults()

    companion object {
        fun defaultProviderConfigs(): List<LyricsProviderConfig> =
            LyricsProviderId.entries.mapIndexed { index, id ->
                LyricsProviderConfig(
                    provider = id,
                    hidden = id.defaultHidden,
                    enabled = true,
                    position = index,
                )
            }

        internal fun normalizeConfigs(raw: List<LyricsProviderConfig>): List<LyricsProviderConfig> {
            val byId = LinkedHashMap<LyricsProviderId, LyricsProviderConfig>()
            for (cfg in raw.sortedBy { it.position }) {
                byId.putIfAbsent(cfg.provider, cfg)
            }
            for (id in LyricsProviderId.entries) {
                if (!byId.containsKey(id)) {
                    byId[id] =
                        LyricsProviderConfig(
                            provider = id,
                            hidden = id.defaultHidden,
                            enabled = true,
                            position = id.ordinal + 1000,
                        )
                }
            }
            return byId.values
                .sortedBy { it.position }
                .mapIndexed { index, cfg -> cfg.copy(position = index) }
        }
    }
}

internal class InMemoryLyricsSettingsStore(
    initialConfigs: List<LyricsProviderConfig> = LyricsSettingsStore.defaultProviderConfigs(),
    initialSyncPreference: SyncPreference = SyncPreference.PREFER_BEST_SYNC,
) : LyricsSettingsStore {
    private val _providerConfigs = MutableStateFlow(LyricsSettingsStore.normalizeConfigs(initialConfigs))
    override val providerConfigs: StateFlow<List<LyricsProviderConfig>> = _providerConfigs.asStateFlow()

    private val _syncPreference = MutableStateFlow(initialSyncPreference)
    override val syncPreference: StateFlow<SyncPreference> = _syncPreference.asStateFlow()

    override fun getProviderConfigs(): List<LyricsProviderConfig> = _providerConfigs.value

    override fun updateProviderConfigs(configs: List<LyricsProviderConfig>) {
        _providerConfigs.value = LyricsSettingsStore.normalizeConfigs(configs)
    }

    override fun setProviderHidden(
        provider: LyricsProviderId,
        hidden: Boolean,
    ) {
        updateProviderConfigs(
            _providerConfigs.value.map { cfg ->
                if (cfg.provider == provider) cfg.copy(hidden = hidden) else cfg
            },
        )
    }

    override fun setProviderEnabled(
        provider: LyricsProviderId,
        enabled: Boolean,
    ) {
        updateProviderConfigs(
            _providerConfigs.value.map { cfg ->
                if (cfg.provider == provider) cfg.copy(enabled = enabled) else cfg
            },
        )
    }

    override fun moveProvider(
        provider: LyricsProviderId,
        toPosition: Int,
    ) {
        val current = _providerConfigs.value.toMutableList()
        val fromIdx = current.indexOfFirst { it.provider == provider }
        if (fromIdx < 0) return
        val item = current.removeAt(fromIdx)
        val clamped = toPosition.coerceIn(0, current.size)
        current.add(clamped, item)
        _providerConfigs.value = current.mapIndexed { idx, cfg -> cfg.copy(position = idx) }
    }

    override fun getSyncPreference(): SyncPreference = _syncPreference.value

    override fun setSyncPreference(preference: SyncPreference) {
        _syncPreference.value = preference
    }

    override fun resetDefaults() {
        _providerConfigs.value = LyricsSettingsStore.defaultProviderConfigs()
        _syncPreference.value = SyncPreference.PREFER_BEST_SYNC
    }
}

internal class SharedPreferencesLyricsSettingsStore(
    context: Context,
) : LyricsSettingsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _providerConfigs = MutableStateFlow(loadProviderConfigs())
    override val providerConfigs: StateFlow<List<LyricsProviderConfig>> = _providerConfigs.asStateFlow()

    private val _syncPreference = MutableStateFlow(loadSyncPreference())
    override val syncPreference: StateFlow<SyncPreference> = _syncPreference.asStateFlow()

    override fun getProviderConfigs(): List<LyricsProviderConfig> = _providerConfigs.value

    override fun updateProviderConfigs(configs: List<LyricsProviderConfig>) {
        val normalized = LyricsSettingsStore.normalizeConfigs(configs)
        _providerConfigs.value = normalized
        saveProviderConfigs(normalized)
    }

    override fun setProviderHidden(
        provider: LyricsProviderId,
        hidden: Boolean,
    ) {
        updateProviderConfigs(
            _providerConfigs.value.map { cfg ->
                if (cfg.provider == provider) cfg.copy(hidden = hidden) else cfg
            },
        )
    }

    override fun setProviderEnabled(
        provider: LyricsProviderId,
        enabled: Boolean,
    ) {
        updateProviderConfigs(
            _providerConfigs.value.map { cfg ->
                if (cfg.provider == provider) cfg.copy(enabled = enabled) else cfg
            },
        )
    }

    override fun moveProvider(
        provider: LyricsProviderId,
        toPosition: Int,
    ) {
        val current = _providerConfigs.value.toMutableList()
        val fromIdx = current.indexOfFirst { it.provider == provider }
        if (fromIdx < 0) return
        val item = current.removeAt(fromIdx)
        val clamped = toPosition.coerceIn(0, current.size)
        current.add(clamped, item)
        updateProviderConfigs(current.mapIndexed { idx, cfg -> cfg.copy(position = idx) })
    }

    override fun getSyncPreference(): SyncPreference = _syncPreference.value

    override fun setSyncPreference(preference: SyncPreference) {
        _syncPreference.value = preference
        prefs.edit().putString(KEY_SYNC_PREF, preference.name).apply()
    }

    override fun resetDefaults() {
        val defaults = LyricsSettingsStore.defaultProviderConfigs()
        _providerConfigs.value = defaults
        _syncPreference.value = SyncPreference.PREFER_BEST_SYNC
        prefs.edit().clear().apply()
    }

    private fun loadProviderConfigs(): List<LyricsProviderConfig> {
        val raw = prefs.getString(KEY_PROVIDERS, null) ?: return LyricsSettingsStore.defaultProviderConfigs()
        return runCatching {
            val arr = JSONArray(raw)
            val parsed =
                buildList<LyricsProviderConfig>(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = LyricsProviderId.fromId(obj.optString("id", "")) ?: continue
                        add(
                            LyricsProviderConfig(
                                provider = id,
                                hidden = obj.optBoolean("hidden", id.defaultHidden),
                                enabled = obj.optBoolean("enabled", true),
                                position = obj.optInt("position", i),
                            ),
                        )
                    }
                }
            LyricsSettingsStore.normalizeConfigs(parsed)
        }.getOrElse {
            LyricsSettingsStore.defaultProviderConfigs()
        }
    }

    private fun saveProviderConfigs(configs: List<LyricsProviderConfig>) {
        val arr = JSONArray()
        for (cfg in configs) {
            arr.put(
                JSONObject().apply {
                    put("id", cfg.provider.id)
                    put("hidden", cfg.hidden)
                    put("enabled", cfg.enabled)
                    put("position", cfg.position)
                },
            )
        }
        prefs.edit().putString(KEY_PROVIDERS, arr.toString()).apply()
    }

    private fun loadSyncPreference(): SyncPreference {
        val raw = prefs.getString(KEY_SYNC_PREF, null) ?: return SyncPreference.PREFER_BEST_SYNC
        return runCatching { SyncPreference.valueOf(raw) }.getOrDefault(SyncPreference.PREFER_BEST_SYNC)
    }

    companion object {
        private const val PREFS_NAME = "ansimuz_lyrics_settings"
        private const val KEY_PROVIDERS = "provider_configs_json"
        private const val KEY_SYNC_PREF = "sync_preference"
    }
}
