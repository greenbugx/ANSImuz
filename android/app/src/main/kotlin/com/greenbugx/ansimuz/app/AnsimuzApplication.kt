package com.greenbugx.ansimuz.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.greenbugx.ansimuz.artwork.ArtworkBackend
import com.greenbugx.ansimuz.artwork.ArtworkFetcher
import com.greenbugx.ansimuz.history.ListeningHistoryDatabase
import com.greenbugx.ansimuz.history.ListeningHistoryRecorder
import com.greenbugx.ansimuz.history.ListeningHistoryRepository
import com.greenbugx.ansimuz.history.SearchHistoryRepository
import com.greenbugx.ansimuz.home.HomeFeedRepository
import com.greenbugx.ansimuz.lyrics.DefaultLyricsRepository
import com.greenbugx.ansimuz.lyrics.LyricsRepository
import com.greenbugx.ansimuz.music.AudioQualityPreferenceStore
import com.greenbugx.ansimuz.music.MusicBackendClient
import com.greenbugx.ansimuz.music.SharedPrefsAudioQualityPreferenceStore
import com.greenbugx.ansimuz.taste.DefaultTasteRepository
import com.greenbugx.ansimuz.taste.RoomTasteStore
import com.greenbugx.ansimuz.taste.SharedPrefsTastePreferencesStore
import com.greenbugx.ansimuz.taste.TastePickerRepository
import com.greenbugx.ansimuz.taste.TastePreferencesStore
import com.greenbugx.ansimuz.taste.TasteRepository
import com.greenbugx.ansimuz.taste.TasteStore
import com.greenbugx.ansimuz.ui.components.StaticBrandLogoCache
import com.greenbugx.ansimuz.ui.theme.AnsimuzFonts
import java.io.File

/**
 * Process-level owner of the native music backend and the single bounded Coil
 * artwork [ImageLoader].
 *
 * Lifecycle rules:
 * - Activities, screens, ViewModels, navigation destinations, and services
 *   must access [musicBackend] instead of constructing their own instances.
 * - The backend is Kotlin-native (InnerTube catalog, InnerTubeX streams)
 *   NO Python runtime is started on Android.
 * - Coil artwork caching is dynamically bounded for low-RAM devices and shared
 *   across all screens.
 */
class AnsimuzApplication :
    Application(),
    ImageLoaderFactory {
    /**
     * Authoritative persisted audio stream quality preference shared between
     * Settings UI/ViewModel and [musicBackend].
     */
    val audioQualityPreferences: AudioQualityPreferenceStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SharedPrefsAudioQualityPreferenceStore(this)
    }

    /**
     * Lazily obtained process-wide [MusicBackendClient] backed by the native
     * Kotlin catalog and stream stack.
     *
     * Accessing this property does not start any network work; the InnerTube
     * session is created on first use, off the main thread.
     */
    val musicBackend: MusicBackendClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MusicBackendClient(
            context = this,
            audioQualityPreferences = audioQualityPreferences,
        )
    }

    /** Room-backed Home feed cache and history-seeded recommendation feed. */
    val homeFeedRepository: HomeFeedRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        musicBackend.homeFeed
    }

    /** Local first-run taste setup flags/name stored in the existing UI preferences file. */
    val tastePreferencesStore: TastePreferencesStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SharedPrefsTastePreferencesStore(this)
    }

    /** Room-backed explicit genre/mood/artist selections. */
    val tasteStore: TasteStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        RoomTasteStore(ListeningHistoryDatabase.getInstance(this).listeningHistoryDao())
    }

    /** Coordinates taste writes and invalidates the cached Home feed on profile changes. */
    val tasteRepository: TasteRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DefaultTasteRepository(
            store = tasteStore,
            preferencesStore = tastePreferencesStore,
            onProfileChanged = { homeFeedRepository.invalidateSnapshot() },
        )
    }

    /** Cached picker catalog/artist suggestions and debounced artist search source. */
    val tastePickerRepository: TastePickerRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TastePickerRepository(
            dataSource = musicBackend.tastePickerDataSource,
            store = tasteStore,
        )
    }

    /**
     * Process-wide native Kotlin artwork backend (HTTPS download validation,
     * square crop, JPEG normalization, `.img` disk cache, prewarming, palette)
     * shared by Coil and UI palette consumers.
     */
    val artworkBackend: ArtworkBackend by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ArtworkBackend(File(cacheDir, ARTWORK_BACKEND_CACHE_DIR))
    }

    /**
     * Process-wide Room-backed listening history store (`track` + `play`
     * tables) powering the personalized Home feed. The playback service records
     * plays through this; database work never touches the main thread.
     */
    val listeningHistory: ListeningHistoryRecorder by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ListeningHistoryRecorder(this)
    }

    /** Read side of the same local history, used to build the personal Home rows. */
    val listeningHistoryReader: ListeningHistoryRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ListeningHistoryRepository(this)
    }

    /**
     * Persistent Room-backed Search History store retaining up to 25 recently
     * played search selections.
     */
    val searchHistoryRepository: SearchHistoryRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SearchHistoryRepository(this)
    }

    /**
     * Self-contained native Kotlin lyrics backend (LRU + atomic disk cache,
     * single-flight lookup, circuit breaker, and prioritized providers).
     */
    val lyricsRepository: LyricsRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DefaultLyricsRepository.create(this)
    }

    override fun onCreate() {
        super.onCreate()
        StaticBrandLogoCache.prewarm(this, "images/logo_dark.json")
        AnsimuzFonts.prewarm(this)
        audioQualityPreferences.getPreference()
    }

    override fun newImageLoader(): ImageLoader {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val memPercent = if (isLowRam) LOW_RAM_MEMORY_CACHE_PERCENT else ARTWORK_MEMORY_CACHE_PERCENT
        val diskBytes = if (isLowRam) LOW_RAM_DISK_CACHE_BYTES else ARTWORK_DISK_CACHE_BYTES
        return ImageLoader
            .Builder(this)
            .components {
                add(ArtworkFetcher.Factory(artworkBackend))
            }.memoryCache {
                MemoryCache
                    .Builder(this)
                    .maxSizePercent(memPercent)
                    .build()
            }.diskCache {
                DiskCache
                    .Builder()
                    .directory(File(cacheDir, ARTWORK_DISK_CACHE_DIR))
                    .maxSizeBytes(diskBytes)
                    .build()
            }
            // Google artwork URLs are content-addressed; ignoring volatile
            // cache headers lets cached artwork persist reliably across navigation.
            .respectCacheHeaders(false)
            // Preserve smooth cover-art gradients without RGB_565 banding.
            .allowRgb565(false)
            .crossfade(150)
            .build()
    }

    companion object {
        internal const val ARTWORK_BACKEND_CACHE_DIR = "ansimuz/artwork"
        internal const val ARTWORK_DISK_CACHE_DIR = "artwork_cache"
        internal const val ARTWORK_DISK_CACHE_BYTES = 64L * 1024L * 1024L
        internal const val LOW_RAM_DISK_CACHE_BYTES = 32L * 1024L * 1024L
        internal const val ARTWORK_MEMORY_CACHE_PERCENT = 0.16
        internal const val LOW_RAM_MEMORY_CACHE_PERCENT = 0.10
    }
}
