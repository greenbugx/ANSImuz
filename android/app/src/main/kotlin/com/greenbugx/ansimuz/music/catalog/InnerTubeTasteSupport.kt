package com.greenbugx.ansimuz.music.catalog

import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistItem
import com.metrolist.innertubex.pages.BrowseLink
import com.metrolist.innertubex.pages.BrowsePage
import com.metrolist.innertubex.pages.PlaylistItem
import com.metrolist.innertubex.pages.SongItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure normalization and JSON serialization helpers for the anonymous YouTube
 * Music taste picker and category browse endpoints.
 */
internal object InnerTubeTasteSupport {
    private const val MAX_BROWSE_TOKEN_LENGTH = 512
    private const val ASCII_CONTROL_END = 0x20
    private const val ASCII_DEL = 0x7F
    private const val SLUG_MAX_LENGTH = 48
    private const val PARAMS_KEY_MAX_LENGTH = 64
    private const val MIN_MOOD_KEYWORD_SUBSTRING = 4

    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val MOOD_KEYWORDS =
        listOf(
            "chill",
            "focus",
            "energy",
            "feel good",
            "feel-good",
            "romance",
            "romantic",
            "sad",
            "party",
            "sleep",
            "workout",
            "commute",
            "wellness",
            "travel",
            "uplifting",
            "relax",
            "happy",
            "mood",
            "meditation",
            "study",
            "summer",
            "winter",
            "morning",
            "night",
        )

    data class TasteArtistJson(
        val id: String,
        val displayName: String,
        val channelId: String,
        val artworkUrl: String?,
    )

    fun collectBrowseLinks(
        page: BrowsePage,
        out: MutableList<Pair<String, BrowseLink>>,
    ) {
        for (chip in page.chips) {
            out.add("" to chip)
        }
        for (section in page.sections) {
            val sectionTitle = section.title?.trim().orEmpty()
            for (item in section.items) {
                if (item is BrowseLink) out.add(sectionTitle to item)
            }
            section.more?.let { out.add(sectionTitle to it) }
        }
    }

    fun buildPickerCatalogEnvelope(links: List<Pair<String, BrowseLink>>): String {
        val genres = ArrayList<JSONObject>()
        val moods = ArrayList<JSONObject>()
        val seenIds = HashSet<String>()
        val seenNames = HashSet<String>()
        for ((sectionTitle, link) in links) {
            val title = link.title.trim()
            val categoryId = link.id.trim()
            val browseParams = link.params?.trim()?.takeIf { it.isNotEmpty() }
            val id = pickerCategoryId(categoryId, browseParams, title)
            val isMood = isMoodCategory(sectionTitle, title)
            val groupKey = (if (isMood) "m:" else "g:") + title.lowercase()
            val valid =
                title.isNotEmpty() &&
                    categoryId.isNotEmpty() &&
                    seenIds.add(id) &&
                    seenNames.add(groupKey)
            if (valid) {
                val json =
                    JSONObject().apply {
                        put("id", id)
                        put("displayName", title)
                        put("categoryId", categoryId)
                        browseParams?.let { put("browseParams", it) }
                    }
                if (isMood) moods.add(json) else genres.add(json)
            }
        }
        return JSONObject()
            .apply {
                put("ok", true)
                put("genres", JSONArray(genres))
                put("moods", JSONArray(moods))
                put("artists", JSONArray())
            }.toString()
    }

    fun extractArtistOptions(
        page: BrowsePage,
        toHttps: (String?) -> String?,
    ): List<TasteArtistJson> {
        val out = ArrayList<TasteArtistJson>()
        val seen = HashSet<String>()

        fun add(
            id: String?,
            name: String?,
            artworkUrl: String?,
        ) {
            val cleanId = id?.trim().orEmpty()
            val cleanName = name?.trim().orEmpty()
            if (cleanId.isNotEmpty() && cleanName.isNotEmpty() && seen.add(cleanId)) {
                out.add(TasteArtistJson(cleanId, cleanName, cleanId, toHttps(artworkUrl)))
            }
        }

        for (section in page.sections) {
            for (item in section.items) {
                when (item) {
                    is ArtistItem -> add(item.id, item.title, item.thumbnail)
                    is SongItem -> item.artists.forEach { add(it.id, it.name, item.thumbnail) }
                    is AlbumItem -> item.artists.forEach { add(it.id, it.name, item.thumbnail) }
                    is PlaylistItem -> item.author?.let { add(it.id, it.name, item.thumbnail) }
                    else -> Unit
                }
            }
        }
        return out
    }

    fun buildVerifiedTasteArtists(
        verifiedJson: List<JSONObject>,
        limit: Int,
        toHttps: (String?) -> String?,
    ): List<TasteArtistJson> =
        verifiedJson
            .mapNotNull { obj ->
                val id = obj.optString("artistId").trim().takeIf { it.isNotEmpty() }
                val name = obj.optString("name").trim().takeIf { it.isNotEmpty() }
                if (id == null || name == null) {
                    null
                } else {
                    TasteArtistJson(
                        id = id,
                        displayName = name,
                        channelId = id,
                        artworkUrl = toHttps(obj.optString("artworkUrl").trim()),
                    )
                }
            }.take(limit)

    fun artistsJson(artists: List<TasteArtistJson>): JSONArray =
        JSONArray().apply {
            for (artist in artists) {
                put(
                    JSONObject().apply {
                        put("id", artist.id)
                        put("displayName", artist.displayName)
                        put("channelId", artist.channelId)
                        artist.artworkUrl?.let { put("artworkUrl", it) }
                    },
                )
            }
        }

    fun isSafeBrowseToken(value: String): Boolean =
        value.isNotEmpty() &&
            value.length <= MAX_BROWSE_TOKEN_LENGTH &&
            value.none { it.code <= ASCII_CONTROL_END || it.code == ASCII_DEL || it in "/\\?#" }

    private fun pickerCategoryId(
        categoryId: String,
        browseParams: String?,
        title: String,
    ): String {
        val slug =
            title
                .lowercase()
                .replace(NON_ALNUM, "_")
                .trim('_')
                .take(SLUG_MAX_LENGTH)
                .ifEmpty { "category" }
        return buildString {
            append("picker:")
            append(categoryId)
            if (browseParams != null) {
                append(':')
                append(browseParams.take(PARAMS_KEY_MAX_LENGTH))
            }
            append(':')
            append(slug)
        }
    }

    private fun isMoodCategory(
        sectionTitle: String,
        linkTitle: String,
    ): Boolean {
        val section = sectionTitle.lowercase()
        if ("mood" in section) return true
        if ("genre" in section) return false
        val title = linkTitle.lowercase()
        return MOOD_KEYWORDS.any { keyword ->
            title == keyword || (keyword.length >= MIN_MOOD_KEYWORD_SUBSTRING && title.contains(keyword))
        }
    }
}
