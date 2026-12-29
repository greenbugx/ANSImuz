package com.greenbugx.ansimuz.playback

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFormatMetadataTest {
    @Test
    fun normalizesAacOpusAndSupportedFormatsWithoutAssumptions() {
        assertEquals("AAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_AAC))
        assertEquals("Opus", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_OPUS))
        assertEquals("FLAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_FLAC))
        assertEquals("Vorbis", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_VORBIS))
        assertEquals("MP3", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_MPEG))
        assertEquals("ALAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_ALAC))
        assertEquals("E-AC-3", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_E_AC3))

        // Container audio/mp4 inspects codecs safely rather than hardcoding one codec.
        assertEquals("AAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_MP4, "mp4a.40.2"))
        assertEquals("AAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_MP4, "mp4a.40.5"))
        assertEquals("FLAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_MP4, "flac"))
        assertEquals("ALAC", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_MP4, "alac"))
        assertNull(AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_MP4, null))

        // Unknown MIME types must not be guessed as AAC, Opus, or FLAC.
        assertNull(AudioFormatMetadata.normalizeCodecName("audio/x-custom", "mp4a.40.2"))
        assertNull(AudioFormatMetadata.normalizeCodecName("audio/unknown", null))
        assertNull(AudioFormatMetadata.normalizeCodecName(null, null))
    }

    @Test
    fun formatsSampleRatesWithPrecisionAndRejectsInvalidRates() {
        assertEquals("44.1 kHz", AudioFormatMetadata.formatSampleRateKhz(44_100))
        assertEquals("48 kHz", AudioFormatMetadata.formatSampleRateKhz(48_000))
        assertEquals("88.2 kHz", AudioFormatMetadata.formatSampleRateKhz(88_200))
        assertEquals("96 kHz", AudioFormatMetadata.formatSampleRateKhz(96_000))
        assertEquals("192 kHz", AudioFormatMetadata.formatSampleRateKhz(192_000))
        assertEquals("22.05 kHz", AudioFormatMetadata.formatSampleRateKhz(22_050))
        assertEquals("11.025 kHz", AudioFormatMetadata.formatSampleRateKhz(11_025))
        assertEquals("16 kHz", AudioFormatMetadata.formatSampleRateKhz(16_000))

        assertNull(AudioFormatMetadata.formatSampleRateKhz(null))
        assertNull(AudioFormatMetadata.formatSampleRateKhz(0))
        assertNull(AudioFormatMetadata.formatSampleRateKhz(-44_100))
    }

    @Test
    fun compressedTracksProduceAccurateLabelsWithoutBitDepthOrLosslessLabels() {
        val aac =
            AudioFormatMetadata.resolve(
                PlaybackSnapshot(
                    state = PlaybackState.PLAYING,
                    streamGeneration = 1L,
                    detectedMimeType = MimeTypes.AUDIO_AAC,
                    detectedCodecs = "mp4a.40.2",
                    detectedSampleRateHz = 44_100,
                    detectedBitrate = 128_000,
                    detectedChannelCount = 2,
                ),
            )
        assertEquals("AAC", aac.codec)
        assertEquals(AudioFormatCodecGroup.STANDARD_LOSSY, aac.codecGroup)
        assertEquals("Lossy", aac.qualityLabel)
        assertEquals("44.1 kHz", aac.sampleRateLabel)
        assertEquals("128 kbps", aac.bitrateLabel)
        assertEquals("Stereo", aac.channelLabel)
        assertEquals("AAC · 44.1 kHz", aac.badgeLabel)
        assertEquals("128 kbps · Stereo", aac.supportingDetailsLabel)
        assertFalse(aac.badgeLabel.orEmpty().contains("FLAC"))
        assertFalse(aac.badgeLabel.orEmpty().contains("16"))
        assertFalse(aac.badgeLabel.orEmpty().contains("24"))

        // 48 kHz Opus must never be mislabeled as FLAC, 24-bit, or Hi-Res Lossless.
        val opus =
            AudioFormatMetadata.resolve(
                PlaybackSnapshot(
                    state = PlaybackState.PLAYING,
                    streamGeneration = 2L,
                    detectedMimeType = MimeTypes.AUDIO_OPUS,
                    detectedCodecs = "opus",
                    detectedSampleRateHz = 48_000,
                    detectedBitrate = 160_000,
                    detectedChannelCount = 2,
                ),
            )
        assertEquals("Opus", opus.codec)
        assertEquals(AudioFormatCodecGroup.MODERN_LOSSY, opus.codecGroup)
        assertEquals("Lossy", opus.qualityLabel)
        assertEquals("48 kHz", opus.sampleRateLabel)
        assertEquals("160 kbps", opus.bitrateLabel)
        assertEquals("Stereo", opus.channelLabel)
        assertEquals("Opus · 48 kHz", opus.badgeLabel)
        assertEquals("160 kbps · Stereo", opus.supportingDetailsLabel)
        assertFalse(opus.badgeLabel.orEmpty().contains("FLAC"))
        assertFalse(opus.badgeLabel.orEmpty().contains("24"))

        assertEquals(AudioFormatCodecGroup.STANDARD_LOSSY, AudioFormatMetadata.codecGroupForNormalizedCodec("MP3"))
        assertEquals(AudioFormatCodecGroup.STANDARD_LOSSY, AudioFormatMetadata.codecGroupForNormalizedCodec("Vorbis"))
        assertEquals(
            AudioFormatCodecGroup.SURROUND_MULTICHANNEL,
            AudioFormatMetadata.codecGroupForNormalizedCodec("AC-3"),
        )
        assertEquals(
            AudioFormatCodecGroup.SURROUND_MULTICHANNEL,
            AudioFormatMetadata.codecGroupForNormalizedCodec("E-AC-3"),
        )
        assertEquals(
            AudioFormatCodecGroup.SURROUND_MULTICHANNEL,
            AudioFormatMetadata.codecGroupForNormalizedCodec("DTS"),
        )
        assertEquals(
            AudioFormatCodecGroup.LOSSLESS_UNCOMPRESSED,
            AudioFormatMetadata.codecGroupForNormalizedCodec("FLAC"),
        )
        assertEquals(
            AudioFormatCodecGroup.LOSSLESS_UNCOMPRESSED,
            AudioFormatMetadata.codecGroupForNormalizedCodec("ALAC"),
        )
        assertEquals(
            AudioFormatCodecGroup.LOSSLESS_UNCOMPRESSED,
            AudioFormatMetadata.codecGroupForNormalizedCodec("PCM"),
        )
        assertNull(AudioFormatMetadata.codecGroupForNormalizedCodec(null))

        // Quality labels strictly reflect codec identity, never sample rate.
        assertEquals("Lossy", AudioFormatMetadata.qualityLabelForNormalizedCodec("AAC"))
        assertEquals("Lossy", AudioFormatMetadata.qualityLabelForNormalizedCodec("MP3"))
        assertEquals("Lossy", AudioFormatMetadata.qualityLabelForNormalizedCodec("Vorbis"))
        assertEquals("Lossy", AudioFormatMetadata.qualityLabelForNormalizedCodec("Opus"))
        assertEquals("Lossy Surround", AudioFormatMetadata.qualityLabelForNormalizedCodec("AC-3"))
        assertEquals("Lossy Surround", AudioFormatMetadata.qualityLabelForNormalizedCodec("E-AC-3"))
        assertEquals("Lossy Surround", AudioFormatMetadata.qualityLabelForNormalizedCodec("DTS"))
        assertEquals("Lossy Surround", AudioFormatMetadata.qualityLabelForNormalizedCodec("DTS-HD"))
        assertEquals("Lossless Surround", AudioFormatMetadata.qualityLabelForNormalizedCodec("DTS-HD MA"))
        assertEquals("Lossless", AudioFormatMetadata.qualityLabelForNormalizedCodec("FLAC"))
        assertEquals("Lossless", AudioFormatMetadata.qualityLabelForNormalizedCodec("ALAC"))
        assertEquals("Uncompressed", AudioFormatMetadata.qualityLabelForNormalizedCodec("PCM"))
        assertEquals("DTS-HD MA", AudioFormatMetadata.normalizeCodecName(MimeTypes.AUDIO_DTS_HD, "dtsl"))
        assertNull(AudioFormatMetadata.qualityLabelForNormalizedCodec(null))
    }

    @Test
    fun partialInvalidAndResetMetadataHandlesSafelyWithoutFabrication() {
        // Codec only, invalid sample rate & bitrate -> displays codec only, hides zero bitrate/channel.
        val codecOnly =
            AudioFormatMetadata.resolve(
                PlaybackSnapshot(
                    detectedMimeType = MimeTypes.AUDIO_OPUS,
                    detectedSampleRateHz = -1,
                    detectedBitrate = 0,
                    detectedChannelCount = 0,
                ),
            )
        assertEquals("Opus", codecOnly.badgeLabel)
        assertNull(codecOnly.sampleRateLabel)
        assertNull(codecOnly.bitrateLabel)
        assertNull(codecOnly.channelLabel)
        assertNull(codecOnly.supportingDetailsLabel)

        // Unknown codec with valid sample rate -> omits codec, shows rate only.
        val rateOnly =
            AudioFormatMetadata.resolve(
                PlaybackSnapshot(
                    detectedMimeType = "audio/x-custom",
                    detectedSampleRateHz = 48_000,
                    detectedBitrate = 192_000,
                    detectedChannelCount = 1,
                ),
            )
        assertNull(rateOnly.codec)
        assertEquals("48 kHz", rateOnly.badgeLabel)
        assertEquals("192 kbps · Mono", rateOnly.supportingDetailsLabel)

        // Reset/empty snapshot clears all fields cleanly.
        val empty = AudioFormatMetadata.resolve(PlaybackSnapshot())
        assertNull(empty.codec)
        assertNull(empty.sampleRateLabel)
        assertNull(empty.badgeLabel)
        assertNull(empty.supportingDetailsLabel)
    }
}
