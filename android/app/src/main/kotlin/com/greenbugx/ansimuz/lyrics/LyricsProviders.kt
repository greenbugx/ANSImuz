package com.greenbugx.ansimuz.lyrics

import com.greenbugx.ansimuz.lyrics.parsers.GeniusHtmlParser
import com.greenbugx.ansimuz.lyrics.parsers.LrcParser
import com.greenbugx.ansimuz.lyrics.parsers.LyricsPlusParser
import com.greenbugx.ansimuz.lyrics.parsers.LyricsfileParser
import com.greenbugx.ansimuz.lyrics.parsers.QrcParser
import com.greenbugx.ansimuz.lyrics.parsers.TtmlParser
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Common abstraction for every Android lyrics provider.
 * Failures of any kind (timeouts, malformed JSON, HTTP errors) must return
 * [ProviderAttempt.Miss] or [ProviderAttempt.Failure] rather than throwing.
 */
internal interface LyricsProvider {
    val id: LyricsProviderId

    suspend fun fetch(track: LyricsTrack): ProviderAttempt
}

internal object ProviderHttpSupport {
    fun encodeParam(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    fun buildQueryUrl(
        base: String,
        params: List<Pair<String, String?>>,
    ): String {
        val nonEmpty =
            params.mapNotNull { (k, v) ->
                val trimmed = v?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                "${encodeParam(k)}=${encodeParam(trimmed)}"
            }
        return if (nonEmpty.isEmpty()) base else "$base?${nonEmpty.joinToString("&")}"
    }

    fun toFailureOrMiss(
        provider: LyricsProviderId,
        response: LyricsHttpResponse,
        missStatuses: Set<Int> = setOf(404),
    ): ProviderAttempt =
        when (response) {
            is LyricsHttpResponse.Success -> ProviderAttempt.Miss(provider)
            is LyricsHttpResponse.HttpError ->
                when {
                    response.statusCode == 429 ->
                        ProviderAttempt.Failure(
                            provider = provider,
                            kind = ProviderAttempt.FailureKind.RATE_LIMITED,
                            statusCode = 429,
                            retryAfterMs = response.retryAfterMs,
                        )

                    response.statusCode in 500..599 ->
                        ProviderAttempt.Failure(
                            provider = provider,
                            kind = ProviderAttempt.FailureKind.SERVER_ERROR,
                            statusCode = response.statusCode,
                            retryAfterMs = response.retryAfterMs,
                        )

                    response.statusCode in missStatuses || response.statusCode in 400..499 ->
                        ProviderAttempt.Miss(provider)

                    else -> ProviderAttempt.Miss(provider)
                }

            is LyricsHttpResponse.TransportFailure ->
                ProviderAttempt.Failure(
                    provider = provider,
                    kind = response.kind,
                )
        }

    fun buildSuccessResult(
        providerId: LyricsProviderId,
        sourceName: String = providerId.displayName,
        track: LyricsTrack,
        syncType: SyncType,
        lines: List<LyricLine>,
        matchedTitle: String? = null,
        matchedArtist: String? = null,
        matchedAlbum: String? = null,
        matchedIsrc: String? = null,
        matchedDurationSeconds: Double? = null,
        language: String? = null,
    ): LyricsResult =
        LyricsResult(
            source = sourceName,
            providerId = providerId,
            attribution = providerId.attribution,
            syncType = syncType,
            lines = lines,
            title = matchedTitle?.takeIf { it.isNotBlank() } ?: track.title,
            artist = matchedArtist?.takeIf { it.isNotBlank() } ?: track.primaryArtist(),
            album = matchedAlbum?.takeIf { it.isNotBlank() } ?: track.album,
            isrc = matchedIsrc?.takeIf { it.isNotBlank() } ?: track.isrc,
            durationSeconds = matchedDurationSeconds ?: track.durationSeconds(),
            language = language?.takeIf { it.isNotBlank() },
        )

    val VERSION_CONFLICT_TOKENS =
        listOf(
            "remix",
            "live",
            "acoustic",
            "instrumental",
            "karaoke",
            "cover",
            "sped up",
            "slowed",
            "reverb",
            "nightcore",
            "acapella",
            "demo",
            "vip",
            "mashup",
            "tribute",
        )

    fun hasVersionConflict(
        expectedTitle: String,
        candidateTitle: String,
    ): Boolean {
        val normExp = " ${LyricsTextNormalizer.normalizeText(expectedTitle)} "
        val normCand = " ${LyricsTextNormalizer.normalizeText(candidateTitle)} "
        for (marker in VERSION_CONFLICT_TOKENS) {
            val needle = " $marker "
            val candHas = normCand.contains(needle)
            val expHas = normExp.contains(needle)
            if (candHas != expHas && candHas) {
                return true
            }
        }
        return false
    }
}

/**
 * Port of Python `lrc_red.py`: direct `/s/{isrc}.json` lookup (TTML then LRC),
 * falling back to `/search.json` scored by title, artist, album, and duration.
 */
internal class LrcRedLyricsProvider(
    private val httpClient: LyricsHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : LyricsProvider {
    override val id: LyricsProviderId = LyricsProviderId.LRC_RED

    private val jsonHeaders = mapOf("Accept" to "application/json")
    private val ttmlHeaders = mapOf("Accept" to "application/xml, text/xml")
    private val lrcHeaders = mapOf("Accept" to "text/plain")

    override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
        val isrc = track.isrc?.trim()?.takeIf { it.isNotEmpty() }
        if (isrc != null) {
            val directAttempt = fetchByIsrc(track, isrc)
            if (directAttempt is ProviderAttempt.Hit || directAttempt is ProviderAttempt.Failure) {
                return directAttempt
            }
        }
        return searchAndFetch(track)
    }

    private suspend fun fetchByIsrc(
        track: LyricsTrack,
        isrc: String,
    ): ProviderAttempt {
        val encodedIsrc = ProviderHttpSupport.encodeParam(isrc)
        val metaResp = httpClient.get("$baseUrl/s/$encodedIsrc.json", headers = jsonHeaders)
        if (metaResp !is LyricsHttpResponse.Success) {
            return ProviderHttpSupport.toFailureOrMiss(id, metaResp)
        }

        val metaJson = runCatching { JSONObject(metaResp.body) }.getOrNull()
        val files = metaJson?.optJSONObject("files")
        val explicitTtml = files?.optString("ttml", "")?.trim()?.takeIf { it.isNotEmpty() }
        val explicitLrc = files?.optString("lrc", "")?.trim()?.takeIf { it.isNotEmpty() }

        val ttmlUrl =
            explicitTtml?.let(::resolveUrl)
                ?: if (files == null) "$baseUrl/s/$encodedIsrc.ttml" else null
        val lrcUrl =
            explicitLrc?.let(::resolveUrl)
                ?: if (files == null) "$baseUrl/s/$encodedIsrc.lrc" else null

        val metaTitle = metaJson?.optString("title", "")?.trim()
        val metaArtist = extractArtistText(metaJson)
        val metaAlbum = metaJson?.optString("album", "")?.trim()
        val metaDuration = metaJson?.optDouble("duration", -1.0)?.takeIf { it > 0.0 }

        return fetchLyricFiles(
            track = track,
            ttmlUrl = ttmlUrl,
            lrcUrl = lrcUrl,
            matchedTitle = metaTitle,
            matchedArtist = metaArtist,
            matchedAlbum = metaAlbum,
            matchedIsrc = isrc,
            matchedDuration = metaDuration,
        )
    }

    private suspend fun searchAndFetch(track: LyricsTrack): ProviderAttempt {
        val rawTitle = track.title.trim()
        val cleanTitle = LyricsTextNormalizer.cleanTitleForSearch(rawTitle)
        val artist = track.primaryArtist().trim()

        val queries = LinkedHashSet<String>()
        if (cleanTitle.isNotEmpty() && artist.isNotEmpty()) queries += "$cleanTitle $artist"
        if (rawTitle.isNotEmpty() && rawTitle != cleanTitle && artist.isNotEmpty()) queries += "$rawTitle $artist"
        if (cleanTitle.isNotEmpty()) queries += cleanTitle
        if (rawTitle.isNotEmpty()) queries += rawTitle
        if (queries.isEmpty()) return ProviderAttempt.Miss(id)

        for (query in queries) {
            val url = ProviderHttpSupport.buildQueryUrl("$baseUrl/search.json", listOf("q" to query))
            val resp = httpClient.get(url, headers = jsonHeaders)
            if (resp !is LyricsHttpResponse.Success) {
                val mapped = ProviderHttpSupport.toFailureOrMiss(id, resp)
                if (mapped is ProviderAttempt.Failure) return mapped
                continue
            }

            val candidates = parseSearchCandidates(resp.body)
            val best = selectBestCandidate(track, cleanTitle, candidates) ?: continue

            val candIsrc = best.isrc?.takeIf { it.isNotEmpty() }
            val filesAttempt =
                fetchLyricFiles(
                    track = track,
                    ttmlUrl =
                        best.ttmlUrl ?: candIsrc?.let {
                            "$baseUrl/s/${ProviderHttpSupport.encodeParam(
                                it,
                            )}.ttml"
                        },
                    lrcUrl =
                        best.lrcUrl ?: candIsrc?.let {
                            "$baseUrl/s/${ProviderHttpSupport.encodeParam(
                                it,
                            )}.lrc"
                        },
                    matchedTitle = best.title,
                    matchedArtist = best.artist,
                    matchedAlbum = best.album,
                    matchedIsrc = candIsrc,
                    matchedDuration = best.durationSeconds,
                )
            if (filesAttempt is ProviderAttempt.Hit || filesAttempt is ProviderAttempt.Failure) {
                return filesAttempt
            }
        }
        return ProviderAttempt.Miss(id)
    }

    private suspend fun fetchLyricFiles(
        track: LyricsTrack,
        ttmlUrl: String?,
        lrcUrl: String?,
        matchedTitle: String?,
        matchedArtist: String?,
        matchedAlbum: String?,
        matchedIsrc: String?,
        matchedDuration: Double?,
    ): ProviderAttempt {
        if (ttmlUrl != null) {
            val ttmlResp = httpClient.get(ttmlUrl, headers = ttmlHeaders)
            if (ttmlResp is LyricsHttpResponse.Success) {
                val (syncType, lines) = TtmlParser.parse(ttmlResp.body)
                if (lines.isNotEmpty()) {
                    return ProviderAttempt.Hit(
                        provider = id,
                        result =
                            ProviderHttpSupport.buildSuccessResult(
                                providerId = id,
                                track = track,
                                syncType = syncType,
                                lines = lines,
                                matchedTitle = matchedTitle,
                                matchedArtist = matchedArtist,
                                matchedAlbum = matchedAlbum,
                                matchedIsrc = matchedIsrc,
                                matchedDurationSeconds = matchedDuration,
                            ),
                    )
                }
            } else {
                val mapped = ProviderHttpSupport.toFailureOrMiss(id, ttmlResp)
                if (mapped is ProviderAttempt.Failure) return mapped
            }
        }

        if (lrcUrl != null) {
            val lrcResp = httpClient.get(lrcUrl, headers = lrcHeaders)
            if (lrcResp is LyricsHttpResponse.Success) {
                val (syncType, lines) = LrcParser.parse(lrcResp.body)
                if (lines.isNotEmpty()) {
                    return ProviderAttempt.Hit(
                        provider = id,
                        result =
                            ProviderHttpSupport.buildSuccessResult(
                                providerId = id,
                                track = track,
                                syncType = syncType,
                                lines = lines,
                                matchedTitle = matchedTitle,
                                matchedArtist = matchedArtist,
                                matchedAlbum = matchedAlbum,
                                matchedIsrc = matchedIsrc,
                                matchedDurationSeconds = matchedDuration,
                            ),
                    )
                }
            } else {
                val mapped = ProviderHttpSupport.toFailureOrMiss(id, lrcResp)
                if (mapped is ProviderAttempt.Failure) return mapped
            }
        }

        return ProviderAttempt.Miss(id)
    }

    private data class Candidate(
        val title: String,
        val artist: String,
        val album: String,
        val isrc: String?,
        val durationSeconds: Double?,
        val ttmlUrl: String?,
        val lrcUrl: String?,
        val score: Double,
    )

    private fun parseSearchCandidates(rawJson: String): List<JSONObject> {
        val trimmed = rawJson.trim()
        val array =
            runCatching {
                if (trimmed.startsWith("[")) {
                    JSONArray(trimmed)
                } else {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("results")
                        ?: obj.optJSONArray("items")
                        ?: obj.optJSONArray("tracks")
                        ?: obj.optJSONArray("data")
                }
            }.getOrNull() ?: return emptyList()

        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let(::add)
            }
        }
    }

    private fun selectBestCandidate(
        track: LyricsTrack,
        cleanTitle: String,
        items: List<JSONObject>,
    ): Candidate? {
        val expectedTitle = cleanTitle.ifEmpty { track.title.trim() }
        val expectedArtist = track.primaryArtist().trim()
        val expectedAlbum = track.album?.trim().orEmpty()
        val expectedDur = track.durationSeconds()
        val expectedIsrc = track.isrc?.trim()?.takeIf { it.isNotEmpty() }

        var best: Candidate? = null
        for (item in items) {
            val candTitle = item.optString("title", item.optString("name", "")).trim()
            if (candTitle.isEmpty()) continue
            val candArtist = extractArtistText(item)
            val candAlbum = item.optString("album", "").trim()
            val candIsrc = item.optString("isrc", "").trim().takeIf { it.isNotEmpty() }
            val candDur =
                item.optDouble("duration", -1.0).takeIf { it > 0.0 }
                    ?: item.optLong("durationMs", -1L).takeIf { it > 0L }?.let { it / 1000.0 }

            if (ProviderHttpSupport.hasVersionConflict(expectedTitle, candTitle)) continue

            val files = item.optJSONObject("files")
            val ttmlUrl =
                (
                    files?.optString("ttml", "")?.takeIf { it.isNotBlank() }
                        ?: item.optString("ttmlUrl", "").takeIf { it.isNotBlank() }
                )?.let(::resolveUrl)
            val lrcUrl =
                (
                    files?.optString("lrc", "")?.takeIf { it.isNotBlank() }
                        ?: item.optString("lrcUrl", "").takeIf { it.isNotBlank() }
                )?.let(::resolveUrl)

            if (ttmlUrl == null && lrcUrl == null && candIsrc == null) continue

            val isrcExact = expectedIsrc != null && candIsrc != null && expectedIsrc.equals(candIsrc, ignoreCase = true)
            val titleScore =
                maxOf(
                    LyricsTextNormalizer.computeSimilarity(expectedTitle, candTitle),
                    LyricsTextNormalizer.computeSimilarity(track.title, candTitle),
                )
            val artistScore =
                if (expectedArtist.isEmpty()) {
                    1.0
                } else {
                    LyricsTextNormalizer.computeSimilarity(expectedArtist, candArtist)
                }
            val albumScore =
                if (expectedAlbum.isNotEmpty() && candAlbum.isNotEmpty()) {
                    LyricsTextNormalizer.computeSimilarity(expectedAlbum, candAlbum)
                } else {
                    0.0
                }

            if (!isrcExact) {
                if (titleScore < 0.50) continue
                if (expectedArtist.isNotEmpty() && artistScore < 0.40) continue
            }

            var durScore = 0.0
            if (expectedDur != null && candDur != null) {
                val diff = abs(expectedDur - candDur)
                val maxAllowed = maxOf(15.0, expectedDur * 0.15)
                if (!isrcExact && diff > maxAllowed) continue
                durScore = (1.0 - diff / 10.0).coerceIn(0.0, 1.0)
            }

            val composite =
                if (isrcExact) {
                    1.0
                } else {
                    var weightTotal = 0.42 + 0.33
                    var weighted = 0.42 * titleScore + 0.33 * artistScore
                    if (expectedAlbum.isNotEmpty() && candAlbum.isNotEmpty()) {
                        weighted += 0.10 * albumScore
                        weightTotal += 0.10
                    }
                    if (expectedDur != null && candDur != null) {
                        weighted += 0.15 * durScore
                        weightTotal += 0.15
                    }
                    (weighted / weightTotal).coerceIn(0.0, 1.0)
                }

            if (composite < 0.60) continue

            if (best == null || composite > best.score) {
                best =
                    Candidate(
                        title = candTitle,
                        artist = candArtist,
                        album = candAlbum,
                        isrc = candIsrc,
                        durationSeconds = candDur,
                        ttmlUrl = ttmlUrl,
                        lrcUrl = lrcUrl,
                        score = composite,
                    )
            }
        }
        return best
    }

    private fun extractArtistText(obj: JSONObject?): String {
        if (obj == null) return ""
        val single = obj.optString("artist", "").trim()
        if (single.isNotEmpty()) return single
        val arr = obj.optJSONArray("artists") ?: return ""
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val elem = arr.opt(i)
                val name =
                    when (elem) {
                        is JSONObject -> elem.optString("name", "").trim()
                        is String -> elem.trim()
                        else -> ""
                    }
                if (name.isNotEmpty()) add(name)
            }
        }.joinToString(", ")
    }

    private fun resolveUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return if (trimmed.startsWith("/")) "$baseUrl$trimmed" else "$baseUrl/$trimmed"
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://lrc.red"
    }
}

/**
 * Port of Python `lyrics_plus.py` with staggered mirror escalation on Android
 * (~1.5s stagger instead of launching all six mirrors in parallel at once).
 */
internal class LyricsPlusLyricsProvider(
    private val httpClient: LyricsHttpClient,
    private val mirrorHosts: List<String> = DEFAULT_MIRRORS,
    private val mirrorStaggerMs: Long = DEFAULT_MIRROR_STAGGER_MS,
) : LyricsProvider {
    override val id: LyricsProviderId = LyricsProviderId.LYRICS_PLUS

    @Volatile
    private var lastGoodMirrorIndex: Int = 0

    override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
        if (mirrorHosts.isEmpty()) return ProviderAttempt.Miss(id)

        val cleanTitle =
            LyricsTextNormalizer
                .cleanTitleForSearch(track.title)
                .ifEmpty { track.title.trim() }
        val artist = track.primaryArtist().trim()
        if (cleanTitle.isEmpty()) return ProviderAttempt.Miss(id)

        val durationSec =
            track
                .durationSeconds()
                ?.roundToInt()
                ?.takeIf { it > 0 }
                ?.toString()
        val orderedIndices = buildOrderedMirrorIndices()

        return coroutineScope {
            val channel = Channel<MirrorOutcome>(Channel.UNLIMITED)
            val activeJobs = ArrayList<Job>(orderedIndices.size)
            val failures = ArrayList<ProviderAttempt.Failure>()
            var sawCleanMiss = false
            var nextToLaunch = 0

            fun launchNextMirror() {
                if (nextToLaunch >= orderedIndices.size) return
                val mirrorIdx = orderedIndices[nextToLaunch++]
                val host = mirrorHosts[mirrorIdx]
                val job =
                    launch {
                        val outcome =
                            queryMirror(
                                host = host,
                                mirrorIndex = mirrorIdx,
                                track = track,
                                title = cleanTitle,
                                artist = artist,
                                durationSec = durationSec,
                            )
                        channel.send(outcome)
                    }
                activeJobs += job
            }

            try {
                // Launch the preferred mirror immediately.
                launchNextMirror()
                var completed = 0
                val totalMirrors = orderedIndices.size

                while (completed < totalMirrors) {
                    val canLaunchMore = nextToLaunch < totalMirrors
                    val outcome =
                        if (canLaunchMore && mirrorStaggerMs > 0L) {
                            withTimeoutOrNull(mirrorStaggerMs) { channel.receive() }
                        } else {
                            channel.receive()
                        }

                    if (outcome == null) {
                        // Mirror stagger elapsed with no answer yet -> start next mirror.
                        launchNextMirror()
                        continue
                    }

                    completed++
                    when (val attempt = outcome.attempt) {
                        is ProviderAttempt.Hit -> {
                            lastGoodMirrorIndex = outcome.mirrorIndex
                            coroutineContext.cancelChildren()
                            return@coroutineScope attempt
                        }

                        is ProviderAttempt.Miss -> {
                            sawCleanMiss = true
                            // Early advance on miss rather than waiting out the full stagger.
                            if (nextToLaunch == completed) {
                                launchNextMirror()
                            }
                        }

                        is ProviderAttempt.Failure -> {
                            failures += attempt
                            if (nextToLaunch == completed) {
                                launchNextMirror()
                            }
                        }

                        is ProviderAttempt.SkippedBackoff -> Unit
                    }
                }
            } finally {
                activeJobs.forEach { it.cancel() }
                channel.close()
            }

            if (sawCleanMiss || failures.isEmpty()) {
                ProviderAttempt.Miss(id)
            } else {
                // Prefer reporting RATE_LIMITED, then SERVER_ERROR, then TIMEOUT/CONNECTION.
                failures.maxByOrNull { failurePriority(it.kind) } ?: ProviderAttempt.Miss(id)
            }
        }
    }

    private fun buildOrderedMirrorIndices(): List<Int> {
        val preferred = lastGoodMirrorIndex.coerceIn(0, (mirrorHosts.size - 1).coerceAtLeast(0))
        return buildList(mirrorHosts.size) {
            add(preferred)
            for (i in mirrorHosts.indices) {
                if (i != preferred) add(i)
            }
        }
    }

    private fun failurePriority(kind: ProviderAttempt.FailureKind): Int =
        when (kind) {
            ProviderAttempt.FailureKind.RATE_LIMITED -> 4
            ProviderAttempt.FailureKind.SERVER_ERROR -> 3
            ProviderAttempt.FailureKind.TIMEOUT -> 2
            ProviderAttempt.FailureKind.CONNECTION -> 1
            ProviderAttempt.FailureKind.UNEXPECTED -> 0
        }

    private data class MirrorOutcome(
        val mirrorIndex: Int,
        val attempt: ProviderAttempt,
    )

    private suspend fun queryMirror(
        host: String,
        mirrorIndex: Int,
        track: LyricsTrack,
        title: String,
        artist: String,
        durationSec: String?,
    ): MirrorOutcome {
        val url =
            ProviderHttpSupport.buildQueryUrl(
                "${host.trimEnd('/')}/v2/lyrics/get",
                listOf(
                    "title" to title,
                    "artist" to artist,
                    "duration" to durationSec,
                    "album" to track.album,
                    "isrc" to track.isrc,
                ),
            )
        val resp = httpClient.get(url, headers = mapOf("Accept" to "application/json"))
        if (resp !is LyricsHttpResponse.Success) {
            return MirrorOutcome(mirrorIndex, ProviderHttpSupport.toFailureOrMiss(id, resp))
        }

        val json =
            runCatching { JSONObject(resp.body) }.getOrNull()
                ?: return MirrorOutcome(mirrorIndex, ProviderAttempt.Miss(id))
        val (syncType, lines) = LyricsPlusParser.parse(json)
        if (lines.isEmpty()) {
            return MirrorOutcome(mirrorIndex, ProviderAttempt.Miss(id))
        }

        val meta = json.optJSONObject("metadata")
        val matchedTitle =
            meta?.optString("title", "")?.trim()?.takeIf { it.isNotEmpty() }
                ?: json.optString("title", "").trim().takeIf { it.isNotEmpty() }
        val matchedArtist =
            meta?.optString("artist", "")?.trim()?.takeIf { it.isNotEmpty() }
                ?: json.optString("artist", "").trim().takeIf { it.isNotEmpty() }
        if (matchedTitle != null &&
            LyricsTextNormalizer.computeSimilarity(title, matchedTitle) < 0.40
        ) {
            return MirrorOutcome(mirrorIndex, ProviderAttempt.Miss(id))
        }

        val lang =
            meta
                ?.optString("language", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: json.optString("language", "").trim().takeIf { it.isNotEmpty() }

        return MirrorOutcome(
            mirrorIndex = mirrorIndex,
            attempt =
                ProviderAttempt.Hit(
                    provider = id,
                    result =
                        ProviderHttpSupport.buildSuccessResult(
                            providerId = id,
                            track = track,
                            syncType = syncType,
                            lines = lines,
                            matchedTitle = matchedTitle,
                            matchedArtist = matchedArtist,
                            language = lang,
                        ),
                ),
        )
    }

    companion object {
        const val DEFAULT_MIRROR_STAGGER_MS = 1_500L
        val DEFAULT_MIRRORS =
            listOf(
                "https://lyricsplus.prjktla.my.id",
                "https://lyricsplus.atomix.one",
                "https://lyricsplus.binimum.org",
                "https://lyricsplus.prjktla.workers.dev",
                "https://lyricsplus-seven.vercel.app",
                "https://lyrics-plus-backend.vercel.app",
            )
    }
}

/**
 * Port of Python `lrclib.py`:
 * 1) Exact `GET /api/get` with `track_name`, `artist_name`, optional `album_name`, optional `duration`.
 * 2) Fuzzy `GET /api/search` scored by normalized title, artist, duration closeness, and sync bonus.
 */
internal class LrclibLyricsProvider(
    private val httpClient: LyricsHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : LyricsProvider {
    override val id: LyricsProviderId = LyricsProviderId.LRCLIB

    private val headers = mapOf("Accept" to "application/json")

    override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
        val cleanTitle =
            LyricsTextNormalizer
                .cleanTitleForSearch(track.title)
                .ifEmpty { track.title.trim() }
        val artist = track.primaryArtist().trim()
        if (cleanTitle.isEmpty()) return ProviderAttempt.Miss(id)

        val roundedDuration =
            track
                .durationSeconds()
                ?.roundToInt()
                ?.takeIf { it > 0 }
                ?.toString()
        val exactUrl =
            ProviderHttpSupport.buildQueryUrl(
                "$baseUrl/api/get",
                listOf(
                    "track_name" to cleanTitle,
                    "artist_name" to artist,
                    "album_name" to track.album,
                    "duration" to roundedDuration,
                ),
            )

        val exactResp = httpClient.get(exactUrl, headers = headers)
        if (exactResp is LyricsHttpResponse.Success) {
            val obj = runCatching { JSONObject(exactResp.body) }.getOrNull()
            if (obj != null && !obj.optBoolean("instrumental", false)) {
                parseCandidateObject(track, obj)?.let { return ProviderAttempt.Hit(id, it) }
            }
        } else {
            val mapped = ProviderHttpSupport.toFailureOrMiss(id, exactResp)
            if (mapped is ProviderAttempt.Failure) return mapped
        }

        val searchUrl =
            ProviderHttpSupport.buildQueryUrl(
                "$baseUrl/api/search",
                listOf(
                    "track_name" to cleanTitle,
                    "artist_name" to artist,
                ),
            )
        val searchResp = httpClient.get(searchUrl, headers = headers)
        if (searchResp !is LyricsHttpResponse.Success) {
            return ProviderHttpSupport.toFailureOrMiss(id, searchResp)
        }

        val array =
            runCatching { JSONArray(searchResp.body) }.getOrNull()
                ?: return ProviderAttempt.Miss(id)
        val best =
            selectBestSearchMatch(track, cleanTitle, artist, array)
                ?: return ProviderAttempt.Miss(id)
        val parsed =
            parseCandidateObject(track, best)
                ?: return ProviderAttempt.Miss(id)
        return ProviderAttempt.Hit(id, parsed)
    }

    private fun selectBestSearchMatch(
        track: LyricsTrack,
        expectedTitle: String,
        expectedArtist: String,
        results: JSONArray,
    ): JSONObject? {
        val expectedDur = track.durationSeconds()
        var bestObj: JSONObject? = null
        var bestScore = -1.0

        for (i in 0 until results.length()) {
            val cand = results.optJSONObject(i) ?: continue
            if (cand.optBoolean("instrumental", false)) continue

            val hasWordSync = cand.optBoolean("hasWordSync", false)
            val rawLyricsfile = cand.optRawString("lyricsfile")
            val synced = cand.optNonBlankString("syncedLyrics")
            val plain = cand.optNonBlankString("plainLyrics")
            val hasLyricsfileWordSync = hasWordSync && !rawLyricsfile.isNullOrBlank()
            if (!hasLyricsfileWordSync && synced == null && plain == null) continue

            val candTitle =
                cand.optNonBlankString("trackName")
                    ?: cand.optNonBlankString("name")
                    ?: continue
            val candArtist = cand.optNonBlankString("artistName").orEmpty()

            val titleScore =
                maxOf(
                    LyricsTextNormalizer.computeSimilarity(expectedTitle, candTitle),
                    LyricsTextNormalizer.computeSimilarity(track.title, candTitle),
                )
            if (titleScore < 0.50) continue

            val artistScore =
                if (expectedArtist.isEmpty()) {
                    1.0
                } else {
                    LyricsTextNormalizer.computeSimilarity(expectedArtist, candArtist)
                }
            if (expectedArtist.isNotEmpty() && artistScore < 0.40) continue

            val candDur = cand.optDouble("duration", -1.0).takeIf { it > 0.0 }
            val durScore =
                if (expectedDur != null && candDur != null) {
                    val diff = abs(expectedDur - candDur)
                    if (diff > 20.0) continue
                    (1.0 - diff / 10.0).coerceIn(0.0, 1.0)
                } else {
                    0.5
                }

            val syncBonus =
                when {
                    hasLyricsfileWordSync -> 0.05
                    synced != null -> 0.02
                    else -> 0.0
                }
            val score = titleScore * 0.50 + artistScore * 0.30 + durScore * 0.20 + syncBonus
            if (score >= 0.60 && score > bestScore) {
                bestScore = score
                bestObj = cand
            }
        }
        return bestObj
    }

    private fun parseCandidateObject(
        track: LyricsTrack,
        obj: JSONObject,
    ): LyricsResult? {
        val hasWordSync = obj.optBoolean("hasWordSync", false)
        val rawLyricsfile = obj.optRawString("lyricsfile")
        val synced = obj.optNonBlankString("syncedLyrics")
        val plain = obj.optNonBlankString("plainLyrics")
        val matchedTitle = obj.optNonBlankString("trackName") ?: obj.optNonBlankString("name")
        val matchedArtist = obj.optNonBlankString("artistName")
        val matchedAlbum = obj.optNonBlankString("albumName")
        val matchedDur = obj.optDouble("duration", -1.0).takeIf { it > 0.0 }

        if (hasWordSync && !rawLyricsfile.isNullOrBlank()) {
            val parsedLyricsfile = runCatching { LyricsfileParser.parse(rawLyricsfile) }.getOrNull()
            if (parsedLyricsfile != null && parsedLyricsfile.second.isNotEmpty()) {
                return ProviderHttpSupport.buildSuccessResult(
                    providerId = id,
                    track = track,
                    syncType = parsedLyricsfile.first,
                    lines = parsedLyricsfile.second,
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedAlbum = matchedAlbum,
                    matchedDurationSeconds = matchedDur,
                )
            }
        }

        if (synced != null) {
            val (syncType, lines) = LrcParser.parse(synced)
            if (lines.isNotEmpty()) {
                return ProviderHttpSupport.buildSuccessResult(
                    providerId = id,
                    track = track,
                    syncType = syncType,
                    lines = lines,
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedAlbum = matchedAlbum,
                    matchedDurationSeconds = matchedDur,
                )
            }
        }

        if (plain != null) {
            val (_, lines) = LrcParser.parse(plain)
            if (lines.isNotEmpty()) {
                return ProviderHttpSupport.buildSuccessResult(
                    providerId = id,
                    track = track,
                    syncType = SyncType.PLAIN,
                    lines = lines,
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedAlbum = matchedAlbum,
                    matchedDurationSeconds = matchedDur,
                )
            }
        }
        return null
    }

    private fun JSONObject.optRawString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").takeIf { it.isNotBlank() }
    }

    private fun JSONObject.optNonBlankString(key: String): String? =
        optRawString(key)?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        const val DEFAULT_BASE_URL = "https://lrclib.net"
    }
}

/**
 * Port of Python `better_lyrics.py`: primary `/getLyrics` (TTML) with fallback
 * to `/qq/getLyrics` (QQ QRC). HTTP 401 and 404 are treated as misses.
 */
internal class BetterLyricsProvider(
    private val httpClient: LyricsHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : LyricsProvider {
    override val id: LyricsProviderId = LyricsProviderId.BETTER_LYRICS

    private val headers = mapOf("Accept" to "application/json")
    private val missStatuses = setOf(401, 404)

    override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
        val cleanTitle =
            LyricsTextNormalizer
                .cleanTitleForSearch(track.title)
                .ifEmpty { track.title.trim() }
        val artist = track.primaryArtist().trim()
        if (cleanTitle.isEmpty()) return ProviderAttempt.Miss(id)

        val durSec =
            track
                .durationSeconds()
                ?.roundToInt()
                ?.takeIf { it > 0 }
                ?.toString()
        val params =
            listOf(
                "s" to cleanTitle,
                "a" to artist,
                "d" to durSec,
                "al" to track.album,
            )

        val primaryUrl = ProviderHttpSupport.buildQueryUrl("$baseUrl/getLyrics", params)
        val primaryResp = httpClient.get(primaryUrl, headers = headers)
        if (primaryResp is LyricsHttpResponse.Success) {
            extractTtmlBody(primaryResp.body)?.let { rawTtml ->
                val (syncType, lines) = TtmlParser.parse(rawTtml)
                if (lines.isNotEmpty()) {
                    return ProviderAttempt.Hit(
                        provider = id,
                        result =
                            ProviderHttpSupport.buildSuccessResult(
                                providerId = id,
                                sourceName = id.displayName,
                                track = track,
                                syncType = syncType,
                                lines = lines,
                            ),
                    )
                }
            }
        } else {
            val mapped = ProviderHttpSupport.toFailureOrMiss(id, primaryResp, missStatuses)
            if (mapped is ProviderAttempt.Failure) return mapped
        }

        val qqUrl = ProviderHttpSupport.buildQueryUrl("$baseUrl/qq/getLyrics", params)
        val qqResp = httpClient.get(qqUrl, headers = headers)
        if (qqResp !is LyricsHttpResponse.Success) {
            return ProviderHttpSupport.toFailureOrMiss(id, qqResp, missStatuses)
        }

        val rawQrc = extractQrcBody(qqResp.body) ?: return ProviderAttempt.Miss(id)
        val (syncType, lines) = QrcParser.parse(rawQrc)
        if (lines.isEmpty()) return ProviderAttempt.Miss(id)

        return ProviderAttempt.Hit(
            provider = id,
            result =
                ProviderHttpSupport.buildSuccessResult(
                    providerId = id,
                    sourceName = "BetterLyrics (QQ)",
                    track = track,
                    syncType = syncType,
                    lines = lines,
                ),
        )
    }

    private fun extractTtmlBody(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("<")) return trimmed
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        return obj
            .optString("ttml", "")
            .ifBlank { obj.optString("lyrics", "") }
            .ifBlank { obj.optString("data", "") }
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun extractQrcBody(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("<") || trimmed.startsWith("[")) return trimmed
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        return obj
            .optString("lyrics", "")
            .ifBlank { obj.optString("qrc", "") }
            .ifBlank { obj.optString("lyric", "") }
            .ifBlank { obj.optString("data", "") }
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://lyrics-api.boidu.dev"
    }
}

/**
 * Port of Python `megalobiz.py`. Marked [LyricsProviderId.isScrapeFallback] so it is
 * invoked only when all primary providers fail to find lyrics.
 */
internal class MegalobizLyricsProvider(
    private val httpClient: LyricsHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : LyricsProvider {
    override val id: LyricsProviderId = LyricsProviderId.MEGALOBIZ

    private val headers = mapOf("Accept" to "application/json")

    override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
        val cleanTitle =
            LyricsTextNormalizer
                .cleanTitleForSearch(track.title)
                .ifEmpty { track.title.trim() }
        val artist = track.primaryArtist().trim()
        if (cleanTitle.isEmpty()) return ProviderAttempt.Miss(id)

        val durSec =
            track
                .durationSeconds()
                ?.roundToInt()
                ?.takeIf { it > 0 }
                ?.toString()
        val searchParams =
            if (artist.isNotEmpty()) {
                listOf(
                    "limit" to "10",
                    "title" to cleanTitle,
                    "artist" to artist,
                    "duration" to durSec,
                )
            } else {
                listOf(
                    "limit" to "10",
                    "q" to cleanTitle,
                )
            }

        val searchUrl = ProviderHttpSupport.buildQueryUrl("$baseUrl/search", searchParams)
        val searchResp = httpClient.get(searchUrl, headers = headers)
        if (searchResp !is LyricsHttpResponse.Success) {
            return ProviderHttpSupport.toFailureOrMiss(id, searchResp)
        }

        val items = parseResults(searchResp.body)
        val winner =
            selectBestCandidate(track, cleanTitle, artist, items)
                ?: return ProviderAttempt.Miss(id)

        val songId =
            winner
                .optString("id", "")
                .trim()
                .ifEmpty {
                    winner
                        .optLong("id", -1L)
                        .takeIf { it > 0L }
                        ?.toString()
                        .orEmpty()
                }
        if (songId.isEmpty()) return ProviderAttempt.Miss(id)

        val lrcResp =
            httpClient.get(
                "$baseUrl/lrc/${ProviderHttpSupport.encodeParam(songId)}",
                headers = headers,
            )
        if (lrcResp !is LyricsHttpResponse.Success) {
            return ProviderHttpSupport.toFailureOrMiss(id, lrcResp)
        }

        val parsed =
            parseLrcResponse(track, winner, lrcResp.body)
                ?: return ProviderAttempt.Miss(id)
        return ProviderAttempt.Hit(id, parsed)
    }

    private fun parseResults(raw: String): List<JSONObject> {
        val trimmed = raw.trim()
        val arr =
            runCatching {
                if (trimmed.startsWith("[")) {
                    JSONArray(trimmed)
                } else {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("results")
                        ?: obj.optJSONArray("items")
                        ?: obj.optJSONArray("data")
                }
            }.getOrNull() ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(::add)
            }
        }
    }

    private fun selectBestCandidate(
        track: LyricsTrack,
        expectedTitle: String,
        expectedArtist: String,
        candidates: List<JSONObject>,
    ): JSONObject? {
        val expectedDur = track.durationSeconds()
        val normExpectedTitle = LyricsTextNormalizer.normalizeText(expectedTitle)
        var best: JSONObject? = null
        var bestScore = -1.0

        for (cand in candidates) {
            val candTitle = cand.optString("title", cand.optString("name", "")).trim()
            val candArtist = cand.optString("artist", cand.optString("artistName", "")).trim()
            if (candTitle.isEmpty()) continue

            val titleSim =
                maxOf(
                    LyricsTextNormalizer.computeSimilarity(expectedTitle, candTitle),
                    LyricsTextNormalizer.computeSimilarity(track.title, candTitle),
                )
            if (titleSim < 0.45) continue

            val artistSim =
                if (expectedArtist.isEmpty()) {
                    1.0
                } else {
                    LyricsTextNormalizer.computeSimilarity(expectedArtist, candArtist)
                }

            val apiScoreRaw = cand.optDouble("score", -1.0)
            val baseScore =
                if (apiScoreRaw >= 0.0) {
                    if (apiScoreRaw < 0.50) continue
                    apiScoreRaw.coerceIn(0.0, 1.0)
                } else {
                    (titleSim * 0.6 + artistSim * 0.4).coerceIn(0.0, 1.0)
                }

            val candDur = cand.optDouble("duration", -1.0).takeIf { it > 0.0 }
            val durScore =
                if (expectedDur != null && candDur != null) {
                    val diff = abs(expectedDur - candDur)
                    if (diff > 25.0) continue
                    (1.0 - diff / 15.0).coerceIn(0.0, 1.0)
                } else {
                    0.5
                }

            val exactTitleBonus =
                if (normExpectedTitle.isNotEmpty() &&
                    normExpectedTitle == LyricsTextNormalizer.normalizeText(candTitle)
                ) {
                    0.15
                } else {
                    0.0
                }

            var penalty = 0.0
            if (ProviderHttpSupport.hasVersionConflict(expectedTitle, candTitle)) {
                penalty += 0.25
            }

            val finalScore = 0.60 * baseScore + 0.40 * durScore + exactTitleBonus - penalty
            if (finalScore >= 0.50 && finalScore > bestScore) {
                bestScore = finalScore
                best = cand
            }
        }
        return best
    }

    private fun parseLrcResponse(
        track: LyricsTrack,
        winner: JSONObject,
        body: String,
    ): LyricsResult? {
        val matchedTitle = winner.optString("title", winner.optString("name", "")).trim()
        val matchedArtist = winner.optString("artist", winner.optString("artistName", "")).trim()
        val matchedDur = winner.optDouble("duration", -1.0).takeIf { it > 0.0 }

        val obj = runCatching { JSONObject(body) }.getOrNull()
        val rawLrc =
            obj?.let {
                it
                    .optString("lrc", "")
                    .ifBlank { it.optString("lyrics", "") }
                    .ifBlank { it.optString("content", "") }
                    .ifBlank { it.optString("data", "") }
            } ?: body

        if (rawLrc.isNotBlank()) {
            val unescaped =
                QrcParser.decodeEntities(
                    rawLrc
                        .replace("<br/>", "\n")
                        .replace("<br />", "\n")
                        .replace("<br>", "\n"),
                )
            val (syncType, lines) = LrcParser.parse(unescaped)
            if (lines.isNotEmpty()) {
                return ProviderHttpSupport.buildSuccessResult(
                    providerId = id,
                    track = track,
                    syncType = syncType,
                    lines = lines,
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedDurationSeconds = matchedDur,
                )
            }
        }

        val linesArray = obj?.optJSONArray("lines") ?: return null
        val parsedLines = ArrayList<LyricLine>(linesArray.length())
        for (i in 0 until linesArray.length()) {
            val lineObj = linesArray.optJSONObject(i) ?: continue
            val text = QrcParser.decodeEntities(lineObj.optString("text", "")).trim()
            if (text.isEmpty()) continue
            val startMs =
                when {
                    lineObj.has("startMs") && !lineObj.isNull("startMs") ->
                        lineObj.optLong("startMs", -1L).takeIf {
                            it >=
                                0L
                        }
                    lineObj.has("time") && !lineObj.isNull("time") -> {
                        val t = lineObj.opt("time")
                        when (t) {
                            is Number -> LyricsTimestamps.parseTimestampMs(t.toDouble())
                            is String -> LyricsTimestamps.parseTimestampMs(t)
                            else -> null
                        }
                    }
                    else -> null
                }
            parsedLines += LyricLine(text = text, startMs = startMs)
        }
        if (parsedLines.isEmpty()) return null
        val syncType = if (parsedLines.any { it.startMs != null }) SyncType.LINE else SyncType.PLAIN
        return ProviderHttpSupport.buildSuccessResult(
            providerId = id,
            track = track,
            syncType = syncType,
            lines = parsedLines,
            matchedTitle = matchedTitle,
            matchedArtist = matchedArtist,
            matchedDurationSeconds = matchedDur,
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.megalobiz.com/api/public/v1"
    }
}

/**
 * Port of Python `genius.py`: searches `/api/search/multi` and scrapes
 * `data-lyrics-container="true"` / `div.lyrics` from the matched song page.
 * Marked [LyricsProviderId.isScrapeFallback] so it only fires if non-scrape providers miss.
 */
internal class GeniusLyricsProvider(
    private val httpClient: LyricsHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : LyricsProvider {
    override val id: LyricsProviderId = LyricsProviderId.GENIUS

    private val searchHeaders =
        mapOf(
            "Accept" to "application/json,text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
        )
    private val pageHeaders =
        mapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,application/json,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
        )

    override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
        val queries = buildSearchQueries(track)
        if (queries.isEmpty()) return ProviderAttempt.Miss(id)

        val expectedTitle =
            LyricsTextNormalizer
                .cleanTitleForSearch(track.title)
                .ifEmpty { track.title.trim() }
        val expectedArtist = track.primaryArtist().trim()

        for (query in queries) {
            val searchUrl =
                ProviderHttpSupport.buildQueryUrl(
                    "$baseUrl/api/search/multi",
                    listOf("q" to query),
                )
            val searchResp =
                httpClient.get(
                    url = searchUrl,
                    headers = searchHeaders,
                    userAgent = GENIUS_USER_AGENT,
                )
            if (searchResp !is LyricsHttpResponse.Success) {
                val mapped = ProviderHttpSupport.toFailureOrMiss(id, searchResp)
                if (mapped is ProviderAttempt.Failure) return mapped
                continue
            }

            val winner = pickBestSongHit(expectedTitle, expectedArtist, searchResp.body) ?: continue
            val songUrl = resolveSongUrl(winner) ?: continue

            val pageResp =
                httpClient.get(
                    url = songUrl,
                    headers = pageHeaders,
                    userAgent = GENIUS_USER_AGENT,
                )
            if (pageResp !is LyricsHttpResponse.Success) {
                val mapped = ProviderHttpSupport.toFailureOrMiss(id, pageResp)
                if (mapped is ProviderAttempt.Failure) return mapped
                continue
            }

            val lines = GeniusHtmlParser.parseHtml(pageResp.body) ?: continue
            if (lines.none { it.text.isNotBlank() }) continue

            val matchedTitle = winner.optString("title", "").trim()
            val matchedArtist =
                winner
                    .optJSONObject("primary_artist")
                    ?.optString("name", "")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: winner.optString("artist_names", "").trim()

            return ProviderAttempt.Hit(
                provider = id,
                result =
                    ProviderHttpSupport.buildSuccessResult(
                        providerId = id,
                        track = track,
                        syncType = SyncType.PLAIN,
                        lines = lines,
                        matchedTitle = matchedTitle,
                        matchedArtist = matchedArtist,
                    ),
            )
        }
        return ProviderAttempt.Miss(id)
    }

    internal fun buildSearchQueries(track: LyricsTrack): List<String> {
        val rawTitle = track.title.trim()
        val cleanTitle = LyricsTextNormalizer.cleanTitleForSearch(rawTitle).ifEmpty { rawTitle }
        val artist = track.primaryArtist().trim()
        if (cleanTitle.isEmpty()) return emptyList()

        val splitTitle =
            SEPARATOR_SPLIT
                .split(cleanTitle)
                .firstOrNull()
                ?.trim()
                .orEmpty()
        val out = LinkedHashSet<String>()
        if (artist.isNotEmpty()) {
            out += "$cleanTitle $artist"
            if (splitTitle.isNotEmpty() && splitTitle != cleanTitle) {
                out += "$splitTitle $artist"
            }
        } else {
            out += cleanTitle
            if (splitTitle.isNotEmpty() && splitTitle != cleanTitle) {
                out += splitTitle
            }
        }
        return out.toList()
    }

    private fun pickBestSongHit(
        expectedTitle: String,
        expectedArtist: String,
        body: String,
    ): JSONObject? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val sections = root.optJSONObject("response")?.optJSONArray("sections") ?: return null
        val hits = ArrayList<JSONObject>()
        for (i in 0 until sections.length()) {
            val sec = sections.optJSONObject(i) ?: continue
            val secType = sec.optString("type", "")
            if (secType != "top_hit" && secType != "song") continue
            val secHits = sec.optJSONArray("hits") ?: continue
            for (j in 0 until secHits.length()) {
                val hit = secHits.optJSONObject(j) ?: continue
                if (hit.optString("type", "") != "song") continue
                hit.optJSONObject("result")?.let { hits += it }
            }
        }

        val normExpTitle = LyricsTextNormalizer.normalizeText(expectedTitle)
        val normExpArtist = LyricsTextNormalizer.normalizeText(expectedArtist)

        var bestResult: JSONObject? = null
        var bestScore = Int.MIN_VALUE

        for (res in hits) {
            val candTitle = res.optString("title", "").trim()
            val candUrl = res.optString("url", "").trim()
            if (candTitle.isEmpty()) continue
            val candArtist =
                res
                    .optJSONObject("primary_artist")
                    ?.optString("name", "")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: res.optString("artist_names", "").trim()

            val titleSim = LyricsTextNormalizer.computeSimilarity(expectedTitle, candTitle)
            if (titleSim < 0.45) continue

            val artistSim =
                if (normExpArtist.isEmpty()) {
                    1.0
                } else {
                    maxOf(
                        LyricsTextNormalizer.computeSimilarity(expectedArtist, candArtist),
                        LyricsTextNormalizer.computeSimilarity(expectedArtist, res.optString("artist_names", "")),
                    )
                }
            if (normExpArtist.isNotEmpty() && artistSim < 0.40) continue

            var score = 0
            val normCandTitle = LyricsTextNormalizer.normalizeText(candTitle)
            if (normCandTitle == normExpTitle) {
                score += 50
            } else if (titleSim >= 0.70) {
                score += 25
            }

            if (normExpArtist.isEmpty()) {
                score += 20
            } else {
                val normCandArtist = LyricsTextNormalizer.normalizeText(candArtist)
                if (normCandArtist == normExpArtist) {
                    score += 40
                } else if (artistSim >= 0.65) {
                    score += 20
                }
            }

            val lowerTitle = candTitle.lowercase(Locale.ROOT)
            val lowerUrl = candUrl.lowercase(Locale.ROOT)
            val expLower = expectedTitle.lowercase(Locale.ROOT)
            for (bad in JUNK_PAGE_TOKENS) {
                if ((lowerTitle.contains(bad) || lowerUrl.contains(bad)) && !expLower.contains(bad)) {
                    score -= 60
                }
            }

            if (score >= 40 && score > bestScore) {
                bestScore = score
                bestResult = res
            }
        }
        return bestResult
    }

    private fun resolveSongUrl(songResult: JSONObject): String? {
        val rawUrl = songResult.optString("url", "").trim()
        val path = songResult.optString("path", "").trim()
        return when {
            rawUrl.startsWith(baseUrl) -> rawUrl
            path.startsWith("/") -> "$baseUrl$path"
            rawUrl.startsWith("https://genius.com/") -> rawUrl
            else -> null
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://genius.com"
        const val GENIUS_USER_AGENT = "ANSImuz"
        private val SEPARATOR_SPLIT = Regex("""\s+(?:/|\||-)\s+""")
        private val JUNK_PAGE_TOKENS =
            listOf(
                "translation",
                "traduction",
                "traduccion",
                "tracklist",
                "album art",
                "cover art",
                "review",
                "interview",
                "romanized",
            )
    }
}
