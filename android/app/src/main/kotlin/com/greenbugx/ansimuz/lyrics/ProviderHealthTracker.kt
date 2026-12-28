package com.greenbugx.ansimuz.lyrics

import java.util.EnumMap

/**
 * Per-provider circuit breaker ported from Python `ProviderHealthTracker`.
 *
 * Rules:
 * - Clean misses (404 / empty match) are NOT failures and clear consecutive error streaks.
 * - HTTP 429 triggers an immediate backoff starting at 60s and doubling up to 180s,
 *   respecting `Retry-After` when present.
 * - Two consecutive timeouts, connection errors, or 5xx responses trigger a backoff starting
 *   at 30s and doubling up to 180s.
 * - Any success resets consecutive failures and clears active backoff.
 */
internal class ProviderHealthTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class ProviderState(
        var consecutiveFailures: Int = 0,
        var backoffUntilMs: Long = 0L,
    )

    private val lock = Any()
    private val states = EnumMap<LyricsProviderId, ProviderState>(LyricsProviderId::class.java)

    fun isInBackoff(provider: LyricsProviderId): Boolean = remainingBackoffMs(provider) > 0L

    fun remainingBackoffMs(provider: LyricsProviderId): Long {
        val now = clockMs()
        return synchronized(lock) {
            val state = states[provider] ?: return@synchronized 0L
            (state.backoffUntilMs - now).coerceAtLeast(0L)
        }
    }

    fun consecutiveFailures(provider: LyricsProviderId): Int =
        synchronized(lock) { states[provider]?.consecutiveFailures ?: 0 }

    fun recordSuccess(provider: LyricsProviderId) {
        synchronized(lock) {
            states[provider] = ProviderState()
        }
    }

    fun recordNotFound(provider: LyricsProviderId) {
        synchronized(lock) {
            val state = states.getOrPut(provider) { ProviderState() }
            state.consecutiveFailures = 0
        }
    }

    fun recordFailure(
        provider: LyricsProviderId,
        kind: ProviderAttempt.FailureKind,
        retryAfterMs: Long? = null,
    ) {
        val now = clockMs()
        synchronized(lock) {
            val state = states.getOrPut(provider) { ProviderState() }
            state.consecutiveFailures += 1
            val failures = state.consecutiveFailures

            val backoffMs =
                when (kind) {
                    ProviderAttempt.FailureKind.RATE_LIMITED -> {
                        val shift = (failures - 1).coerceIn(0, 4)
                        val exp = (RATE_LIMIT_BASE_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
                        if (retryAfterMs != null && retryAfterMs > 0L) {
                            maxOf(exp, retryAfterMs)
                        } else {
                            exp
                        }
                    }

                    ProviderAttempt.FailureKind.TIMEOUT,
                    ProviderAttempt.FailureKind.CONNECTION,
                    ProviderAttempt.FailureKind.SERVER_ERROR,
                    -> {
                        if (failures >= TRANSIENT_FAILURE_THRESHOLD) {
                            val shift = (failures - TRANSIENT_FAILURE_THRESHOLD).coerceIn(0, 4)
                            (TRANSIENT_BASE_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
                        } else {
                            0L
                        }
                    }

                    ProviderAttempt.FailureKind.UNEXPECTED -> 0L
                }

            if (backoffMs > 0L) {
                state.backoffUntilMs = maxOf(state.backoffUntilMs, now + backoffMs)
            }
        }
    }

    fun recordAttempt(attempt: ProviderAttempt) {
        when (attempt) {
            is ProviderAttempt.Hit -> recordSuccess(attempt.provider)
            is ProviderAttempt.Miss -> recordNotFound(attempt.provider)
            is ProviderAttempt.Failure ->
                recordFailure(
                    provider = attempt.provider,
                    kind = attempt.kind,
                    retryAfterMs = attempt.retryAfterMs,
                )
            is ProviderAttempt.SkippedBackoff -> Unit
        }
    }

    companion object {
        const val RATE_LIMIT_BASE_MS = 60_000L
        const val TRANSIENT_BASE_MS = 30_000L
        const val MAX_BACKOFF_MS = 180_000L
        const val TRANSIENT_FAILURE_THRESHOLD = 2
    }
}
