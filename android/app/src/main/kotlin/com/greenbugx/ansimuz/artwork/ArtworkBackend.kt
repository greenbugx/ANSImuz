package com.greenbugx.ansimuz.artwork

import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Native Android artwork backend mirroring `backend/artwork/thumbnails.py` and
 * the desktop `src/artwork` pipeline without Pillow:
 *
 * - Content-addressed disk cache (`{fnv1a32:08x}.img`) with atomic writes
 *   (temp file + `fsync` + rename), matching the Python/Rust cache path scheme.
 * - HTTPS download with 8 s timeout, 8 MiB cap, and YouTube thumbnail fallback.
 * - Decode validation (<= 4096 px, >= 200 px, gray-placeholder rejection),
 *   center crop for wide artwork, JPEG quality 95 encoding.
 * - Bounded in-memory LRU (48 entries / 16 MiB) with single-flight dedup,
 *   5-second failure retry cooldown, and cache-epoch clearing.
 * - Background best-effort prewarm queue and dominant-color palette lookup.
 */
class ArtworkBackend(
    cacheDir: File,
    private val downloader: ArtworkDownloader = HttpArtworkDownloader(),
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val cacheDir: File = cacheDir
    private val lock = Any()
    private val memory = LinkedHashMap<String, CacheEntry>(16, 0.75f, true)
    private var memoryReadyBytes = 0L
    private val inFlight = HashMap<String, CompletableFuture<ArtworkAsset>>()
    private val cacheEpoch = AtomicLong(0L)
    private val tempCounter = AtomicLong(0L)

    private val prewarmLock = Any()
    private val prewarmQueue = ArrayDeque<String>()
    private val prewarmQueued = HashSet<String>()
    private var prewarmRunning = false
    private val prewarmExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ansimuz-artwork-prewarm").apply { isDaemon = true }
        }

    init {
        try {
            cacheDir.mkdirs()
            cacheDir
                .listFiles { file -> file.isFile && file.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
        } catch (_: Exception) {
            // Cache directory initialization is best-effort; fetch failures
            // surface through the normal artwork error path.
        }
    }

    private sealed interface CacheEntry {
        data object Loading : CacheEntry

        data class Ready(
            val asset: ArtworkAsset,
        ) : CacheEntry

        data class Failed(
            val error: String,
            val failedAtMs: Long,
        ) : CacheEntry
    }

    private sealed interface FetchStart {
        data class Hit(
            val asset: ArtworkAsset,
        ) : FetchStart

        data class Join(
            val future: CompletableFuture<ArtworkAsset>,
            val epoch: Long,
        ) : FetchStart

        data class Create(
            val future: CompletableFuture<ArtworkAsset>,
            val epoch: Long,
        ) : FetchStart
    }

    /** Returns the FNV-1a-addressed `.img` cache file for [url]. */
    fun cacheFileFor(url: String): File = File(cacheDir, "${artworkCacheKey(url)}.img")

    /** Returns true when a validated cache file exists on disk for [url]. */
    fun isCached(url: String): Boolean = cacheFileFor(url).exists()

    /** Number of in-memory entries (ready, loading, or failed). */
    fun memoryCacheSize(): Int = synchronized(lock) { memory.size }

    /** Returns the cached dominant color for [url] if it is resident in memory. */
    fun dominantColor(url: String): RgbColor? =
        synchronized(lock) {
            val entry = memory[url]
            (entry as? CacheEntry.Ready)?.asset?.dominantColor
        }

    /**
     * Clears the in-memory LRU and advances the cache epoch so in-flight loads
     * started before the clear do not repopulate memory.
     */
    fun clearMemoryCache() {
        cacheEpoch.incrementAndGet()
        synchronized(lock) {
            memory.clear()
            memoryReadyBytes = 0L
        }
    }

    /**
     * Fetches validated square JPEG artwork for [url], using memory, then disk,
     * then the HTTPS downloader. Concurrent misses for the same URL share one
     * download (single-flight); failures are cached for the retry cooldown.
     */
    fun fetch(url: String): ArtworkAsset = fetchInternal(url, populateMemory = true)

    /** Best-effort background prefetch of [url]; failures are swallowed. */
    fun prefetch(url: String) {
        if (!isValidArtworkUrl(url)) return
        prewarm(listOf(url))
    }

    /**
     * Queues [urls] for background prewarming on a single daemon worker,
     * skipping entries already present on disk or in memory. Mirrors Python
     * `prewarm_artwork_cache` and is deduplicated while queued.
     */
    fun prewarm(urls: Iterable<String>) {
        synchronized(prewarmLock) {
            var added = false
            for (raw in urls) {
                val url = raw.trim()
                if (!isValidArtworkUrl(url)) continue
                if (prewarmQueued.add(url)) {
                    prewarmQueue.addLast(url)
                    added = true
                }
            }
            if (added && !prewarmRunning) {
                prewarmRunning = true
                try {
                    prewarmExecutor.execute { runPrewarmLoop() }
                } catch (_: Exception) {
                    prewarmRunning = false
                }
            }
        }
    }

    /** Stops the prewarm worker and clears in-memory state. */
    fun shutdown() {
        synchronized(prewarmLock) {
            prewarmQueue.clear()
            prewarmQueued.clear()
            prewarmRunning = false
        }
        prewarmExecutor.shutdownNow()
        clearMemoryCache()
    }

    private fun fetchInternal(
        url: String,
        populateMemory: Boolean,
    ): ArtworkAsset {
        if (!isValidArtworkUrl(url)) {
            throw ArtworkException("Artwork URL must be HTTPS")
        }
        return when (val start = beginFetch(url)) {
            is FetchStart.Hit -> start.asset
            is FetchStart.Join -> {
                val asset = awaitAsset(start.future)
                if (populateMemory) rememberReady(url, asset, start.epoch)
                asset
            }
            is FetchStart.Create -> runCreator(url, start.future, start.epoch, populateMemory)
        }
    }

    private fun beginFetch(url: String): FetchStart {
        val epoch = cacheEpoch.get()
        synchronized(lock) {
            when (val entry = memory[url]) {
                is CacheEntry.Ready -> {
                    return FetchStart.Hit(entry.asset.copy(source = ArtworkSource.MEMORY))
                }
                is CacheEntry.Failed -> {
                    if (nowMs() - entry.failedAtMs < ARTWORK_RETRY_COOLDOWN_MS) {
                        throw ArtworkException(entry.error)
                    }
                }
                CacheEntry.Loading, null -> Unit
            }

            val existing = inFlight[url]
            if (existing != null) return FetchStart.Join(existing, epoch)

            val future = CompletableFuture<ArtworkAsset>()
            inFlight[url] = future
            putMemoryEntryLocked(url, CacheEntry.Loading)
            return FetchStart.Create(future, epoch)
        }
    }

    private fun runCreator(
        url: String,
        future: CompletableFuture<ArtworkAsset>,
        epoch: Long,
        populateMemory: Boolean,
    ): ArtworkAsset {
        try {
            val asset = loadAsset(url)
            synchronized(lock) {
                if (inFlight[url] === future) inFlight.remove(url)
                if (populateMemory) {
                    if (cacheEpoch.get() == epoch) {
                        putMemoryEntryLocked(url, CacheEntry.Ready(asset))
                    }
                } else if (memory[url] === CacheEntry.Loading) {
                    memory.remove(url)
                }
            }
            future.complete(asset)
            return asset
        } catch (error: Throwable) {
            val failure =
                if (error is ArtworkException) {
                    error
                } else {
                    ArtworkException(error.message ?: "Artwork load failed", error)
                }
            synchronized(lock) {
                if (inFlight[url] === future) inFlight.remove(url)
                if (populateMemory) {
                    if (cacheEpoch.get() == epoch) {
                        putMemoryEntryLocked(
                            url,
                            CacheEntry.Failed(
                                error = failure.message ?: "Artwork load failed",
                                failedAtMs = nowMs(),
                            ),
                        )
                    }
                } else if (memory[url] === CacheEntry.Loading) {
                    memory.remove(url)
                }
            }
            future.completeExceptionally(failure)
            throw failure
        }
    }

    private fun rememberReady(
        url: String,
        asset: ArtworkAsset,
        epoch: Long,
    ) {
        synchronized(lock) {
            if (cacheEpoch.get() != epoch) return
            if (memory[url] is CacheEntry.Ready) return
            putMemoryEntryLocked(url, CacheEntry.Ready(asset))
        }
    }

    private fun awaitAsset(future: CompletableFuture<ArtworkAsset>): ArtworkAsset {
        try {
            return future.get()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ArtworkException("Artwork load interrupted", error)
        } catch (error: ExecutionException) {
            val cause = error.cause
            if (cause is ArtworkException) throw cause
            throw ArtworkException(cause?.message ?: "Artwork load failed", cause)
        }
    }

    private fun putMemoryEntryLocked(
        url: String,
        entry: CacheEntry,
    ) {
        val previous = memory.remove(url)
        if (previous is CacheEntry.Ready) {
            memoryReadyBytes -=
                previous.asset.bytes.size
                    .toLong()
        }
        memory[url] = entry
        if (entry is CacheEntry.Ready) {
            memoryReadyBytes +=
                entry.asset.bytes.size
                    .toLong()
        }

        fun shouldEvict(): Boolean =
            memory.size > MAX_ARTWORK_CACHE_ENTRIES ||
                (memoryReadyBytes > MAX_ARTWORK_MEMORY_BYTES && memory.size > 1)

        val iterator = memory.entries.iterator()
        while (iterator.hasNext() && shouldEvict()) {
            val removed = iterator.next().value
            if (removed is CacheEntry.Ready) {
                memoryReadyBytes -=
                    removed.asset.bytes.size
                        .toLong()
            }
            iterator.remove()
        }
    }

    private fun loadAsset(url: String): ArtworkAsset {
        val cacheFile = cacheFileFor(url)
        if (cacheFile.exists()) {
            val cached =
                runCatching {
                    if (cacheFile.length() > MAX_ARTWORK_IMAGE_BYTES.toLong()) {
                        throw ArtworkException("Artwork byte size exceeds limit")
                    }
                    ArtworkProcessor.processCached(cacheFile.readBytes())
                }.getOrNull()
            if (cached != null) {
                if (cached.reencoded) {
                    writeCacheFileAtomic(cacheFile, cached.bytes)
                }
                return ArtworkAsset(
                    bytes = cached.bytes,
                    width = cached.width,
                    height = cached.height,
                    dominantColor = cached.dominantColor,
                    source = ArtworkSource.DISK,
                )
            }
            cacheFile.delete()
        }

        val downloaded = downloader.download(url)
        if (downloaded.size > MAX_ARTWORK_IMAGE_BYTES) {
            throw ArtworkException("Artwork image is too large")
        }
        val processed = ArtworkProcessor.processDownloaded(downloaded)
        writeCacheFileAtomic(cacheFile, processed.bytes)
        return ArtworkAsset(
            bytes = processed.bytes,
            width = processed.width,
            height = processed.height,
            dominantColor = processed.dominantColor,
            source = ArtworkSource.NETWORK,
        )
    }

    private fun writeCacheFileAtomic(
        target: File,
        bytes: ByteArray,
    ) {
        try {
            cacheDir.mkdirs()
            val temp = File(cacheDir, "${target.name}.${tempCounter.incrementAndGet()}.tmp")
            try {
                FileOutputStream(temp).use { output ->
                    output.write(bytes)
                    output.flush()
                    output.fd.sync()
                }
                if (!temp.renameTo(target)) {
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                }
            } catch (error: Throwable) {
                temp.delete()
                throw error
            }
        } catch (_: Exception) {
            // Disk cache writes are best-effort
            // return the validated bytes even if the cache directory is unavailable.
        }
    }

    private fun runPrewarmLoop() {
        while (true) {
            val next =
                synchronized(prewarmLock) {
                    if (prewarmQueue.isEmpty()) {
                        prewarmRunning = false
                        null
                    } else {
                        val url = prewarmQueue.removeFirst()
                        prewarmQueued.remove(url)
                        url
                    }
                } ?: return

            val memoryReady = synchronized(lock) { memory[next] is CacheEntry.Ready }
            if (memoryReady || cacheFileFor(next).exists()) continue
            try {
                fetchInternal(next, populateMemory = false)
            } catch (_: Throwable) {
                // Prewarming is best-effort, matching Python's prewarm_artwork_cache.
            }
        }
    }
}
