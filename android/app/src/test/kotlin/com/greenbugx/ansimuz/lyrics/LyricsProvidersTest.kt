package com.greenbugx.ansimuz.lyrics

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

private val sampleSmallHoursLyricsfile =
    """
    version: '1.0'
    metadata:
      title: 'Small Hours'
      artist: 'Example Artist'
    lines:
      - text: 'Stay until'
        start_ms: 1000
        end_ms: 2200
        words:
          - text: 'Stay '
            start_ms: 1000
            end_ms: 1500
          - text: 'until'
            start_ms: 1500
            end_ms: 2200
    """.trimIndent()

class LyricsProvidersTest {
    @Test
    fun globalSemaphoreLimitsConcurrentRequestsToThree() =
        runBlocking {
            val inFlight = AtomicInteger(0)
            val maxInFlight = AtomicInteger(0)
            val engine =
                MockEngine { _ ->
                    val curr = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { prev -> maxOf(prev, curr) }
                    delay(40)
                    inFlight.decrementAndGet()
                    respond(
                        content = "ok",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Plain.toString()),
                    )
                }

            LyricsHttpClient(engine = engine, maxConcurrentRequests = 3).use { client ->
                val results =
                    (1..9)
                        .map { idx ->
                            async { client.get("https://example.com/$idx") }
                        }.awaitAll()
                assertTrue(results.all { it is LyricsHttpResponse.Success })
                assertTrue("Expected maxInFlight <= 3, saw ${maxInFlight.get()}", maxInFlight.get() <= 3)
                assertTrue(maxInFlight.get() >= 2)
            }
        }

    @Test
    fun httpClientMapsStatusCodesRetryAfterTimeoutAndConnectionFailures() =
        runBlocking {
            val engine =
                MockEngine { req ->
                    when (req.url.encodedPath) {
                        "/429" ->
                            respond(
                                content = "rate limited",
                                status = HttpStatusCode.TooManyRequests,
                                headers = headersOf(HttpHeaders.RetryAfter, "90"),
                            )
                        "/503" -> respond("down", HttpStatusCode.ServiceUnavailable)
                        "/timeout" -> throw SocketTimeoutException("read timed out")
                        "/io" -> throw IOException("reset by peer")
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val r429 = client.get("https://example.com/429") as LyricsHttpResponse.HttpError
                assertEquals(429, r429.statusCode)
                assertEquals(90_000L, r429.retryAfterMs)

                val r503 = client.get("https://example.com/503") as LyricsHttpResponse.HttpError
                assertEquals(503, r503.statusCode)

                val rTimeout = client.get("https://example.com/timeout") as LyricsHttpResponse.TransportFailure
                assertEquals(ProviderAttempt.FailureKind.TIMEOUT, rTimeout.kind)

                val rIo = client.get("https://example.com/io") as LyricsHttpResponse.TransportFailure
                assertEquals(ProviderAttempt.FailureKind.CONNECTION, rIo.kind)
            }
        }

    @Test
    fun lrcRedResolvesIsrcTtmlThenFallsBackToLrcAndSearchScoring() =
        runBlocking {
            val requestedUrls = CopyOnWriteArrayList<String>()
            val engine =
                MockEngine { req ->
                    val full = req.url.toString()
                    requestedUrls += full
                    assertEquals(LyricsHttpClient.DEFAULT_USER_AGENT, req.headers[HttpHeaders.UserAgent])
                    when {
                        full.endsWith("/s/USRC12345.json") ->
                            respond(
                                content =
                                    """{"title":"Halo","artist":"Alpha","files":""" +
                                        """{"ttml":"/s/USRC12345.ttml","lrc":"/s/USRC12345.lrc"}}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        full.endsWith("/s/USRC12345.ttml") -> respond("Not found", HttpStatusCode.NotFound)
                        full.endsWith("/s/USRC12345.lrc") ->
                            respond(
                                content = "[00:05.00]Isrc line",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Plain.toString()),
                            )
                        full.contains("/search.json") ->
                            respond(
                                content = """[
                        {"title":"Starlight (Remix)","artist":"Nova","duration":210,"files":{"ttml":"/s/REMIX.ttml"}},
                        {"title":"Starlight","artist":"Nova","album":"Night","duration":210,"files":{"ttml":"/s/GOOD.ttml"}}
                    ]""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        full.endsWith("/s/GOOD.ttml") ->
                            respond(
                                content =
                                    """<tt xmlns="http://www.w3.org/ns/ttml">""" +
                                        """<body><p begin="00:01.000" end="00:03.000">""" +
                                        """<span begin="00:01.000" end="00:02.000">Star</span> """ +
                                        """<span begin="00:02.000" end="00:03.000">light</span></p></body></tt>""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Xml.toString()),
                            )
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val provider = LrcRedLyricsProvider(client)

                val isrcAttempt =
                    provider.fetch(
                        LyricsTrack(title = "Halo", artist = "Alpha", isrc = "USRC12345"),
                    ) as ProviderAttempt.Hit
                assertEquals("lrc.red", isrcAttempt.result.source)
                assertEquals("Lyrics provided by lrc.red", isrcAttempt.result.attribution)
                assertEquals(SyncType.LINE, isrcAttempt.result.syncType)
                assertEquals(
                    "Isrc line",
                    isrcAttempt.result.lines
                        .single()
                        .text,
                )

                // Search rejects remix conflict and selects canonical Starlight TTML
                val searchAttempt =
                    provider.fetch(
                        LyricsTrack(
                            title = "Starlight (Official Video)",
                            artist = "Nova",
                            album = "Night",
                            durationMs = 210_000L,
                        ),
                    ) as ProviderAttempt.Hit
                assertEquals(SyncType.WORD, searchAttempt.result.syncType)
                assertEquals(
                    "Star light",
                    searchAttempt.result.lines
                        .single()
                        .text,
                )
                assertTrue(requestedUrls.none { it.endsWith("/s/REMIX.ttml") })
            }
        }

    @Test
    fun lyricsPlusStaggersMirrorsSoHealthyMirrorReceivesOnlyOneRequest() =
        runBlocking {
            val hitMirrors = CopyOnWriteArrayList<String>()
            val engine =
                MockEngine { req ->
                    val host = req.url.host
                    hitMirrors += host
                    when (host) {
                        "m1.example" ->
                            respond(
                                content = """{"lyrics":[{"time":1000,"duration":1500,"text":"First mirror line"}]}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> {
                            delay(200)
                            respond("missing", HttpStatusCode.NotFound)
                        }
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val provider =
                    LyricsPlusLyricsProvider(
                        httpClient = client,
                        mirrorHosts = listOf("https://m1.example", "https://m2.example", "https://m3.example"),
                        mirrorStaggerMs = 1_500L,
                    )
                val attempt = provider.fetch(LyricsTrack(title = "Dream (From \"Movie\")", artist = "Sol"))
                assertTrue(attempt is ProviderAttempt.Hit)
                assertEquals(listOf("m1.example"), hitMirrors)
                assertEquals("Lyrics provided by LyricsPlus", (attempt as ProviderAttempt.Hit).result.attribution)
            }
        }

    @Test
    fun lyricsPlusStaggerLaunchesSecondMirrorAfterSlowFirstMirrorAndPinsWinner() =
        runBlocking {
            val hitMirrors = CopyOnWriteArrayList<String>()
            val engine =
                MockEngine { req ->
                    val host = req.url.host
                    hitMirrors += host
                    when (host) {
                        "slow.example" -> {
                            delay(5_000)
                            respond("too late", HttpStatusCode.NotFound)
                        }
                        "fast2.example" ->
                            respond(
                                content = """{"lyrics":[{"time":2000,"duration":1000,"text":"Recovered line"}]}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val provider =
                    LyricsPlusLyricsProvider(
                        httpClient = client,
                        mirrorHosts =
                            listOf(
                                "https://slow.example",
                                "https://fast2.example",
                                "https://unused3.example",
                            ),
                        mirrorStaggerMs = 60L,
                    )
                val firstAttempt = provider.fetch(LyricsTrack(title = "Echo", artist = "Luna")) as ProviderAttempt.Hit
                assertEquals(
                    "Recovered line",
                    firstAttempt.result.lines
                        .single()
                        .text,
                )
                assertEquals(listOf("slow.example", "fast2.example"), hitMirrors)

                // Next fetch starts with the remembered good mirror directly.
                hitMirrors.clear()
                val secondAttempt =
                    provider.fetch(
                        LyricsTrack(title = "Echo 2", artist = "Luna"),
                    ) as ProviderAttempt.Hit
                assertEquals(listOf("fast2.example"), hitMirrors)
                assertEquals(
                    "Recovered line",
                    secondAttempt.result.lines
                        .single()
                        .text,
                )
            }
        }

    @Test
    fun lrclibPerformsExactGetThenScoredSearchSkippingInstrumental() =
        runBlocking {
            val paths = CopyOnWriteArrayList<String>()
            val engine =
                MockEngine { req ->
                    paths += "${req.url.encodedPath}?${req.url.encodedQuery}"
                    when (req.url.encodedPath) {
                        "/api/get" -> respond("missing", HttpStatusCode.NotFound)
                        "/api/search" ->
                            respond(
                                content = """[
                        {"trackName":"Night","artistName":"Dusk","duration":200,"instrumental":true,"plainLyrics":"Should skip"},
                        {"trackName":"Night","artistName":"Dusk","duration":201,"instrumental":false,"syncedLyrics":"[00:10.00]Found via search"}
                    ]""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val provider = LrclibLyricsProvider(client)
                val attempt =
                    provider.fetch(
                        LyricsTrack(
                            title = "Night (Official Video)",
                            artist = "Dusk",
                            album = "Dawn",
                            durationMs = 200_000L,
                        ),
                    ) as ProviderAttempt.Hit
                assertEquals(2, paths.size)
                assertTrue(paths[0].startsWith("/api/get?"))
                assertTrue(paths[0].contains("track_name=Night"))
                assertTrue(paths[0].contains("album_name=Dawn"))
                assertTrue(paths[0].contains("duration=200"))
                assertTrue(paths[1].startsWith("/api/search?"))
                assertEquals("Lyrics provided by LRCLIB", attempt.result.attribution)
                assertEquals(
                    "Found via search",
                    attempt.result.lines
                        .single()
                        .text,
                )
            }
        }

    @Test
    fun lrclibPrefersWordSyncedLyricsfileWhenHasWordSyncIsTrueAcrossGetAndSearch() =
        runBlocking {
            val sampleLyricsfile = sampleSmallHoursLyricsfile

            // 1) Exact /api/get hit with hasWordSync + lyricsfile
            val getEngine =
                MockEngine { req ->
                    when (req.url.encodedPath) {
                        "/api/get" ->
                            respond(
                                content =
                                    org.json
                                        .JSONObject()
                                        .apply {
                                            put("trackName", "Small Hours")
                                            put("artistName", "Example Artist")
                                            put("duration", 190)
                                            put("instrumental", false)
                                            put("hasWordSync", true)
                                            put("syncedLyrics", "[00:01.00]Stay until LRC")
                                            put("lyricsfile", sampleLyricsfile)
                                        }.toString(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> respond("unexpected", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = getEngine).use { client ->
                val provider = LrclibLyricsProvider(client)
                val attempt =
                    provider.fetch(
                        LyricsTrack(title = "Small Hours", artist = "Example Artist", durationMs = 190_000L),
                    ) as ProviderAttempt.Hit
                assertEquals(SyncType.WORD, attempt.result.syncType)
                assertEquals("Lyrics provided by LRCLIB", attempt.result.attribution)
                assertEquals(
                    2,
                    attempt.result.lines
                        .single()
                        .words.size,
                )
                assertEquals(
                    1000L,
                    attempt.result.lines
                        .single()
                        .words[0]
                        .startMs,
                )
                assertEquals(
                    2200L,
                    attempt.result.lines
                        .single()
                        .words[1]
                        .endMs,
                )
            }

            // 2) Scored /api/search selects candidate with hasWordSync + lyricsfile even when syncedLyrics/plainLyrics are null
            val searchEngine =
                MockEngine { req ->
                    when (req.url.encodedPath) {
                        "/api/get" -> respond("missing", HttpStatusCode.NotFound)
                        "/api/search" ->
                            respond(
                                content =
                                    org.json
                                        .JSONArray()
                                        .apply {
                                            put(
                                                org.json.JSONObject().apply {
                                                    put("trackName", "Small Hours")
                                                    put("artistName", "Example Artist")
                                                    put("duration", 190)
                                                    put("instrumental", false)
                                                    put("hasWordSync", false)
                                                    put("syncedLyrics", "[00:01.00]Line only version")
                                                },
                                            )
                                            put(
                                                org.json.JSONObject().apply {
                                                    put("trackName", "Small Hours")
                                                    put("artistName", "Example Artist")
                                                    put("duration", 190)
                                                    put("instrumental", false)
                                                    put("hasWordSync", true)
                                                    put("syncedLyrics", org.json.JSONObject.NULL)
                                                    put("plainLyrics", org.json.JSONObject.NULL)
                                                    put("lyricsfile", sampleLyricsfile)
                                                },
                                            )
                                        }.toString(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = searchEngine).use { client ->
                val provider = LrclibLyricsProvider(client)
                val attempt =
                    provider.fetch(
                        LyricsTrack(title = "Small Hours", artist = "Example Artist", durationMs = 190_000L),
                    ) as ProviderAttempt.Hit
                assertEquals(SyncType.WORD, attempt.result.syncType)
                assertEquals(
                    "Stay until",
                    attempt.result.lines
                        .single()
                        .text,
                )
            }
        }

    @Test
    fun lrclibFallsBackToSyncedLrcWhenLyricsfileIsBrokenOrUntimed() =
        runBlocking {
            val engine =
                MockEngine { req ->
                    when (req.url.encodedPath) {
                        "/api/get" ->
                            respond(
                                content =
                                    org.json
                                        .JSONObject()
                                        .apply {
                                            put("trackName", "Broken Yaml Song")
                                            put("artistName", "Tester")
                                            put("duration", 180)
                                            put("instrumental", false)
                                            put("hasWordSync", true)
                                            put("lyricsfile", "broken: [[[not a valid lines section")
                                            put("syncedLyrics", "[00:12.00]Recovered line from synced LRC")
                                            put("plainLyrics", "Recovered plain")
                                        }.toString(),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> respond("unexpected", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val provider = LrclibLyricsProvider(client)
                val attempt =
                    provider.fetch(
                        LyricsTrack(title = "Broken Yaml Song", artist = "Tester", durationMs = 180_000L),
                    ) as ProviderAttempt.Hit
                assertEquals(SyncType.LINE, attempt.result.syncType)
                assertEquals(
                    "Recovered line from synced LRC",
                    attempt.result.lines
                        .single()
                        .text,
                )
                assertEquals(
                    12_000L,
                    attempt.result.lines
                        .single()
                        .startMs,
                )
            }
        }

    @Test
    fun betterLyricsFallsBackFrom401ToQqQrc() =
        runBlocking {
            val paths = CopyOnWriteArrayList<String>()
            val engine =
                MockEngine { req ->
                    paths += "${req.url.encodedPath}?${req.url.encodedQuery}"
                    when (req.url.encodedPath) {
                        "/getLyrics" -> respond("unauthorized", HttpStatusCode.Unauthorized)
                        "/qq/getLyrics" ->
                            respond(
                                content = """{"lyrics":"[1000,2000]Word(1000,500) two(1500,500)"}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val provider = BetterLyricsProvider(client)
                val attempt =
                    provider.fetch(
                        LyricsTrack(title = "Pulse", artist = "Aria", album = "Core", durationMs = 180_000L),
                    ) as ProviderAttempt.Hit
                assertEquals(2, paths.size)
                assertTrue(paths[0].startsWith("/getLyrics?"))
                assertTrue(paths[0].contains("s=Pulse"))
                assertTrue(paths[0].contains("a=Aria"))
                assertEquals("BetterLyrics (QQ)", attempt.result.source)
                assertEquals("Lyrics provided by BetterLyrics", attempt.result.attribution)
                assertEquals(SyncType.WORD, attempt.result.syncType)
            }
        }

    @Test
    fun megalobizAndGeniusResolveWithExactParametersHeadersAndFiltering() =
        runBlocking {
            val engine =
                MockEngine { req ->
                    when {
                        req.url.host == "api.megalobiz.com" && req.url.encodedPath.endsWith("/search") ->
                            respond(
                                content = """{"results":[
                        {"id":"11","title":"Skyline (Cover)","artist":"Other","duration":200,"score":0.8},
                        {"id":"42","title":"Skyline","artist":"Echo","duration":180,"score":0.95}
                    ]}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        req.url.host == "api.megalobiz.com" && req.url.encodedPath.endsWith("/lrc/42") ->
                            respond(
                                content = """{"lrc":"[00:05.00]Rock &amp; Roll"}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        req.url.host == "genius.com" && req.url.encodedPath == "/api/search/multi" -> {
                            assertEquals(GeniusLyricsProvider.GENIUS_USER_AGENT, req.headers[HttpHeaders.UserAgent])
                            respond(
                                content = """{"response":{"sections":[{"type":"song","hits":[
                            {"type":"song","result":{"title":"River (Spanish Translation)","url":"https://genius.com/x-translation","primary_artist":{"name":"Flow"}}},
                            {"type":"song","result":{"title":"River","url":"https://genius.com/Flow-river-lyrics","primary_artist":{"name":"Flow"}}}
                        ]}]}}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                        req.url.host == "genius.com" && req.url.encodedPath == "/Flow-river-lyrics" -> {
                            assertEquals(GeniusLyricsProvider.GENIUS_USER_AGENT, req.headers[HttpHeaders.UserAgent])
                            respond(
                                content =
                                    """<div data-lyrics-container="true">[Chorus]<br/>""" +
                                        """Crystal water 12Embed</div>""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Html.toString()),
                            )
                        }
                        else -> respond("missing", HttpStatusCode.NotFound)
                    }
                }

            LyricsHttpClient(engine = engine).use { client ->
                val megalobiz = MegalobizLyricsProvider(client)
                val mHit =
                    megalobiz.fetch(
                        LyricsTrack(title = "Skyline", artist = "Echo", durationMs = 180_000L),
                    ) as ProviderAttempt.Hit
                assertEquals(
                    "Rock & Roll",
                    mHit.result.lines
                        .single()
                        .text,
                )
                assertEquals("Lyrics provided by Megalobiz", mHit.result.attribution)

                val genius = GeniusLyricsProvider(client)
                val gHit = genius.fetch(LyricsTrack(title = "River", artist = "Flow")) as ProviderAttempt.Hit
                assertEquals(SyncType.PLAIN, gHit.result.syncType)
                assertEquals("Lyrics provided by Genius", gHit.result.attribution)
                assertEquals(listOf("[Chorus]", "Crystal water"), gHit.result.lines.map { it.text })
            }
        }
}
