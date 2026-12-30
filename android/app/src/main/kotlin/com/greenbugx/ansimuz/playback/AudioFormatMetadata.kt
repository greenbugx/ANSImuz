package com.greenbugx.ansimuz.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import java.util.Locale

/**
 * Coarse codec color classification used for visual badge tinting in the UI.
 * Derived strictly from the normalized codec identity, never from sample rate.
 */
enum class AudioFormatCodecGroup {
    STANDARD_LOSSY,
    MODERN_LOSSY,
    SURROUND_MULTICHANNEL,
    LOSSLESS_UNCOMPRESSED,
}

/**
 * Normalized user-facing metadata derived directly from the active Media3
 * selected audio track inside [PlaybackSnapshot].
 *
 * Intentionally never fabricates bit depth, "Lossless", or "Hi-Res" labels
 * from sample rates or container MIME types.
 */
data class AudioTrackFormatDisplay(
    val codec: String?,
    val codecGroup: AudioFormatCodecGroup?,
    val qualityLabel: String?,
    val sampleRateLabel: String?,
    val bitrateLabel: String?,
    val channelLabel: String?,
    val rawMimeType: String?,
    val badgeLabel: String?,
    val supportingDetailsLabel: String?,
)

object AudioFormatMetadata {
    private const val CHANNELS_FIVE_POINT_ONE = 6
    private const val CHANNELS_SEVEN_POINT_ONE = 8

    private val CONTAINER_MIME_TYPES =
        setOf(
            MimeTypes.AUDIO_MP4,
            MimeTypes.AUDIO_WEBM,
            MimeTypes.AUDIO_OGG,
            "audio/matroska",
            "audio/x-matroska",
        )

    /**
     * Finds the currently selected audio [Format] inside Media3 [Tracks], or
     * `null` when no audio track is selected.
     */
    fun extractSelectedAudioTrackFormat(tracks: Tracks): Format? {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (index in 0 until group.length) {
                if (group.isTrackSelected(index)) {
                    return group.getTrackFormat(index)
                }
            }
        }
        return null
    }

    /**
     * Resolves user-facing track format information from the selected Media3
     * audio track inside [playback].
     */
    fun resolve(playback: PlaybackSnapshot): AudioTrackFormatDisplay {
        val codec = normalizeCodecName(playback.detectedMimeType, playback.detectedCodecs)
        val sampleRateLabel = formatSampleRateKhz(playback.detectedSampleRateHz)
        val bitrateLabel = formatBitrateKbps(playback.detectedBitrate)
        val channelLabel = formatChannelLayout(playback.detectedChannelCount)
        val rawMime = playback.detectedMimeType?.trim()?.takeIf { it.isNotEmpty() }

        val badgeRate = sampleRateLabel?.replace(" kHz", "kHz")
        val badgeLabel =
            when {
                codec != null && badgeRate != null -> "$codec/$badgeRate"
                codec != null -> codec
                badgeRate != null -> badgeRate
                else -> null
            }
        val supporting = listOfNotNull(bitrateLabel, channelLabel).takeIf { it.isNotEmpty() }?.joinToString("/")

        return AudioTrackFormatDisplay(
            codec = codec,
            codecGroup = codecGroupForNormalizedCodec(codec),
            qualityLabel = qualityLabelForNormalizedCodec(codec),
            sampleRateLabel = sampleRateLabel,
            bitrateLabel = bitrateLabel,
            channelLabel = channelLabel,
            rawMimeType = rawMime,
            badgeLabel = badgeLabel,
            supportingDetailsLabel = supporting,
        )
    }

    fun qualityLabelForNormalizedCodec(codec: String?): String? =
        when (codec) {
            "AAC", "MP3", "Vorbis", "Opus" -> "Lossy"
            "AC-3", "E-AC-3", "DTS", "DTS-HD" -> "Lossy Surround"
            "DTS-HD MA" -> "Lossless Surround"
            "FLAC", "ALAC" -> "Lossless"
            "PCM" -> "Uncompressed"
            else -> null
        }

    fun codecGroupForNormalizedCodec(codec: String?): AudioFormatCodecGroup? =
        when (codec) {
            "AAC", "MP3", "Vorbis" -> AudioFormatCodecGroup.STANDARD_LOSSY
            "Opus" -> AudioFormatCodecGroup.MODERN_LOSSY
            "AC-3", "E-AC-3", "DTS", "DTS-HD", "DTS-HD MA" ->
                AudioFormatCodecGroup.SURROUND_MULTICHANNEL
            "FLAC", "ALAC", "PCM" -> AudioFormatCodecGroup.LOSSLESS_UNCOMPRESSED
            else -> null
        }

    /**
     * Normalizes a Media3 audio [Format.sampleMimeType] and optional supplementary
     * [Format.codecs] into a user-readable codec name (such as `"AAC"` or `"Opus"`).
     * Returns `null` when the codec cannot be identified confidently.
     */
    fun normalizeCodecName(
        mimeType: String?,
        codecs: String? = null,
    ): String? {
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (normalizedMime != null) {
            if (normalizedMime == MimeTypes.AUDIO_DTS_HD) {
                return resolveDtsHdCodec(codecs)
            }
            directCodecFromMime(normalizedMime)?.let { return it }
            if (normalizedMime !in CONTAINER_MIME_TYPES) {
                return null
            }
        }
        return normalizeFromCodecString(codecs)
    }

    private fun resolveDtsHdCodec(codecs: String?): String {
        val tokens = codecs?.split(',')?.map { it.trim().lowercase(Locale.ROOT) }.orEmpty()
        return when {
            tokens.any { it == "dtsl" || it == "dts-hd ma" || it == "dtshd_ma" } -> "DTS-HD MA"
            tokens.any { it == "dtsh" || it == "dts-hd" || it == "dtshd" } -> "DTS-HD"
            else -> "DTS"
        }
    }

    /**
     * Formats [sampleRateHz] in kHz without rounding away distinct sub-kHz
     * digits (e.g. `44100` -> `"44.1 kHz"`, `48000` -> `"48 kHz"`,
     * `22050` -> `"22.05 kHz"`). Returns `null` when non-positive or missing.
     */
    fun formatSampleRateKhz(sampleRateHz: Int?): String? {
        val hz = sampleRateHz ?: return null
        if (hz <= 0) return null
        val whole = hz / 1_000
        val rem = hz % 1_000
        return if (rem == 0) {
            "$whole kHz"
        } else {
            val frac = rem.toString().padStart(3, '0').trimEnd('0')
            "$whole.$frac kHz"
        }
    }

    /**
     * Formats a positive bitrate in bits per second as `"<kbps> kbps"`.
     */
    fun formatBitrateKbps(bitrateBps: Int?): String? {
        val bps = bitrateBps ?: return null
        if (bps <= 0) return null
        val kbps = ((bps.toLong() + 500L) / 1_000L).coerceAtLeast(1L)
        return "$kbps kbps"
    }

    /**
     * Formats a positive channel count into a readable label such as `"Mono"`,
     * `"Stereo"`, `"5.1"`, or `"<n> ch"`.
     */
    fun formatChannelLayout(channelCount: Int?): String? =
        when (channelCount) {
            null -> null
            1 -> "Mono"
            2 -> "Stereo"
            CHANNELS_FIVE_POINT_ONE -> "5.1"
            CHANNELS_SEVEN_POINT_ONE -> "7.1"
            else -> if (channelCount > 0) "$channelCount ch" else null
        }

    private fun directCodecFromMime(normalizedMime: String): String? =
        when (normalizedMime) {
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_FLAC -> "FLAC"
            MimeTypes.AUDIO_VORBIS -> "Vorbis"
            MimeTypes.AUDIO_MPEG,
            MimeTypes.AUDIO_MPEG_L1,
            MimeTypes.AUDIO_MPEG_L2,
            -> "MP3"
            MimeTypes.AUDIO_ALAC -> "ALAC"
            MimeTypes.AUDIO_AC3 -> "AC-3"
            MimeTypes.AUDIO_E_AC3,
            MimeTypes.AUDIO_E_AC3_JOC,
            -> "E-AC-3"
            MimeTypes.AUDIO_DTS,
            MimeTypes.AUDIO_DTS_HD,
            -> "DTS"
            MimeTypes.AUDIO_RAW -> "PCM"
            else -> null
        }

    private fun normalizeFromCodecString(codecs: String?): String? {
        val raw = codecs?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var resolved: String? = null
        for (part in raw.split(',')) {
            val token = part.trim().lowercase(Locale.ROOT)
            val match =
                when {
                    token.isEmpty() -> null
                    token == "mp4a.40" || token.startsWith("mp4a.40.") || token == "aac" -> "AAC"
                    token == "opus" -> "Opus"
                    token == "vorbis" -> "Vorbis"
                    token == "flac" || token.startsWith("flac.") -> "FLAC"
                    token == "alac" -> "ALAC"
                    token == "mp3" || token == "mp4a.6b" || token == "mp4a.69" -> "MP3"
                    token == "ac-3" || token == "ac3" -> "AC-3"
                    token == "ec-3" || token == "eac3" -> "E-AC-3"
                    else -> null
                }
            if (match != null) {
                resolved = match
                break
            }
        }
        return resolved
    }
}
