package com.greenbugx.ansimuz.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Memory-only LRU cache holding the initial audio bytes for the next queued
 * stream so track transitions start immediately without initial buffering.
 *
 * Security invariants:
 * - Never persists signed URLs, headers, or media bytes to disk.
 * - Never logs signed URLs or query parameters.
 * - Bounded to at most [MAX_ENTRIES] entries ([DEFAULT_PREFETCH_HEAD_BYTES]
 *   each, <= ~1 MiB total RAM) and evicts entries ahead of expiration.
 */
internal class StreamHeadCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    internal data class Entry(
        val url: String,
        val bytes: ByteArray,
        val totalLength: Long?,
        val expiresAtEpochSeconds: Long?,
        val videoId: String? = null,
    )

    private val lock = Any()
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    // accessOrder = true keeps entries ordered by access for LRU eviction.
    private val entries = LinkedHashMap<String, Entry>(maxEntries + 1, 0.75f, true)

    fun get(url: String): Entry? =
        synchronized(lock) {
            val entry = entries[url] ?: return null
            if (isExpired(entry.expiresAtEpochSeconds)) {
                entries.remove(url)
                return null
            }
            entry
        }

    fun put(
        url: String,
        bytes: ByteArray,
        totalLength: Long?,
        expiresAtEpochSeconds: Long?,
        videoId: String? = null,
    ) {
        if (url.isBlank() || bytes.isEmpty()) return
        if (isExpired(expiresAtEpochSeconds)) return
        synchronized(lock) {
            pruneExpiredLocked()
            entries[url] =
                Entry(
                    url = url,
                    bytes = bytes,
                    totalLength = totalLength?.takeIf { it > 0L },
                    expiresAtEpochSeconds = expiresAtEpochSeconds,
                    videoId = videoId?.trim()?.takeIf { it.isNotEmpty() },
                )
            while (entries.size > maxEntries) {
                val eldestKey = entries.entries.firstOrNull()?.key ?: break
                entries.remove(eldestKey)
            }
            _version.value++
        }
    }

    fun containsVideoOrUrls(
        videoId: String,
        urls: Collection<String> = emptyList(),
    ): Boolean {
        val cleanId = videoId.trim()
        val urlSet = urls.filterTo(HashSet()) { it.isNotBlank() }
        if (cleanId.isEmpty() && urlSet.isEmpty()) return false
        return synchronized(lock) {
            pruneExpiredLocked()
            entries.values.any { entry ->
                (cleanId.isNotEmpty() && entry.videoId == cleanId) || entry.url in urlSet
            }
        }
    }

    fun removeVideoAndUrls(
        videoId: String,
        urls: Collection<String> = emptyList(),
    ): Int {
        val cleanId = videoId.trim()
        val urlSet = urls.filterTo(HashSet()) { it.isNotBlank() }
        if (cleanId.isEmpty() && urlSet.isEmpty()) return 0
        var removed = 0
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next().value
                if ((cleanId.isNotEmpty() && entry.videoId == cleanId) || entry.url in urlSet) {
                    iterator.remove()
                    removed++
                }
            }
            if (removed > 0) {
                _version.value++
            }
        }
        return removed
    }

    fun clear() =
        synchronized(lock) {
            entries.clear()
            _version.value++
        }

    fun size(): Int = synchronized(lock) { entries.size }

    private fun pruneExpiredLocked() {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            if (isExpired(iterator.next().value.expiresAtEpochSeconds)) {
                iterator.remove()
            }
        }
    }

    private fun isExpired(expiresAtEpochSeconds: Long?): Boolean {
        val exp = expiresAtEpochSeconds ?: return false
        return exp - EXPIRY_SKEW_SECONDS <= clockSeconds()
    }

    companion object {
        const val MAX_ENTRIES = 2
        const val DEFAULT_PREFETCH_HEAD_BYTES = 512 * 1024
        private const val EXPIRY_SKEW_SECONDS = 60L

        val shared: StreamHeadCache = StreamHeadCache()
    }
}

/**
 * Fetches the initial [headBytesTarget] bytes of a resolved HTTPS stream into
 * [StreamHeadCache] using a bounded `Range` request, honoring cooperative
 * cancellation when the queue changes or playback skips.
 */
@OptIn(UnstableApi::class)
internal object StreamHeadPrefetcher {
    private const val READ_BUFFER_BYTES = 16 * 1024

    fun prefetchHead(
        stream: ResolvedAudioStream,
        headBytesTarget: Int = StreamHeadCache.DEFAULT_PREFETCH_HEAD_BYTES,
        headCache: StreamHeadCache = StreamHeadCache.shared,
        isCancelled: () -> Boolean,
    ): Boolean {
        if (isCancelled() || headBytesTarget <= 0) return false
        if (headCache.get(stream.url) != null) return true

        val uri =
            try {
                Media3PlaybackEngine.validateStreamUrl(stream.url)
            } catch (_: Exception) {
                return false
            }
        val (userAgent, otherHeaders) =
            try {
                Media3PlaybackEngine.validateAndPartitionHeaders(stream.headers)
            } catch (_: Exception) {
                return false
            }

        val dataSource =
            DefaultHttpDataSourceFactoryProvider
                .createRawHttpFactory(userAgent, otherHeaders)
                .createDataSource()

        val knownLength =
            stream.contentLengthBytes?.takeIf { it > 0L }
                ?: BoundedRangeDataSource.extractContentLengthFromUri(uri)
        val requestLength =
            if (knownLength != null) {
                minOf(headBytesTarget.toLong(), knownLength)
            } else {
                headBytesTarget.toLong()
            }
        if (requestLength <= 0L) return false

        val spec =
            DataSpec
                .Builder()
                .setUri(uri)
                .setPosition(0L)
                .setLength(requestLength)
                .build()

        return try {
            val openedLength = dataSource.open(spec)
            if (isCancelled() || Thread.currentThread().isInterrupted) return false

            val resolvedTotal =
                knownLength
                    ?: parseTotalLengthFromContentRange(dataSource.responseHeaders)
                    ?: openedLength.takeIf { it > 0L && it != requestLength }
            val expectedBytes = requestLength.toInt()
            val out = ByteArrayOutputStream(expectedBytes.coerceAtMost(READ_BUFFER_BYTES * 4))
            val scratch = ByteArray(READ_BUFFER_BYTES)

            while (out.size() < expectedBytes) {
                if (isCancelled() || Thread.currentThread().isInterrupted) {
                    return false
                }
                val toRead = minOf(scratch.size, expectedBytes - out.size())
                val read = dataSource.read(scratch, 0, toRead)
                if (read == C.RESULT_END_OF_INPUT) break
                if (read > 0) out.write(scratch, 0, read)
            }

            if (isCancelled() || Thread.currentThread().isInterrupted) return false
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) return false
            headCache.put(
                url = stream.url,
                bytes = bytes,
                totalLength = resolvedTotal,
                expiresAtEpochSeconds = stream.expiresAtEpochSeconds,
                videoId = stream.videoId,
            )
            true
        } catch (_: Throwable) {
            false
        } finally {
            try {
                dataSource.close()
            } catch (_: Throwable) {
            }
        }
    }

    internal fun parseTotalLengthFromContentRange(headers: Map<String, List<String>>): Long? {
        val raw =
            headers.entries
                .firstOrNull { it.key.equals("content-range", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?.trim()
                ?: return null
        val slashIdx = raw.lastIndexOf('/')
        if (slashIdx < 0 || slashIdx + 1 >= raw.length) return null
        return raw
            .substring(slashIdx + 1)
            .trim()
            .toLongOrNull()
            ?.takeIf { it > 0L }
    }
}

/**
 * [DataSource] that splits open-ended progressive audio reads into sequential
 * bounded `Range` requests whenever the stream length is known (via
 * [contentLengthHint], the `clen` query parameter, or [StreamHeadCache]).
 *
 * GoogleVideo CDN aggressively paces an unbounded HTTP GET to ~playback speed,
 * causing mid-song stalls when network latency fluctuates; bounded `Range`
 * chunks transfer at line rate so ExoPlayer builds and keeps a healthy buffer.
 * Also serves pre-buffered initial bytes from [StreamHeadCache] when present.
 */
@OptIn(UnstableApi::class)
internal class BoundedRangeDataSource(
    private val upstream: DataSource,
    private val contentLengthHint: Long? = null,
    private val chunkBytesHint: Long? = null,
    private val headCache: StreamHeadCache? = null,
) : DataSource {
    private var baseSpec: DataSpec? = null
    private var position: Long = 0L
    private var bytesRemaining: Long = 0L
    private var chunkRemaining: Long = 0L
    private var chunkOpen: Boolean = false
    private var passthrough: Boolean = false
    private var effectiveChunkBytes: Long = DEFAULT_CHUNK_BYTES
    private var activeHeadEntry: StreamHeadCache.Entry? = null
    private var earlyEndRetries: Int = 0

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        closeCurrentChunk()
        baseSpec = dataSpec
        position = dataSpec.position
        earlyEndRetries = 0

        val urlString = dataSpec.uri.toString()
        val headEntry = headCache?.get(urlString)
        activeHeadEntry = headEntry

        val totalLength =
            contentLengthHint?.takeIf { it > 0L }
                ?: extractContentLengthFromUri(dataSpec.uri)
                ?: headEntry?.totalLength?.takeIf { it > 0L }

        if (totalLength == null) {
            passthrough = true
            chunkOpen = true
            return upstream.open(dataSpec)
        }

        passthrough = false
        if (position >= totalLength) {
            bytesRemaining = 0L
            chunkRemaining = 0L
            return 0L
        }

        val end =
            if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                totalLength
            } else {
                minOf(totalLength, position + dataSpec.length)
            }
        bytesRemaining = (end - position).coerceAtLeast(0L)
        chunkRemaining = 0L
        effectiveChunkBytes = resolveChunkBytes(dataSpec.uri, chunkBytesHint)

        if (bytesRemaining > 0L && (headEntry == null || position >= headEntry.bytes.size.toLong())) {
            openNextChunk()
        }
        return bytesRemaining
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (passthrough) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        val head = activeHeadEntry
        if (head != null && position < head.bytes.size.toLong()) {
            val headAvailable = (head.bytes.size.toLong() - position).coerceAtMost(bytesRemaining)
            val toCopy = minOf(length.toLong(), headAvailable).toInt()
            if (toCopy > 0) {
                System.arraycopy(head.bytes, position.toInt(), buffer, offset, toCopy)
                position += toCopy
                bytesRemaining -= toCopy
                return toCopy
            }
        }

        while (true) {
            if (chunkRemaining <= 0L) {
                closeCurrentChunk()
                if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
                openNextChunk()
            }
            val toRead = minOf(length.toLong(), chunkRemaining, bytesRemaining).toInt()
            val read = upstream.read(buffer, offset, toRead)
            if (read != C.RESULT_END_OF_INPUT) {
                if (read > 0) {
                    position += read
                    chunkRemaining -= read
                    bytesRemaining -= read
                    earlyEndRetries = 0
                }
                return read
            }
            // Server closed the range slightly before chunkRemaining reached 0;
            // reopen from the exact byte offset up to MAX_EARLY_CHUNK_RETRIES.
            closeCurrentChunk()
            chunkRemaining = 0L
            earlyEndRetries += 1
            if (earlyEndRetries > MAX_EARLY_CHUNK_RETRIES) {
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeCurrentChunk()
        baseSpec = null
        activeHeadEntry = null
        bytesRemaining = 0L
        chunkRemaining = 0L
        passthrough = false
        earlyEndRetries = 0
    }

    private fun openNextChunk() {
        val specTemplate = baseSpec ?: return
        val chunkLen = minOf(effectiveChunkBytes, bytesRemaining)
        if (chunkLen <= 0L) {
            chunkRemaining = 0L
            return
        }
        val chunkSpec =
            specTemplate
                .buildUpon()
                .setPosition(position)
                .setLength(chunkLen)
                .build()
        val opened = upstream.open(chunkSpec)
        chunkOpen = true
        chunkRemaining =
            if (opened != C.LENGTH_UNSET.toLong() && opened >= 0L) {
                minOf(chunkLen, opened)
            } else {
                chunkLen
            }
    }

    private fun closeCurrentChunk() {
        if (chunkOpen) {
            chunkOpen = false
            try {
                upstream.close()
            } catch (_: Throwable) {
            }
        }
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val contentLengthHint: Long? = null,
        private val chunkBytesHint: Long? = null,
        private val headCache: StreamHeadCache? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            BoundedRangeDataSource(
                upstream = upstreamFactory.createDataSource(),
                contentLengthHint = contentLengthHint,
                chunkBytesHint = chunkBytesHint,
                headCache = headCache,
            )
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 1024L * 1024L
        const val NARROW_CHUNK_BYTES = 512L * 1024L
        const val MIN_CHUNK_BYTES = 64L * 1024L
        const val MAX_CHUNK_BYTES = 2L * 1024 * 1024L
        private const val MAX_EARLY_CHUNK_RETRIES = 3

        internal fun extractContentLengthFromUri(uri: Uri): Long? =
            uri.getQueryParameter("clen")?.toLongOrNull()?.takeIf { it > 0L }

        internal fun resolveChunkBytes(
            uri: Uri,
            hint: Long?,
        ): Long {
            if (hint != null && hint > 0L) {
                return hint.coerceIn(MIN_CHUNK_BYTES, MAX_CHUNK_BYTES)
            }
            val client = uri.getQueryParameter("c")?.uppercase(Locale.ROOT)
            return if (client == "ANDROID_VR" || client?.startsWith("TVHTML5_SIMPLY") == true) {
                NARROW_CHUNK_BYTES
            } else {
                DEFAULT_CHUNK_BYTES
            }
        }
    }
}
