package com.greenbugx.ansimuz.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.greenbugx.ansimuz.music.MusicBackendClient
import java.io.File

/**
 * Process-level owner of Chaquopy lazy initialization, the ANSImuz Python music
 * backend client, and the single bounded Coil artwork [ImageLoader].
 *
 * Lifecycle rules:
 * - Activities, screens, ViewModels, navigation destinations, and services
 *   must access [musicBackend] instead of constructing their own instances.
 * - Python is initialized lazily off the main thread on first backend use
 *   (or post-first-frame warmup) to keep cold app startup fast.
 * - Coil artwork caching is dynamically bounded for low-RAM devices and shared
 *   across all screens.
 */
class AnsimuzApplication : Application(), ImageLoaderFactory {

    private val pythonStartLock = Any()

    /**
     * Lazily obtained process-wide [MusicBackendClient] backed by Chaquopy and
     * the existing ANSImuz Python `providers.ytdlp` resolver.
     *
     * Accessing this property does not import Python modules or invoke the resolver;
     * initialization happens asynchronously off the main thread.
     */
    val musicBackend: MusicBackendClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MusicBackendClient(this)
    }

    /**
     * Thread-safe, idempotent Chaquopy initialization. Safe to call from
     * background worker threads so `Application.onCreate()` stays light.
     */
    fun ensurePythonStarted() {
        if (Python.isStarted()) return
        synchronized(pythonStartLock) {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(this))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
    }

    override fun newImageLoader(): ImageLoader {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val memPercent = if (isLowRam) LOW_RAM_MEMORY_CACHE_PERCENT else ARTWORK_MEMORY_CACHE_PERCENT
        val diskBytes = if (isLowRam) LOW_RAM_DISK_CACHE_BYTES else ARTWORK_DISK_CACHE_BYTES
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(memPercent)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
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
        internal const val ARTWORK_DISK_CACHE_DIR = "artwork_cache"
        internal const val ARTWORK_DISK_CACHE_BYTES = 64L * 1024L * 1024L
        internal const val LOW_RAM_DISK_CACHE_BYTES = 32L * 1024L * 1024L
        internal const val ARTWORK_MEMORY_CACHE_PERCENT = 0.16
        internal const val LOW_RAM_MEMORY_CACHE_PERCENT = 0.10
    }
}
