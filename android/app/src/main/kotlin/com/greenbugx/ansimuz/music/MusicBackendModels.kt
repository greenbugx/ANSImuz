package com.greenbugx.ansimuz.music

import androidx.compose.runtime.Immutable

/**
 * Structured error categories reported by the native ANSImuz music backend.
 */
enum class MusicBackendErrorType {
    BACKEND_NOT_INITIALIZED,
    INVALID_URL,
    JS_RUNTIME_ERROR,
    RESOLVER_OUTDATED,
    BOT_CHECK,
    GEO_BLOCKED,
    RATE_LIMITED,
    AUTHENTICATION_ERROR,
    NETWORK_ERROR,
    STREAM_UNAVAILABLE,
    TRACK_NOT_FOUND,
    PROVIDER_ERROR,
    BRIDGE_ERROR,
}

/**
 * Exception representing a structured failure from the native ANSImuz music
 * backend or its JSON envelope validation.
 */
class MusicBackendException(
    val errorType: MusicBackendErrorType,
    message: String,
    val providerErrorName: String? = null,
    cause: Throwable? = null,
) : RuntimeException("[$errorType] $message", cause)

/**
 * Status of the hosted JavaScript challenge runtime used by the stream stack.
 */
data class JsRuntimeStatus(
    val mode: String,
    val engine: String?,
    val version: String?,
    val path: String?,
    val available: Boolean,
    val supported: Boolean,
    val selfTestPassed: Boolean,
)

/**
 * Status snapshot for the native music backend (field names keep the legacy
 * envelope shape consumed by existing UI callers).
 */
data class ResolverStatus(
    val initialized: Boolean,
    val pythonVersion: String,
    val sysPlatform: String,
    val machine: String,
    val ytdlpVersion: String,
    val ytdlpBundleAge: String?,
    val ejsVersion: String,
    val jsRuntime: JsRuntimeStatus,
)

/**
 * Redacted request, cache, probe, and cooldown counters exposed via
 * `get_debug_metrics` (never includes signed stream URLs or headers).
 */
@Immutable
data class BackendDebugMetrics(
    val metadataCacheHitsFresh: Int,
    val metadataCacheHitsStale: Int,
    val metadataCacheMisses: Int,
    val metadataSingleFlightJoined: Int,
    val metadataTransportRetries: Int,
    val metadataCooldownActive: Boolean,
    val streamCacheEntries: Int,
    val streamCacheHits: Int,
    val streamCacheMisses: Int,
    val streamSingleFlightJoined: Int,
    val probeSuccess: Int,
    val probeFail: Int,
    val cooldownStarts: Int,
    val streamCooldownActive: Boolean,
    val endpointSummary: String,
)

/**
 * Result of running the offline deterministic native backend self-test.
 */
data class SelfTestReport(
    val ytdlpVersion: String,
    val ejsVersion: String,
    val jsRuntime: String,
    val jsRuntimeEngine: String?,
    val jsRuntimeVersion: String?,
    val jsRuntimePath: String?,
    val solverOutput: String,
    val ytdlpBinaryNeeded: Boolean,
    val elapsedMs: Long,
)

/**
 * Playable audio stream metadata resolved by the native ANSImuz stream backend.
 *
 * [toString] redacts [url] and [headers] so signed stream URLs, cookies, or
 * authorization headers are not accidentally written to logs.
 */
data class ResolvedAudioStream(
    val url: String,
    val headers: Map<String, String>,
    val expiresAtEpochSeconds: Long?,
    val ext: String?,
    val audioCodec: String?,
    val audioBitrateKbps: Double?,
    val durationSeconds: Double?,
    val videoId: String?,
    val title: String?,
    val ytdlpVersion: String?,
    val jsRuntime: String?,
    val elapsedMs: Long,
    val contentLengthBytes: Long? = null,
    val rangeChunkSizeBytes: Long? = null,
    val requestedQuality: EffectiveAudioQuality? = null,
) {
    override fun toString(): String =
        "ResolvedAudioStream(videoId=$videoId, title=$title, ext=$ext, acodec=$audioCodec, " +
            "abr=$audioBitrateKbps, durationS=$durationSeconds, expiresAt=$expiresAtEpochSeconds, " +
            "requestedQuality=$requestedQuality, headerCount=${headers.size}, url=<redacted>, " +
            "ytdlpVersion=$ytdlpVersion, jsRuntime=$jsRuntime, elapsedMs=$elapsedMs)"
}
