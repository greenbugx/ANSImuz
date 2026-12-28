package com.greenbugx.ansimuz.lyrics

import kotlin.math.roundToLong

/**
 * Timestamp parser ported from Python `timestamps.py`.
 * Supports seconds, `ms` / `s` units, `mm:ss[.xx]`, `hh:mm:ss[.xx]`, and
 * `hh:mm:ss:frames` when [frameRate] is positive.
 */
internal object LyricsTimestamps {
    const val DEFAULT_FRAME_RATE = 30.0

    fun parseTimestampMs(
        raw: String?,
        frameRate: Double? = DEFAULT_FRAME_RATE,
    ): Long? {
        if (raw == null) return null
        var cleaned = raw.trim()
        if (cleaned.isEmpty()) return null

        cleaned = cleaned.trimStart('[', '<').trimEnd(']', '>').trim()
        if (cleaned.isEmpty()) return null

        if (cleaned.endsWith("ms")) {
            val ms = cleaned.dropLast(2).trim().toDoubleOrNull() ?: return null
            return ms.roundToLong().coerceAtLeast(0L)
        }

        if (cleaned.endsWith("s")) {
            cleaned = cleaned.dropLast(1).trim()
        }

        val parts = cleaned.split(':')
        val seconds =
            when (parts.size) {
                1 -> parts[0].toDoubleOrNull()
                2 -> {
                    val m = parts[0].toDoubleOrNull() ?: return null
                    val s = parts[1].toDoubleOrNull() ?: return null
                    m * 60.0 + s
                }
                3 -> {
                    val h = parts[0].toDoubleOrNull() ?: return null
                    val m = parts[1].toDoubleOrNull() ?: return null
                    val s = parts[2].toDoubleOrNull() ?: return null
                    h * 3600.0 + m * 60.0 + s
                }
                4 -> {
                    if (frameRate == null || frameRate <= 0.0) return null
                    val h = parts[0].toDoubleOrNull() ?: return null
                    val m = parts[1].toDoubleOrNull() ?: return null
                    val s = parts[2].toDoubleOrNull() ?: return null
                    val f = parts[3].toDoubleOrNull() ?: return null
                    h * 3600.0 + m * 60.0 + s + f / frameRate
                }
                else -> null
            } ?: return null

        return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
    }

    fun parseTimestampMs(seconds: Double?): Long? {
        if (seconds == null || !seconds.isFinite()) return null
        return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
    }
}
