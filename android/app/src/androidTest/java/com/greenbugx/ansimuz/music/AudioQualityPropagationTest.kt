package com.greenbugx.ansimuz.music

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.music.stream.AudioStreamResolver
import com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver
import com.greenbugx.ansimuz.playback.BackendStreamResolver
import com.greenbugx.ansimuz.ui.state.AnsimuzAppViewModel
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ExtractedStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Instant

@RunWith(AndroidJUnit4::class)
class AudioQualityPropagationTest {
    private lateinit var app: AnsimuzApplication
    private lateinit var prefsName: android.content.SharedPreferences
    private var previousRawValue: String? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        prefsName =
            app.getSharedPreferences(
                SharedPrefsAudioQualityPreferenceStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            )
        previousRawValue =
            prefsName.getString(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE, null)
        prefsName.edit().remove(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE).commit()
        app.audioQualityPreferences.setPreference(AudioQualityPreference.AUTO)
        prefsName.edit().remove(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE).commit()
    }

    @After
    fun tearDown() {
        val editor = prefsName.edit()
        if (previousRawValue == null) {
            editor.remove(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE)
        } else {
            editor.putString(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE, previousRawValue)
        }
        editor.commit()
        app.audioQualityPreferences.setPreference(
            AudioQualityPreference.fromStorageValue(previousRawValue),
        )
    }

    @Test
    fun missingOrInvalidPreferenceDefaultsToAutoAndPersistsAcrossViewModelRecreation() {
        val vm1 = AnsimuzAppViewModel(app)
        assertEquals(AudioQualityPreference.AUTO, vm1.settingsState.audioQualityPreference)

        vm1.setAudioQualityPreference(AudioQualityPreference.HIGH)
        assertEquals(AudioQualityPreference.HIGH, app.audioQualityPreferences.getPreference())

        // Simulate ViewModel / Activity recreation reading directly from authoritative store.
        val vm2 = AnsimuzAppViewModel(app)
        assertEquals(AudioQualityPreference.HIGH, vm2.settingsState.audioQualityPreference)

        // Invalid stored value must safely recover to AUTO without crashing.
        prefsName
            .edit()
            .putString(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE, "BROKEN")
            .commit()
        val recreatedStore = SharedPrefsAudioQualityPreferenceStore(app)
        assertEquals(AudioQualityPreference.AUTO, recreatedStore.getPreference())
    }

    @Test
    fun viewModelChangePropagatesImmediatelyToBackendAndNetworkTransitionsUpdateAuto() {
        val metered = AtomicBoolean(false)
        val recordedQualities = CopyOnWriteArrayList<EffectiveAudioQuality>()
        val backend =
            MusicBackendClient(
                context = app,
                http = BackendHttp(),
                streamResolver = recordingFakeResolver(recordedQualities),
                audioQualityPreferences = app.audioQualityPreferences,
                meteredNetworkProvider = { metered.get() },
            )
        val viewModel = AnsimuzAppViewModel(app)
        val initialPlayGeneration = viewModel.playbackSnapshot.streamGeneration

        // AUTO + unmetered -> HIGH
        val autoUnmetered =
            backend.resolveYouTubeStream("https://www.youtube.com/watch?v=dQw4w9WgXcQ").get(10, TimeUnit.SECONDS)
        assertEquals(EffectiveAudioQuality.HIGH, autoUnmetered.requestedQuality)

        // AUTO reacts dynamically when active network turns metered -> LOW
        metered.set(true)
        val autoMetered =
            backend.resolveYouTubeStream("https://www.youtube.com/watch?v=dQw4w9WgXcQ").get(10, TimeUnit.SECONDS)
        assertEquals(EffectiveAudioQuality.LOW, autoMetered.requestedQuality)

        // Setting HIGH via ViewModel overrides metered network AND does not restart playback
        viewModel.setAudioQualityPreference(AudioQualityPreference.HIGH)
        assertEquals(initialPlayGeneration, viewModel.playbackSnapshot.streamGeneration)
        val forcedHigh =
            backend.resolveYouTubeStream("https://www.youtube.com/watch?v=dQw4w9WgXcQ").get(10, TimeUnit.SECONDS)
        assertEquals(EffectiveAudioQuality.HIGH, forcedHigh.requestedQuality)

        // Setting LOW overrides unmetered network
        metered.set(false)
        viewModel.setAudioQualityPreference(AudioQualityPreference.LOW)
        val forcedLow =
            backend.resolveYouTubeStream("https://www.youtube.com/watch?v=dQw4w9WgXcQ").get(10, TimeUnit.SECONDS)
        assertEquals(EffectiveAudioQuality.LOW, forcedLow.requestedQuality)

        assertEquals(
            listOf(
                EffectiveAudioQuality.HIGH,
                EffectiveAudioQuality.LOW,
                EffectiveAudioQuality.HIGH,
                EffectiveAudioQuality.LOW,
            ),
            recordedQualities.toList(),
        )
    }

    @Test
    fun inFlightAndBackgroundResolutionsCaptureImmutableSnapshotsAndAutoSharesCacheWithHighLow() {
        val metered = AtomicBoolean(false)
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val extractionCalls = AtomicInteger(0)

        val resolver =
            InnerTubeXStreamResolver(
                http = BackendHttp(),
                extractorOverride = { id, q ->
                    val n = extractionCalls.incrementAndGet()
                    if (n == 1) {
                        firstStarted.countDown()
                        releaseFirst.await(5, TimeUnit.SECONDS)
                    }
                    ExtractedStream(
                        videoId = id,
                        audioUrl = "https://stream.test/$id/${q.name}/$n",
                        headers = emptyMap(),
                        loudnessDb = null,
                        expiresAt = Instant.fromEpochSeconds(99_999_999_999L),
                        contentLengthBytes = null,
                        itag = if (q == AudioQuality.LOW) 139 else 140,
                        mimeType = "audio/mp4",
                        codecs = "mp4a.40.2",
                        bitrate = if (q == AudioQuality.LOW) 64_000 else 192_000,
                        sampleRate = 44_100,
                        clientName = "ANDROID_MUSIC",
                        profileId = "default",
                        requireBoundedRange = true,
                        rangeChunkSizeBytes = 512L * 1024L,
                    )
                },
                nowMs = { 1_000_000L },
            )
        val backend =
            MusicBackendClient(
                context = app,
                http = BackendHttp(),
                streamResolver = resolver,
                audioQualityPreferences = app.audioQualityPreferences,
                meteredNetworkProvider = { metered.get() },
            )

        // Start foreground resolve under LOW (blocks inside extractor).
        app.audioQualityPreferences.setPreference(AudioQualityPreference.LOW)
        val inFlightLow = backend.resolveYouTubeStream("https://www.youtube.com/watch?v=vidSnap0001")
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

        // Switch preference to HIGH while #1 is in flight, then launch #2 on prefetch/service path.
        app.audioQualityPreferences.setPreference(AudioQualityPreference.HIGH)
        val secondHigh =
            backend
                .resolveYouTubeStream("https://www.youtube.com/watch?v=vidSnap0001", background = true)
                .get(5, TimeUnit.SECONDS)
        assertEquals(EffectiveAudioQuality.HIGH, secondHigh.requestedQuality)

        // Release #1: it must still return its original LOW snapshot and NOT overwrite HIGH cache.
        releaseFirst.countDown()
        val firstResult = inFlightLow.get(5, TimeUnit.SECONDS)
        assertEquals(EffectiveAudioQuality.LOW, firstResult.requestedQuality)
        assertNotEquals(firstResult.url, secondHigh.url)

        // AUTO unmetered -> HIGH must reuse the cached HIGH stream (0 new extractions).
        val callsBeforeAuto = extractionCalls.get()
        app.audioQualityPreferences.setPreference(AudioQualityPreference.AUTO)
        metered.set(false)
        val serviceResolver = BackendStreamResolver(backend)
        val autoUnmetered =
            serviceResolver.resolve("https://www.youtube.com/watch?v=vidSnap0001").get(5, TimeUnit.SECONDS)
        assertEquals(secondHigh.url, autoUnmetered.url)
        assertEquals(callsBeforeAuto, extractionCalls.get())

        // AUTO metered -> LOW reuses cached LOW stream (0 new extractions).
        metered.set(true)
        val autoMetered =
            serviceResolver.prefetch("https://www.youtube.com/watch?v=vidSnap0001").get(5, TimeUnit.SECONDS)
        assertEquals(firstResult.url, autoMetered.url)
        assertEquals(callsBeforeAuto, extractionCalls.get())

        resolver.close()
    }

    private fun recordingFakeResolver(recorded: MutableList<EffectiveAudioQuality>): AudioStreamResolver =
        object : AudioStreamResolver {
            override suspend fun resolve(
                videoId: String,
                quality: EffectiveAudioQuality,
                forceRefresh: Boolean,
            ): ResolvedAudioStream {
                recorded += quality
                return ResolvedAudioStream(
                    url = "https://stream.test/$videoId/${quality.name}",
                    headers = emptyMap(),
                    expiresAtEpochSeconds = 99_999_999_999L,
                    ext = "m4a",
                    audioCodec = "mp4a.40.2",
                    audioBitrateKbps = if (quality == EffectiveAudioQuality.LOW) 64.0 else 192.0,
                    durationSeconds = 180.0,
                    videoId = videoId,
                    title = "Test",
                    ytdlpVersion = "test",
                    jsRuntime = "test",
                    elapsedMs = 5L,
                    requestedQuality = quality,
                )
            }

            override fun evict(videoId: String) = Unit

            override fun cachedStreamCount(): Int = 0

            override fun streamCacheHits(): Long = 0L

            override fun streamCacheMisses(): Long = 0L
        }
}
