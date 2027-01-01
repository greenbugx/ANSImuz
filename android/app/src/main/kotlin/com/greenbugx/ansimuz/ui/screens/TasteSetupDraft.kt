package com.greenbugx.ansimuz.ui.screens

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.greenbugx.ansimuz.taste.TasteArtistOption
import com.greenbugx.ansimuz.taste.TasteGenreOption
import com.greenbugx.ansimuz.taste.TasteMoodOption
import com.greenbugx.ansimuz.taste.TastePreferences
import org.json.JSONArray
import org.json.JSONObject

internal data class TasteSetupDraft(
    val username: String = TastePreferences.DEFAULT_USER_NAME,
    val genres: List<TasteGenreOption> = emptyList(),
    val moods: List<TasteMoodOption> = emptyList(),
    val artists: List<TasteArtistOption> = emptyList(),
)

internal val TasteDraftSaver: Saver<TasteSetupDraft, Any> =
    listSaver(
        save = { draft ->
            listOf(
                draft.username,
                TasteDraftCodec.encodeGenres(draft.genres),
                TasteDraftCodec.encodeMoods(draft.moods),
                TasteDraftCodec.encodeArtists(draft.artists),
            )
        },
        restore = { saved ->
            TasteSetupDraft(
                username = saved.getOrNull(0).orEmpty(),
                genres = TasteDraftCodec.decodeGenres(saved.getOrNull(1)),
                moods = TasteDraftCodec.decodeMoods(saved.getOrNull(2)),
                artists = TasteDraftCodec.decodeArtists(saved.getOrNull(3)),
            )
        },
    )

private object TasteDraftCodec {
    fun encodeGenres(options: List<TasteGenreOption>): String =
        JSONArray()
            .apply {
                options.forEach { option ->
                    put(
                        JSONObject().apply {
                            put("id", option.id)
                            put("displayName", option.displayName)
                            put("categoryId", option.categoryId)
                            option.browseParams?.let { put("browseParams", it) }
                        },
                    )
                }
            }.toString()

    fun decodeGenres(raw: String?): List<TasteGenreOption> {
        val array = runCatching { JSONArray(raw.orEmpty()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::parseSavedGenre)
        }
    }

    private fun parseSavedGenre(obj: JSONObject): TasteGenreOption? {
        val id = obj.optString("id").trim()
        val categoryId = obj.optString("categoryId").trim()
        val name = obj.optString("displayName").trim()
        if (id.isEmpty() || categoryId.isEmpty() || name.isEmpty()) return null
        return TasteGenreOption(
            id = id,
            displayName = name,
            categoryId = categoryId,
            browseParams = obj.optString("browseParams").trim().takeIf { it.isNotEmpty() },
        )
    }

    fun encodeMoods(options: List<TasteMoodOption>): String =
        JSONArray()
            .apply {
                options.forEach { option ->
                    put(
                        JSONObject().apply {
                            put("id", option.id)
                            put("displayName", option.displayName)
                            put("categoryId", option.categoryId)
                            option.browseParams?.let { put("browseParams", it) }
                        },
                    )
                }
            }.toString()

    fun decodeMoods(raw: String?): List<TasteMoodOption> {
        val array = runCatching { JSONArray(raw.orEmpty()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::parseSavedMood)
        }
    }

    private fun parseSavedMood(obj: JSONObject): TasteMoodOption? {
        val id = obj.optString("id").trim()
        val categoryId = obj.optString("categoryId").trim()
        val name = obj.optString("displayName").trim()
        if (id.isEmpty() || categoryId.isEmpty() || name.isEmpty()) return null
        return TasteMoodOption(
            id = id,
            displayName = name,
            categoryId = categoryId,
            browseParams = obj.optString("browseParams").trim().takeIf { it.isNotEmpty() },
        )
    }

    fun encodeArtists(options: List<TasteArtistOption>): String =
        JSONArray()
            .apply {
                options.forEach { option ->
                    put(
                        JSONObject().apply {
                            put("id", option.id)
                            put("displayName", option.displayName)
                            option.channelId?.let { put("channelId", it) }
                            option.artworkUrl?.let { put("artworkUrl", it) }
                        },
                    )
                }
            }.toString()

    fun decodeArtists(raw: String?): List<TasteArtistOption> {
        val array = runCatching { JSONArray(raw.orEmpty()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::parseSavedArtist)
        }
    }

    private fun parseSavedArtist(obj: JSONObject): TasteArtistOption? {
        val id = obj.optString("id").trim()
        val name = obj.optString("displayName").trim()
        if (id.isEmpty() || name.isEmpty()) return null
        return TasteArtistOption(
            id = id,
            displayName = name,
            channelId = obj.optString("channelId").trim().takeIf { it.isNotEmpty() },
            artworkUrl =
                obj
                    .optString("artworkUrl")
                    .trim()
                    .takeIf { it.startsWith("https://", ignoreCase = true) },
        )
    }
}
