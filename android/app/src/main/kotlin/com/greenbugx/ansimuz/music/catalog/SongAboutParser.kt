package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.music.MusicCatalogTrack
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormatSymbols
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Pure parser and formatter for on-demand Song "About" metadata and in-memory
 * album listening totals.
 */
internal object SongAboutParser {
    data class WatchMetadata(
        val album: String? = null,
        val releaseDate: String? = null,
        val plays: String? = null,
        val likes: String? = null,
        val performedBy: String? = null,
        val writtenBy: String? = null,
        val producedBy: String? = null,
    )

    data class SongCredits(
        val performedBy: String? = null,
        val writtenBy: String? = null,
        val producedBy: String? = null,
    ) {
        val isEmpty: Boolean
            get() = performedBy.isNullOrBlank() && writtenBy.isNullOrBlank() && producedBy.isNullOrBlank()
    }

    data class NextTrackInfo(
        val albumTitle: String? = null,
        val releaseYear: String? = null,
        val plays: String? = null,
        val likes: String? = null,
    )

    private const val COUNT_UNIT_PATTERN =
        "(?:[KMBT]|thousand|million|billion|trillion|lakh|lakhs|crore|crores)"
    private val COMPACT_NUMBER_REGEX =
        Regex(
            "^\\s*([\\d,]+(?:\\.\\d+)?)\\s*($COUNT_UNIT_PATTERN)?\\s*(?:plays?|views?|likes?)?\\s*$",
            RegexOption.IGNORE_CASE,
        )
    private val PLAY_OR_VIEW_COUNT_REGEX =
        Regex(
            "^\\s*[\\d.,]+(?:\\s*$COUNT_UNIT_PATTERN)?\\s+(?:plays?|views?)\\s*$",
            RegexOption.IGNORE_CASE,
        )
    private val NEXT_VIEWS_REGEX =
        Regex(
            "^\\s*[\\d.,]+(?:\\s*$COUNT_UNIT_PATTERN)?\\s+(?:views?|plays?)\\s*$",
            RegexOption.IGNORE_CASE,
        )
    private val NEXT_LIKES_REGEX =
        Regex(
            "^\\s*[\\d.,]+(?:\\s*$COUNT_UNIT_PATTERN)?\\s+likes?\\s*$",
            RegexOption.IGNORE_CASE,
        )
    private val WATCH_VIDEO_ID_PARAM_REGEX = Regex("[?&]v=([A-Za-z0-9_-]{11})")
    private val SHORT_VIDEO_ID_URL_REGEX = Regex("youtu\\.be/([A-Za-z0-9_-]{11})")
    private val RAW_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val RELEASED_ON_ISO_REGEX =
        Regex(
            "Released on:\\s*(\\d{4}-\\d{2}-\\d{2})",
            RegexOption.IGNORE_CASE,
        )
    private val RELEASED_ON_TEXT_REGEX =
        Regex(
            "Released on:\\s*([A-Za-z]{3,9}\\s+\\d{1,2},\\s+\\d{4})",
            RegexOption.IGNORE_CASE,
        )
    private val YEAR_REGEX = Regex("^(?:19|20)\\d{2}$")
    private val LETTER_COUNT_UNITS = setOf("K", "M", "B", "T")

    fun extractYouTubeVideoId(urlOrId: String?): String? {
        val raw = urlOrId?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (RAW_VIDEO_ID_REGEX.matches(raw)) return raw
        return WATCH_VIDEO_ID_PARAM_REGEX.find(raw)?.groupValues?.get(1)
            ?: SHORT_VIDEO_ID_URL_REGEX.find(raw)?.groupValues?.get(1)
    }

    /** True when an artist slot contains a localized play/view-count label. */
    fun isPlayOrViewCountText(raw: String?): Boolean {
        val text = normalizeCountText(raw) ?: return false
        return PLAY_OR_VIEW_COUNT_REGEX.matches(text)
    }

    /**
     * Normalizes a raw play/view count like `"1234567"`, `"12M plays"`, or
     * localized `"4.9 crore plays"` / `"7.2 lakh plays"` into compact display
     * form (e.g. `"1.2M"`, `"12M"`, `"49M"`, `"720K"`).
     */
    fun normalizePlayCount(raw: String?): String? {
        val text = normalizeCountText(raw) ?: return null
        val match = COMPACT_NUMBER_REGEX.matchEntire(text) ?: return null
        val numPart = match.groupValues[1].replace(",", "")
        val rawUnit = match.groupValues[2]
        if (rawUnit.isNotEmpty()) {
            val number = numPart.toDoubleOrNull() ?: return null
            if (number < 0.0) return null
            val letterSuffix = rawUnit.uppercase(Locale.US)
            if (letterSuffix in LETTER_COUNT_UNITS) return "$numPart$letterSuffix"
            return formatCompactCount((number * countUnitMultiplier(rawUnit)).roundToLong())
        }
        val plain = numPart.toLongOrNull() ?: return null
        if (plain < 0L) return null
        return formatCompactCount(plain)
    }

    fun formatCompactCount(n: Long): String {
        if (n < 0L) return "0"
        val (unit, suffix) =
            when {
                n >= 1_000_000_000_000L -> 1_000_000_000_000L to "T"
                n >= 1_000_000_000L -> 1_000_000_000L to "B"
                n >= 1_000_000L -> 1_000_000L to "M"
                n >= 1_000L -> 1_000L to "K"
                else -> return n.toString()
            }
        val whole = n / unit
        if (whole >= 10L) return "$whole$suffix"
        val tenth = (n % unit) * 10L / unit
        val separator = DecimalFormatSymbols.getInstance().decimalSeparator
        return if (tenth == 0L) "$whole$suffix" else "$whole$separator$tenth$suffix"
    }

    fun parseCompactCountValue(raw: String?): Double? {
        val text = normalizeCountText(raw) ?: return null
        val match = COMPACT_NUMBER_REGEX.matchEntire(text) ?: return null
        val base = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        if (base < 0.0) return null
        return base * countUnitMultiplier(match.groupValues[2])
    }

    private fun normalizeCountText(raw: String?): String? =
        raw
            ?.replace('\u00A0', ' ')
            ?.replace('\u202F', ' ')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun countUnitMultiplier(rawUnit: String): Double =
        when (rawUnit.lowercase(Locale.US)) {
            "k", "thousand" -> 1_000.0
            "lakh", "lakhs" -> 100_000.0
            "m", "million" -> 1_000_000.0
            "crore", "crores" -> 10_000_000.0
            "b", "billion" -> 1_000_000_000.0
            "t", "trillion" -> 1_000_000_000_000.0
            else -> 1.0
        }

    /**
     * Sums per-track play counts already loaded in [tracks] using O(N) in-memory
     * arithmetic (zero network calls). Returns `null` if no track has a count.
     */
    fun sumAlbumListening(tracks: List<MusicCatalogTrack>): String? {
        var total = 0.0
        var count = 0
        for (track in tracks) {
            val value = parseCompactCountValue(track.playCount) ?: continue
            total += value
            count++
        }
        if (count == 0) return null
        return formatCompactCount(total.roundToLong())
    }

    fun parseWatchHtml(
        html: String,
        videoId: String,
    ): WatchMetadata? {
        val player =
            extractAssignedJson(html, "ytInitialPlayerResponse", requiredKey = "videoDetails")
                ?: return null
        val details = player.optJSONObject("videoDetails") ?: return null
        if (details.optString("videoId") != videoId) return null

        val rawViews = details.optString("viewCount").takeIf { it.isNotBlank() }
        val plays = normalizePlayCount(rawViews)
        val descReleaseDate = parseReleaseDate(details.optString("shortDescription"))

        val initialData = extractAssignedJson(html, "ytInitialData", requiredKey = "contents")
        val likes = extractLikes(initialData)
        val descSection = extractDescriptionMusicSection(initialData)

        return WatchMetadata(
            album = descSection.album,
            releaseDate = descReleaseDate ?: descSection.releaseDate,
            plays = plays,
            likes = likes,
            performedBy = descSection.credits.performedBy,
            writtenBy = descSection.credits.writtenBy,
            producedBy = descSection.credits.producedBy,
        )
    }

    fun parseCreditsJson(jsonText: String): SongCredits {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return SongCredits()
        val collected = LinkedHashMap<String, LinkedHashSet<String>>()

        // MPTC* credits browse response uses dismissableDialogContentSectionRenderer.
        for (section in findObjectsNamed(root, "dismissableDialogContentSectionRenderer")) {
            val role = runsText(section.opt("title")).trim()
            val names = splitCreditNames(runsText(section.opt("subtitle")))
            addCredit(collected, role, names)
        }

        if (collected.isEmpty()) {
            for (item in findObjectsNamed(root, "musicResponsiveListItemRenderer")) {
                val flex = item.optJSONArray("flexColumns") ?: continue
                if (flex.length() == 0) continue
                val role = rendererFlexText(flex.opt(0)).trim()
                val names =
                    buildList {
                        if (flex.length() > 1) {
                            for (i in 1 until flex.length()) {
                                addAll(splitCreditNames(rendererFlexText(flex.opt(i))))
                            }
                        } else {
                            addAll(splitCreditNames(runsText(item.opt("subtitle"))))
                        }
                    }
                addCredit(collected, role, names)
            }
        }

        if (collected.isEmpty()) {
            val shelves =
                findObjectsNamed(root, "musicShelfRenderer") +
                    findObjectsNamed(root, "musicCarouselShelfRenderer")
            for (shelf in shelves) {
                val role = runsText(shelf.opt("header")).trim()
                val contents = shelf.optJSONArray("contents") ?: continue
                val names =
                    buildList {
                        for (i in 0 until contents.length()) {
                            addAll(splitCreditNames(runsText(contents.opt(i))))
                        }
                    }
                addCredit(collected, role, names)
            }
        }

        return mapCollectedCredits(collected)
    }

    fun findCreditsBrowseEndpoint(
        jsonText: String,
        videoId: String,
    ): Pair<String, String?>? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val allRows = findObjectsNamed(root, "playlistPanelVideoRenderer").toList()
        val matchingRows = allRows.filter { it.optString("videoId") == videoId }.ifEmpty { allRows }
        val scopes = matchingRows + listOf(root)

        for (scope in scopes) {
            val navItems = findObjectsNamed(scope, "menuNavigationItemRenderer").toList()
            for (nav in navItems) {
                val browse =
                    nav.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                        ?: continue
                if (isCreditsBrowseEndpoint(browse)) {
                    val browseId = browse.optString("browseId").takeIf { it.isNotBlank() } ?: continue
                    val params = browse.optString("params").takeIf { it.isNotBlank() }
                    return browseId to params
                }
            }
            for (nav in navItems) {
                val browse =
                    nav.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                        ?: continue
                if (runsText(nav).contains("credit", ignoreCase = true)) {
                    val browseId = browse.optString("browseId").takeIf { it.isNotBlank() } ?: continue
                    val params = browse.optString("params").takeIf { it.isNotBlank() }
                    return browseId to params
                }
            }
        }

        for (browse in findObjectsNamed(root, "browseEndpoint")) {
            if (isCreditsBrowseEndpoint(browse)) {
                val browseId = browse.optString("browseId").takeIf { it.isNotBlank() } ?: continue
                val params = browse.optString("params").takeIf { it.isNotBlank() }
                return browseId to params
            }
        }
        return null
    }

    fun extractFromNextJson(
        jsonText: String,
        videoId: String,
    ): NextTrackInfo {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return NextTrackInfo()
        val rows = findObjectsNamed(root, "playlistPanelVideoRenderer").toList()
        val row =
            rows.firstOrNull { it.optString("videoId") == videoId } ?: rows.firstOrNull()
                ?: return NextTrackInfo()
        val runs = row.optJSONObject("longBylineText")?.optJSONArray("runs") ?: return NextTrackInfo()
        var albumTitle: String? = null
        var releaseYear: String? = null
        var plays: String? = null
        var likes: String? = null
        for (i in 0 until runs.length()) {
            val run = runs.optJSONObject(i) ?: continue
            val text = run.optString("text").trim()
            if (text.isEmpty()) continue
            val browse = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
            val pageType =
                browse
                    ?.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType")
                    .orEmpty()
            val browseId = browse?.optString("browseId").orEmpty()
            if (albumTitle == null && ("ALBUM" in pageType || browseId.startsWith("MPREb_"))) {
                albumTitle = text
            } else if (releaseYear == null && YEAR_REGEX.matches(text)) {
                releaseYear = text
            } else if (plays == null && NEXT_VIEWS_REGEX.matches(text)) {
                plays = normalizePlayCount(text)
            } else if (likes == null && NEXT_LIKES_REGEX.matches(text)) {
                likes = normalizePlayCount(text)
            }
        }
        return NextTrackInfo(
            albumTitle = albumTitle,
            releaseYear = releaseYear,
            plays = plays,
            likes = likes,
        )
    }

    private fun isCreditsBrowseEndpoint(browse: JSONObject): Boolean {
        val id = browse.optString("browseId")
        val pageType =
            browse
                .optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType")
                .orEmpty()
        return id.startsWith("MPTC") || "CREDIT" in pageType
    }

    private fun extractLikes(initialData: JSONObject?): String? {
        if (initialData == null) return null
        val scopes =
            listOfNotNull(
                findObjectsNamed(initialData, "videoPrimaryInfoRenderer").firstOrNull(),
                findObjectsNamed(initialData, "segmentedLikeDislikeButtonViewModel").firstOrNull(),
            )
        for (scope in scopes) {
            val likeVm = findObjectsNamed(scope, "likeButtonViewModel").firstOrNull()
            val segmentedTitle =
                likeVm
                    ?.let { findObjectsNamed(it, "buttonViewModel").firstOrNull() }
                    ?.optString("title")
                    ?.takeIf { it.any(Char::isDigit) }
            if (segmentedTitle != null) return normalizeLikeText(segmentedTitle)

            val toggleText =
                findObjectsNamed(scope, "toggleButtonRenderer")
                    .firstOrNull { it.optJSONObject("defaultIcon")?.optString("iconType") == "LIKE" }
                    ?.let { runsText(it.opt("defaultText")) }
                    ?.takeIf { it.any(Char::isDigit) }
            if (toggleText != null) return normalizeLikeText(toggleText)
        }
        return null
    }

    private fun normalizeLikeText(raw: String): String {
        val trimmed = raw.trim()
        return normalizePlayCount(trimmed) ?: trimmed
    }

    private data class DescriptionMusicSection(
        val album: String? = null,
        val releaseDate: String? = null,
        val credits: SongCredits = SongCredits(),
    )

    private fun extractDescriptionMusicSection(initialData: JSONObject?): DescriptionMusicSection {
        if (initialData == null) return DescriptionMusicSection()
        val sections = findObjectsNamed(initialData, "videoDescriptionMusicSectionRenderer").toList()
        if (sections.isEmpty()) return DescriptionMusicSection()
        val collected = LinkedHashMap<String, LinkedHashSet<String>>()
        var album: String? = null
        var releaseDate: String? = null
        for (section in sections) {
            val rows =
                findObjectsNamed(section, "infoRowRenderer").toList() +
                    findObjectsNamed(section, "metadataRowRenderer").toList() +
                    findObjectsNamed(section, "premiumMetadataRowRenderer").toList()
            for (row in rows) {
                val role = runsText(row.opt("title")).trim()
                if (role.isEmpty()) continue
                val combined =
                    listOfNotNull(
                        runsText(row.opt("defaultMetadata")).takeIf { it.isNotBlank() },
                        runsText(row.opt("expandedMetadata")).takeIf { it.isNotBlank() },
                        runsText(row.opt("contents")).takeIf { it.isNotBlank() },
                        runsText(row.opt("content")).takeIf { it.isNotBlank() },
                    ).joinToString(" ").replace('\n', ' ').trim()
                val lowerRole = role.lowercase(Locale.US)
                when {
                    lowerRole == "album" && album == null && combined.isNotEmpty() -> album = combined
                    (lowerRole == "release date" || lowerRole == "released") &&
                        releaseDate == null &&
                        combined.isNotEmpty() -> {
                        releaseDate = parseDateText(combined) ?: combined
                    }
                    else -> addCredit(collected, role, splitCreditNames(combined))
                }
            }
            if (collected.isEmpty()) {
                for (lockup in findObjectsNamed(section, "carouselLockupRenderer")) {
                    for (row in findObjectsNamed(lockup, "infoRowRenderer")) {
                        val role = runsText(row.opt("title")).trim()
                        val value =
                            listOfNotNull(
                                runsText(row.opt("defaultMetadata")).takeIf { it.isNotBlank() },
                                runsText(row.opt("expandedMetadata")).takeIf { it.isNotBlank() },
                            ).joinToString(" ").trim()
                        if (role.equals("album", ignoreCase = true) && album == null && value.isNotEmpty()) {
                            album = value
                        } else {
                            addCredit(collected, role, splitCreditNames(value))
                        }
                    }
                }
            }
        }
        return DescriptionMusicSection(
            album = album,
            releaseDate = releaseDate,
            credits = mapCollectedCredits(collected),
        )
    }

    private fun addCredit(
        target: LinkedHashMap<String, LinkedHashSet<String>>,
        rawRole: String,
        names: List<String>,
    ) {
        val canonicalRole =
            when (rawRole.trim().lowercase(Locale.US)) {
                "performed by", "performer" -> "performed"
                "written by", "writer", "songwriter", "composer", "lyricist" -> "written"
                "produced by", "producer" -> "produced"
                else -> return
            }
        if (names.isEmpty()) return
        val bucket = target.getOrPut(canonicalRole) { LinkedHashSet() }
        for (name in names) {
            val clean = name.trim()
            if (clean.isNotEmpty()) bucket.add(clean)
        }
    }

    private fun mapCollectedCredits(collected: Map<String, Set<String>>): SongCredits =
        SongCredits(
            performedBy = collected["performed"]?.takeIf { it.isNotEmpty() }?.joinToString(", "),
            writtenBy = collected["written"]?.takeIf { it.isNotEmpty() }?.joinToString(", "),
            producedBy = collected["produced"]?.takeIf { it.isNotEmpty() }?.joinToString(", "),
        )

    private fun splitCreditNames(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed
            .split(Regex("\\r?\\n+|\\s*[•·]\\s*|\\s*,\\s+(?=[\\p{Lu}\"'])"))
            .map { it.trim().trimEnd(',', '•', '·') }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(trimmed) }
    }

    private fun parseReleaseDate(description: String?): String? {
        if (description.isNullOrBlank()) return null
        return description.lineSequence().firstNotNullOfOrNull { line ->
            val trimmed = line.trim()
            RELEASED_ON_ISO_REGEX
                .find(trimmed)
                ?.groupValues
                ?.get(1)
                ?.let(::validateIsoDate)
                ?: RELEASED_ON_TEXT_REGEX
                    .find(trimmed)
                    ?.groupValues
                    ?.get(1)
                    ?.let(::parseDateText)
        }
    }

    private fun validateIsoDate(rawDate: String): String? {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        return try {
            format.parse(rawDate)
            rawDate
        } catch (_: ParseException) {
            null
        }
    }

    private fun parseDateText(rawText: String): String? {
        val trimmed = rawText.trim()
        validateIsoDate(trimmed)?.let { return it }
        val isoOut = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        for (pattern in arrayOf("MMM d, yyyy", "MMMM d, yyyy")) {
            val parser = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val parsed =
                try {
                    parser.parse(trimmed)
                } catch (_: ParseException) {
                    null
                }
            if (parsed != null) return isoOut.format(parsed)
        }
        return null
    }

    /**
     * Scans a balanced JSON object assigned to [varName] inside watch HTML
     * script tags without relying on an external HTML parser.
     */
    internal fun extractAssignedJson(
        html: String,
        varName: String,
        requiredKey: String? = null,
    ): JSONObject? {
        val pattern = Regex("(?:var\\s+)?${Regex.escape(varName)}\\s*=\\s*")
        var searchFrom = 0
        while (searchFrom < html.length) {
            val match = pattern.find(html, searchFrom) ?: return null
            val start = match.range.last + 1
            if (html.getOrNull(start) == '{') {
                val end = scanBalancedObjectEnd(html, start)
                if (end > start) {
                    val parsed = runCatching { JSONObject(html.substring(start, end + 1)) }.getOrNull()
                    if (parsed != null && (requiredKey == null || parsed.has(requiredKey))) {
                        return parsed
                    }
                }
            }
            searchFrom = match.range.last + 1
        }
        return null
    }

    private fun scanBalancedObjectEnd(
        text: String,
        openIndex: Int,
    ): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openIndex until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return -1
    }

    private fun rendererFlexText(element: Any?): String {
        if (element is JSONObject) {
            for (textObj in findObjectsNamed(element, "text")) {
                val value = runsText(textObj)
                if (value.isNotBlank()) return value
            }
        }
        return runsText(element)
    }

    private fun runsText(element: Any?): String =
        when (element) {
            is String -> element
            is JSONArray ->
                buildString {
                    for (i in 0 until element.length()) {
                        append(runsText(element.opt(i)))
                    }
                }
            is JSONObject -> {
                val simple = element.optString("simpleText")
                if (simple.isNotEmpty()) {
                    simple
                } else {
                    val runs = element.optJSONArray("runs")
                    if (runs != null) {
                        buildString {
                            for (i in 0 until runs.length()) {
                                val run = runs.optJSONObject(i) ?: continue
                                append(run.optString("text"))
                            }
                        }
                    } else {
                        element.opt("text")?.let(::runsText).orEmpty()
                    }
                }
            }
            else -> ""
        }

    private fun findObjectsNamed(
        root: Any?,
        key: String,
    ): Sequence<JSONObject> =
        sequence {
            when (root) {
                is JSONObject -> {
                    val child = root.opt(key)
                    if (child is JSONObject) yield(child)
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val nextKey = keys.next()
                        yieldAll(findObjectsNamed(root.opt(nextKey), key))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until root.length()) {
                        yieldAll(findObjectsNamed(root.opt(i), key))
                    }
                }
            }
        }
}
