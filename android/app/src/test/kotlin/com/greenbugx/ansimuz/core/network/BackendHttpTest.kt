package com.greenbugx.ansimuz.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class BackendHttpTest {
    private typealias Handler = suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData

    private fun mockClient(handler: Handler): HttpClient =
        HttpClient(MockEngine) {
            engine { addHandler(handler) }
        }

    @Test
    fun rateLimitObeysRetryAfterAndBlocksImmediateRetry() =
        runBlocking {
            var requests = 0
            var now = 1_000_000L
            val delays = mutableListOf<Long>()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler {
                            requests++
                            respond(
                                content = "",
                                status = HttpStatusCode.TooManyRequests,
                                headers = headersOf(HttpHeaders.RetryAfter, "120"),
                            )
                        }
                    }
                }
            val http =
                BackendHttp(
                    clientOverride = client,
                    clock = { now },
                    sleeper = { delays.add(it) },
                )

            try {
                http.getText("https://conductor.monochrome.st/v2/discover/radio?ids=x:test", "monochrome")
                fail("Expected RATE_LIMITED")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.RATE_LIMITED, e.kind)
            }
            assertEquals(1, requests)
            assertTrue("429 must never be retried immediately", delays.isEmpty())
            assertTrue(http.isCoolingDown("monochrome", now + 119_999L))
            assertFalse(http.isCoolingDown("monochrome", now + 120_001L))
            assertEquals(1L, http.metrics.rateLimitCount.get())
            assertEquals(0L, http.metrics.retryCount.get())

            // While cooling down, no request reaches the transport.
            try {
                http.getText("https://conductor.monochrome.st/v2/discover/albums?ids=x:test", "monochrome")
                fail("Expected cooldown RATE_LIMITED")
            } catch (_: BackendHttpException) {
            }
            assertEquals(1, requests)
            client.close()
        }

    @Test
    fun rateLimitAcceptsHttpDateRetryAfter() =
        runBlocking {
            val target = ZonedDateTime.parse("Thu, 24 Dec 2026 00:02:00 GMT", DateTimeFormatter.RFC_1123_DATE_TIME)
            val targetMs = target.toInstant().toEpochMilli()
            val now = targetMs - 120_000L
            val client =
                mockClient {
                    respond(
                        content = "",
                        status = HttpStatusCode.TooManyRequests,
                        headers = headersOf(HttpHeaders.RetryAfter, "Thu, 24 Dec 2026 00:02:00 GMT"),
                    )
                }
            val http = BackendHttp(clientOverride = client, clock = { now }, sleeper = { })
            try {
                http.getText("https://example.invalid/x", "monochrome")
                fail("Expected RATE_LIMITED")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.RATE_LIMITED, e.kind)
            }
            assertTrue(http.isCoolingDown("monochrome", targetMs - 1))
            assertFalse(http.isCoolingDown("monochrome", targetMs + 1))
            client.close()
        }

    @Test
    fun serverErrorsUseBoundedRetriesWithBackoff() =
        runBlocking {
            var requests = 0
            val delays = mutableListOf<Long>()
            val client =
                mockClient {
                    requests++
                    respond(
                        content = "boom",
                        status = HttpStatusCode.InternalServerError,
                    )
                }
            val http =
                BackendHttp(
                    clientOverride = client,
                    clock = { 1_000L },
                    sleeper = { delays.add(it) },
                )
            try {
                http.getText("https://example.invalid/x", "ytmusic")
                fail("Expected SERVER_ERROR")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.SERVER_ERROR, e.kind)
                assertEquals(500, e.statusCode)
            }
            assertEquals(3, requests)
            assertEquals(2, delays.size)
            assertTrue(delays.all { it in 500L..4_000L })
            assertEquals(2L, http.metrics.retryCount.get())
            assertEquals(3L, http.metrics.requestCount.get())
            assertEquals(1L, http.metrics.failureCount.get())
            assertFalse(http.isCoolingDown("ytmusic"))
            client.close()
        }

    @Test
    fun transportTimeoutIsClassifiedAndRetried() =
        runBlocking {
            var requests = 0
            val delays = mutableListOf<Long>()
            val client =
                mockClient {
                    requests++
                    throw SocketTimeoutException("simulated timeout")
                }
            val http =
                BackendHttp(
                    clientOverride = client,
                    clock = { 1_000L },
                    sleeper = { delays.add(it) },
                )
            try {
                http.getText("https://example.invalid/x", "ytmusic")
                fail("Expected TIMEOUT")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.TIMEOUT, e.kind)
            }
            assertEquals(3, requests)
            assertEquals(2, delays.size)
            assertEquals(1L, http.metrics.failureCount.get())
            client.close()
        }

    @Test
    fun responseSizeLimitRejectsOversizedBody() =
        runBlocking {
            var requests = 0
            val client =
                mockClient {
                    requests++
                    respond(
                        content = "0123456789",
                        status = HttpStatusCode.OK,
                    )
                }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            try {
                http.getText("https://example.invalid/x", "monochrome", maxBytes = 5)
                fail("Expected RESPONSE_TOO_LARGE")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.RESPONSE_TOO_LARGE, e.kind)
            }
            assertEquals("Oversized responses must not be retried", 1, requests)
            assertEquals(1L, http.metrics.failureCount.get())
            client.close()
        }

    @Test
    fun singleFlightSharesInFlightOnlyAndDoesNotCacheCompletedResults() =
        runBlocking {
            val client = HttpClient(MockEngine) { engine { addHandler { respond("ok") } } }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            var calls = 0
            val gate = CompletableDeferred<Unit>()
            val first =
                async {
                    http.singleFlight("key") {
                        calls++
                        gate.await()
                        "first"
                    }
                }
            while (calls == 0) delay(5)
            val joined =
                async {
                    http.singleFlight("key") {
                        calls++
                        "duplicate"
                    }
                }
            delay(100)
            gate.complete(Unit)
            assertEquals("first", first.await())
            assertEquals("first", joined.await())
            assertEquals(1, calls)
            assertEquals(1L, http.metrics.singleFlightJoined.get())

            delay(20)
            val next =
                http.singleFlight("key") {
                    calls++
                    "second"
                }
            assertEquals("second", next)
            assertEquals(2, calls)
            client.close()
        }

    @Test
    fun responseSizeLimitAcceptsExactBoundaryAndCountsUtf8Bytes() =
        runBlocking {
            val client =
                mockClient {
                    respond(content = "é", status = HttpStatusCode.OK)
                }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            // "é" is two UTF-8 bytes: the exact byte limit succeeds, one byte less fails.
            assertEquals("é", http.getText("https://example.invalid/x", "monochrome", maxBytes = 2))
            try {
                http.getText("https://example.invalid/x", "monochrome", maxBytes = 1)
                fail("Expected RESPONSE_TOO_LARGE for UTF-8 byte overflow")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.RESPONSE_TOO_LARGE, e.kind)
            }
            assertEquals(2L, http.metrics.requestCount.get())
            assertEquals(1L, http.metrics.successCount.get())
            assertEquals(1L, http.metrics.failureCount.get())
            client.close()
        }

    @Test
    fun declaredContentLengthAboveLimitIsRejected() =
        runBlocking {
            val client =
                mockClient {
                    respond(
                        content = "x".repeat(999),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentLength, "999"),
                    )
                }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            try {
                http.getText("https://example.invalid/x", "monochrome", maxBytes = 10)
                fail("Expected RESPONSE_TOO_LARGE for declared Content-Length")
            } catch (e: BackendHttpException) {
                assertEquals(BackendHttpException.Kind.RESPONSE_TOO_LARGE, e.kind)
            }
            assertEquals(1L, http.metrics.failureCount.get())
            assertEquals(0L, http.metrics.successCount.get())
            client.close()
        }

    @Test
    fun postJsonSendsJsonBodyAndHeaders() =
        runBlocking {
            var capturedMethod: HttpMethod? = null
            var capturedBody: String? = null
            var capturedContentType: ContentType? = null
            var capturedHeader: String? = null
            val client =
                mockClient { request ->
                    capturedMethod = request.method
                    capturedContentType = request.body.contentType
                    capturedBody = (request.body as? TextContent)?.text
                    capturedHeader = request.headers["X-Test"]
                    respond(
                        content = """{"ok":true}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            val response =
                http.postJson(
                    url = "https://example.invalid/v1/player",
                    body = """{"videoId":"abc"}""",
                    service = "ytmusic",
                    headers = mapOf("X-Test" to "1"),
                )
            assertEquals("""{"ok":true}""", response)
            assertEquals(HttpMethod.Post, capturedMethod)
            assertTrue(
                "Expected JSON content type, got $capturedContentType",
                capturedContentType?.match(ContentType.Application.Json) == true,
            )
            assertEquals("""{"videoId":"abc"}""", capturedBody)
            assertEquals("1", capturedHeader)
            client.close()
        }

    @Test
    fun cancellingSingleFlightWaiterDoesNotCancelSharedFlight() =
        runBlocking {
            val client = mockClient { respond("ok", status = HttpStatusCode.OK) }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            var calls = 0
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val first =
                async {
                    http.singleFlight("shared") {
                        calls++
                        started.complete(Unit)
                        gate.await()
                        "first"
                    }
                }
            started.await()
            val joined =
                async {
                    http.singleFlight("shared") {
                        calls++
                        "duplicate"
                    }
                }
            while (http.metrics.singleFlightJoined.get() < 1L) delay(5)
            joined.cancel()
            assertEquals(true, runCatching { joined.await() }.isFailure)
            gate.complete(Unit)
            assertEquals("first", first.await())
            assertEquals(1, calls)

            // The completed flight must be removed so a later caller runs fresh work.
            delay(20)
            assertEquals(
                "second",
                http.singleFlight("shared") {
                    calls++
                    "second"
                },
            )
            assertEquals(2, calls)
            client.close()
        }

    @Test
    fun failedSingleFlightIsRemovedSoNextCallerRetries() =
        runBlocking {
            val client = mockClient { respond("ok", status = HttpStatusCode.OK) }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            var calls = 0
            try {
                http.singleFlight("failing") {
                    calls++
                    throw IllegalStateException("simulated failure")
                }
                fail("Expected failure")
            } catch (e: IllegalStateException) {
                assertEquals("simulated failure", e.message)
            }
            assertEquals(
                "recovered",
                http.singleFlight("failing") {
                    calls++
                    "recovered"
                },
            )
            assertEquals(2, calls)
            client.close()
        }

    @Test
    fun closeCancelsInFlightWorkAndRejectsFurtherFlights() =
        runBlocking {
            val client = mockClient { respond("ok", status = HttpStatusCode.OK) }
            val http = BackendHttp(clientOverride = client, clock = { 1_000L }, sleeper = { })
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val flight =
                async {
                    http.singleFlight("closing") {
                        started.complete(Unit)
                        gate.await()
                        "never"
                    }
                }
            started.await()
            http.close()
            val outcome = runCatching { flight.await() }
            assertTrue(
                "In-flight work must be cancelled by close()",
                outcome.exceptionOrNull() is CancellationException,
            )
            assertNotNull(http.metrics)
            client.close()
        }

    @Test
    fun successReturnsBodyAndRecordsSanitizedMetrics() =
        runBlocking {
            val client =
                mockClient {
                    respond(
                        content = """{"ok":true}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val http = BackendHttp(clientOverride = client, clock = { 2_000L }, sleeper = { })
            assertEquals("""{"ok":true}""", http.getText("https://example.invalid/secret?token=abc", "monochrome"))
            assertEquals(1L, http.metrics.successCount.get())
            assertEquals(1L, http.metrics.requestCount.get())
            assertEquals(0L, http.metrics.failureCount.get())
            assertEquals("200:1", http.metrics.statusSummary())
            client.close()
        }
}
