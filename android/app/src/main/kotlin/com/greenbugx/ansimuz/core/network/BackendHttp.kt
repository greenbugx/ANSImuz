package com.greenbugx.ansimuz.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.yield
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Structured, sanitized failure raised by the shared [BackendHttp] scheduler.
 * Messages never contain request URLs, cookies or signed media URLs.
 */
class BackendHttpException(
    val kind: Kind,
    message: String,
    val statusCode: Int? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    enum class Kind {
        NETWORK,
        TIMEOUT,
        RATE_LIMITED,
        SERVER_ERROR,
        RESPONSE_TOO_LARGE,
        NOT_FOUND,
        UNAUTHORIZED,
        MALFORMED,
        CANCELLED,
    }
}

/**
 * Redacted request counters. Only aggregate numbers leave this class; request
 * URLs and headers stay private so no identity or session material is logged.
 */
class BackendHttpMetrics {
    val requestCount = AtomicLong()
    val successCount = AtomicLong()
    val failureCount = AtomicLong()
    val retryCount = AtomicLong()
    val rateLimitCount = AtomicLong()
    val cooldownCount = AtomicLong()
    val singleFlightJoined = AtomicLong()
    val cacheHits = AtomicLong()
    val staleCacheHits = AtomicLong()
    val cacheMisses = AtomicLong()
    private val latencyTotalMs = AtomicLong()
    private val statusCounts = ConcurrentHashMap<Int, AtomicLong>()

    fun recordLatency(ms: Long) {
        latencyTotalMs.addAndGet(ms)
    }

    /** Records a bounded HTTP status code histogram (codes outside 100..599 are ignored). */
    fun recordStatus(code: Int) {
        if (code !in 100..599) return
        statusCounts.computeIfAbsent(code) { AtomicLong() }.incrementAndGet()
    }

    fun statusSummary(): String =
        statusCounts.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value.get()}" }

    val averageLatencyMs: Long
        get() {
            val done = successCount.get() + failureCount.get()
            return if (done == 0L) 0L else latencyTotalMs.get() / done
        }
}

/**
 * Small shared HTTP scheduler for every non-playback backend call.
 *
 * Design rules:
 * - Bounded concurrency ([maxConcurrent]) so Home never fans out a request per card.
 * - Single-flight: identical requests share one in-flight call.
 * - Timeouts, a maximum response size, and capped retries with jitter.
 * - HTTP 429 respects `Retry-After` and opens a per-service cooldown instead of
 *   retrying immediately.
 * - Never logs or stores signed stream URLs, cookies or tokens.
 */
class BackendHttp(
    val metrics: BackendHttpMetrics = BackendHttpMetrics(),
    maxConcurrent: Int = 4,
    clientOverride: HttpClient? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val ownsClient = clientOverride == null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(maxConcurrent)
    private val inFlight = ConcurrentHashMap<String, Deferred<Any?>>()
    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

    private val client: HttpClient =
        clientOverride ?: HttpClient(OkHttp) {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
                socketTimeoutMillis = SOCKET_TIMEOUT_MS
            }
        }

    /** The Ktor client handed to the InnerTube and cipher layers. */
    val httpClient: HttpClient get() = client

    fun isCoolingDown(
        service: String,
        nowMs: Long = clock(),
    ): Boolean = (cooldownUntilMs[service] ?: 0L) > nowMs

    /**
     * Runs one de-duplicated request. [key] must identify the logical resource
     * (service plus normalized query), never contain secrets.
     */
    suspend fun <T> singleFlight(
        key: String,
        block: suspend () -> T,
    ): T {
        @Suppress("UNCHECKED_CAST")
        val existing = inFlight[key] as? Deferred<T>
        if (existing != null) {
            metrics.singleFlightJoined.incrementAndGet()
            return existing.await()
        }
        val created =
            scope.async(start = CoroutineStart.LAZY) {
                block()
            }

        @Suppress("UNCHECKED_CAST")
        val previous = inFlight.putIfAbsent(key, created as Deferred<Any?>)
        if (previous != null) {
            created.cancel()
            metrics.singleFlightJoined.incrementAndGet()
            @Suppress("UNCHECKED_CAST")
            return (previous as Deferred<T>).await()
        }
        created.invokeOnCompletion { inFlight.remove(key, created) }
        created.start()
        return created.await()
    }

    suspend fun getText(
        url: String,
        service: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = MAX_RESPONSE_BYTES,
    ): String =
        request(url, service, headers, maxBytes) { currentUrl, currentHeaders ->
            client.get(currentUrl) {
                currentHeaders.forEach { (name, value) -> header(name, value) }
            }
        }

    suspend fun postJson(
        url: String,
        body: String,
        service: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = MAX_RESPONSE_BYTES,
    ): String =
        request(url, service, headers, maxBytes) { currentUrl, currentHeaders ->
            client.post(currentUrl) {
                currentHeaders.forEach { (name, value) -> header(name, value) }
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

    private suspend fun request(
        url: String,
        service: String,
        headers: Map<String, String>,
        maxBytes: Int,
        call: suspend (String, Map<String, String>) -> HttpResponse,
    ): String {
        if (isCoolingDown(service)) {
            throw BackendHttpException(
                BackendHttpException.Kind.RATE_LIMITED,
                "$service is cooling down after rate limiting.",
                statusCode = 429,
            )
        }
        var attempt = 0
        var lastError: BackendHttpException? = null
        while (attempt <= MAX_RETRIES) {
            if (attempt > 0) {
                metrics.retryCount.incrementAndGet()
                sleeper(backoffMs(attempt))
            }
            val startedAt = clock()
            try {
                val response =
                    permits.withPermit {
                        metrics.requestCount.incrementAndGet()
                        call(url, headers)
                    }
                val status = response.status
                metrics.recordStatus(status.value)
                metrics.recordLatency((clock() - startedAt).coerceAtLeast(0L))
                when {
                    status.value in 200..299 -> {
                        val text =
                            try {
                                readBoundedBody(response, service, maxBytes)
                            } catch (tooLarge: BackendHttpException) {
                                if (tooLarge.kind == BackendHttpException.Kind.RESPONSE_TOO_LARGE) {
                                    metrics.failureCount.incrementAndGet()
                                }
                                throw tooLarge
                            }
                        metrics.successCount.incrementAndGet()
                        return text
                    }
                    status == HttpStatusCode.TooManyRequests -> {
                        metrics.rateLimitCount.incrementAndGet()
                        metrics.failureCount.incrementAndGet()
                        openCooldown(service, response)
                        throw BackendHttpException(
                            BackendHttpException.Kind.RATE_LIMITED,
                            "$service rejected the request with HTTP 429.",
                            statusCode = 429,
                        )
                    }
                    status == HttpStatusCode.NotFound -> {
                        metrics.failureCount.incrementAndGet()
                        throw BackendHttpException(
                            BackendHttpException.Kind.NOT_FOUND,
                            "$service resource was not found.",
                            statusCode = 404,
                        )
                    }
                    status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden -> {
                        metrics.failureCount.incrementAndGet()
                        throw BackendHttpException(
                            BackendHttpException.Kind.UNAUTHORIZED,
                            "$service rejected the request as unauthenticated.",
                            statusCode = status.value,
                        )
                    }
                    status.value >= 500 -> {
                        throw BackendHttpException(
                            BackendHttpException.Kind.SERVER_ERROR,
                            "$service returned HTTP ${status.value}.",
                            statusCode = status.value,
                        )
                    }
                    else -> {
                        metrics.failureCount.incrementAndGet()
                        throw BackendHttpException(
                            BackendHttpException.Kind.MALFORMED,
                            "$service returned HTTP ${status.value}.",
                            statusCode = status.value,
                        )
                    }
                }
            } catch (error: BackendHttpException) {
                lastError = error
                if (error.kind == BackendHttpException.Kind.CANCELLED) throw error
                if (error.kind == BackendHttpException.Kind.RATE_LIMITED ||
                    error.kind == BackendHttpException.Kind.RESPONSE_TOO_LARGE ||
                    error.kind == BackendHttpException.Kind.NOT_FOUND ||
                    error.kind == BackendHttpException.Kind.UNAUTHORIZED ||
                    error.kind == BackendHttpException.Kind.MALFORMED
                ) {
                    throw error
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                val kind =
                    if (throwable.isTimeout()) {
                        BackendHttpException.Kind.TIMEOUT
                    } else {
                        BackendHttpException.Kind.NETWORK
                    }
                lastError =
                    BackendHttpException(
                        kind,
                        "$service request failed: ${throwable::class.java.simpleName}.",
                        cause = throwable,
                    )
            }
            attempt++
        }
        metrics.failureCount.incrementAndGet()
        throw lastError ?: BackendHttpException(
            BackendHttpException.Kind.NETWORK,
            "$service request failed.",
        )
    }

    /**
     * Reads a response body incrementally and aborts as soon as the UTF-8 byte
     * limit is crossed, so oversized payloads are never buffered in full.
     */
    private suspend fun readBoundedBody(
        response: HttpResponse,
        service: String,
        maxBytes: Int,
    ): String {
        val limit = maxBytes.coerceAtLeast(0)
        val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > limit) {
            throw BackendHttpException(
                BackendHttpException.Kind.RESPONSE_TOO_LARGE,
                "$service response exceeded the size limit.",
            )
        }
        val channel = response.bodyAsChannel()
        val output = ByteArrayOutputStream(minOf(limit, 8_192).coerceAtLeast(64))
        val buffer = ByteArray(8_192)
        var total = 0
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read == 0) {
                yield()
                continue
            }
            total += read
            if (total > limit) {
                throw BackendHttpException(
                    BackendHttpException.Kind.RESPONSE_TOO_LARGE,
                    "$service response exceeded the size limit.",
                )
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun Throwable.isTimeout(): Boolean =
        this is HttpRequestTimeoutException ||
            this is SocketTimeoutException ||
            this is TimeoutException ||
            this::class.java.simpleName.contains("Timeout", ignoreCase = true)

    private fun openCooldown(
        service: String,
        response: HttpResponse,
    ) {
        val now = clock()
        val retryAfter = response.headers[HttpHeaders.RetryAfter]
        val waitMs = parseRetryAfterMs(retryAfter, now) ?: DEFAULT_COOLDOWN_MS
        cooldownUntilMs[service] = now + waitMs.coerceIn(0L, MAX_COOLDOWN_MS)
        metrics.cooldownCount.incrementAndGet()
    }

    private fun parseRetryAfterMs(
        raw: String?,
        nowMs: Long,
    ): Long? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        value.toLongOrNull()?.let { seconds ->
            return (seconds.coerceAtLeast(0L) * 1000L).coerceAtMost(MAX_COOLDOWN_MS)
        }
        // HTTP-date uses RFC 1123 IMF-fixdate plus the two obsolete formats.
        // Parsed with java.text so it works on minSdk 24 without desugaring.
        val formats =
            arrayOf(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy",
            )
        for (pattern in formats) {
            try {
                val format =
                    SimpleDateFormat(pattern, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("GMT")
                        isLenient = false
                    }
                val targetMs = format.parse(value)?.time ?: continue
                return (targetMs - nowMs).coerceIn(0L, MAX_COOLDOWN_MS)
            } catch (_: ParseException) {
                // Try the next HTTP-date format.
            }
        }
        return null
    }

    private fun backoffMs(attempt: Int): Long {
        val base = BASE_BACKOFF_MS shl (attempt - 1).coerceIn(0, 4)
        val jitter = Random.nextLong(0, base / 2 + 1)
        return (base + jitter).coerceAtMost(MAX_BACKOFF_MS)
    }

    fun close() {
        inFlight.values.forEach { it.cancel() }
        inFlight.clear()
        scope.cancel()
        if (ownsClient) client.close()
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 3_000_000
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val REQUEST_TIMEOUT_MS = 25_000L
        private const val SOCKET_TIMEOUT_MS = 20_000L
        private const val MAX_RETRIES = 2
        private const val BASE_BACKOFF_MS = 500L
        private const val MAX_BACKOFF_MS = 8_000L
        private const val DEFAULT_COOLDOWN_MS = 60_000L
        private const val MAX_COOLDOWN_MS = 15L * 60L * 1000L
    }
}
