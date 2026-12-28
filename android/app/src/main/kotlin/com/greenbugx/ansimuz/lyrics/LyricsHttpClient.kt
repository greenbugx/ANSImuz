package com.greenbugx.ansimuz.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.net.SocketTimeoutException as JavaSocketTimeoutException

/**
 * Outcome of a single bounded HTTP GET request for a lyrics provider.
 */
internal sealed interface LyricsHttpResponse {
    data class Success(
        val statusCode: Int,
        val body: String,
    ) : LyricsHttpResponse

    data class HttpError(
        val statusCode: Int,
        val retryAfterMs: Long? = null,
        val bodyPreview: String = "",
    ) : LyricsHttpResponse

    data class TransportFailure(
        val kind: ProviderAttempt.FailureKind,
        val message: String,
    ) : LyricsHttpResponse
}

/**
 * Shared Ktor HTTP client for all lyrics providers.
 *
 * Enforces the 3s connect / 6s call timeout, zero automatic retries, bounded
 * payload reading, structured cancellation (canceling in-flight OkHttp calls),
 * and a global [Semaphore] limiting concurrent active HTTP requests to [maxConcurrentRequests].
 */
internal class LyricsHttpClient(
    engine: HttpClientEngine? = null,
    private val maxConcurrentRequests: Int = DEFAULT_MAX_CONCURRENT_REQUESTS,
    private val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : Closeable {
    private val semaphore = Semaphore(maxConcurrentRequests.coerceAtLeast(1))

    private val client: HttpClient =
        if (engine != null) {
            HttpClient(engine) {
                expectSuccess = false
                followRedirects = true
                install(HttpTimeout) {
                    connectTimeoutMillis = CONNECT_TIMEOUT_MS
                    requestTimeoutMillis = CALL_TIMEOUT_MS
                    socketTimeoutMillis = CALL_TIMEOUT_MS
                }
            }
        } else {
            HttpClient(OkHttp) {
                expectSuccess = false
                followRedirects = true
                engine {
                    config {
                        connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        readTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        writeTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        retryOnConnectionFailure(false)
                    }
                }
                install(HttpTimeout) {
                    connectTimeoutMillis = CONNECT_TIMEOUT_MS
                    requestTimeoutMillis = CALL_TIMEOUT_MS
                    socketTimeoutMillis = CALL_TIMEOUT_MS
                }
            }
        }

    /**
     * Executes a single HTTP GET under the global concurrency semaphore.
     * Never swaps or retries automatically on timeout/429/5xx.
     */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        userAgent: String = DEFAULT_USER_AGENT,
    ): LyricsHttpResponse =
        semaphore.withPermit {
            try {
                val response =
                    client.get(url) {
                        header(HttpHeaders.UserAgent, userAgent)
                        headers.forEach { (key, value) ->
                            header(key, value)
                        }
                    }
                handleResponse(response)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: HttpRequestTimeoutException) {
                LyricsHttpResponse.TransportFailure(
                    kind = ProviderAttempt.FailureKind.TIMEOUT,
                    message = e.message ?: "Request timed out",
                )
            } catch (e: ConnectTimeoutException) {
                LyricsHttpResponse.TransportFailure(
                    kind = ProviderAttempt.FailureKind.TIMEOUT,
                    message = e.message ?: "Connect timed out",
                )
            } catch (e: SocketTimeoutException) {
                LyricsHttpResponse.TransportFailure(
                    kind = ProviderAttempt.FailureKind.TIMEOUT,
                    message = e.message ?: "Socket timed out",
                )
            } catch (e: JavaSocketTimeoutException) {
                LyricsHttpResponse.TransportFailure(
                    kind = ProviderAttempt.FailureKind.TIMEOUT,
                    message = e.message ?: "Socket timed out",
                )
            } catch (e: IOException) {
                val kind =
                    if (e.cause is JavaSocketTimeoutException) {
                        ProviderAttempt.FailureKind.TIMEOUT
                    } else {
                        ProviderAttempt.FailureKind.CONNECTION
                    }
                LyricsHttpResponse.TransportFailure(
                    kind = kind,
                    message = e.message ?: e::class.java.simpleName,
                )
            } catch (t: Throwable) {
                LyricsHttpResponse.TransportFailure(
                    kind = ProviderAttempt.FailureKind.UNEXPECTED,
                    message = t.message ?: t::class.java.simpleName,
                )
            }
        }

    private suspend fun handleResponse(response: HttpResponse): LyricsHttpResponse {
        val status = response.status.value
        val declaredLength = response.contentLength()
        if (declaredLength != null && declaredLength > maxResponseBytes) {
            return LyricsHttpResponse.TransportFailure(
                kind = ProviderAttempt.FailureKind.UNEXPECTED,
                message = "Lyrics payload exceeded byte limit ($declaredLength bytes)",
            )
        }

        val bodyText =
            readBoundedBodyText(response)
                ?: return LyricsHttpResponse.TransportFailure(
                    kind = ProviderAttempt.FailureKind.UNEXPECTED,
                    message = "Lyrics payload exceeded $maxResponseBytes byte limit",
                )

        if (status in 200..299) {
            return LyricsHttpResponse.Success(statusCode = status, body = bodyText)
        }

        val retryAfterMs =
            if (status == 429 || status in 500..599) {
                parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter], clockMs())
            } else {
                null
            }
        return LyricsHttpResponse.HttpError(
            statusCode = status,
            retryAfterMs = retryAfterMs,
            bodyPreview = bodyText.take(256),
        )
    }

    private suspend fun readBoundedBodyText(response: HttpResponse): String? {
        val channel = response.bodyAsChannel()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (!channel.isClosedForRead) {
            val read = channel.readAvailable(buffer)
            if (read <= 0) {
                if (read == -1) break
                continue
            }
            total += read
            if (total > maxResponseBytes) {
                return null
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    override fun close() {
        client.close()
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 3_000L
        const val CALL_TIMEOUT_MS = 6_000L
        const val DEFAULT_MAX_CONCURRENT_REQUESTS = 3
        const val DEFAULT_MAX_RESPONSE_BYTES = 3 * 1024 * 1024
        const val DEFAULT_USER_AGENT =
            "ANSImuz/0.2.0-beta.1 (+https://github.com/greenbugx/ANSImuz; contact: greenbugx@proton.me)"

        internal fun parseRetryAfterMs(
            headerValue: String?,
            nowMs: Long,
        ): Long? {
            val trimmed = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            trimmed.toLongOrNull()?.let { seconds ->
                return (seconds * 1000L).coerceAtLeast(0L)
            }
            return runCatching {
                val target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
                (target.toEpochMilli() - Instant.ofEpochMilli(nowMs).toEpochMilli()).coerceAtLeast(0L)
            }.getOrNull()
        }
    }
}
