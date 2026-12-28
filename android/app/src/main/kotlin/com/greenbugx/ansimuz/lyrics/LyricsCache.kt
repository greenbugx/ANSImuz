package com.greenbugx.ansimuz.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Outcome of querying [LyricsCache] before hitting any network provider.
 */
internal sealed interface LyricsCacheLookup {
    /** Valid positive entry (cached lyrics within TTL). */
    data class Hit(
        val lyrics: LyricsResult,
    ) : LyricsCacheLookup

    /** Valid negative entry (all providers previously had a clean miss within 12h). */
    data object NegativeHit : LyricsCacheLookup

    /** No valid entry (absent, expired, or corrupt entry cleaned up). */
    data object Miss : LyricsCacheLookup
}

/**
 * Two-layer lyrics cache:
 * - Layer 1: Bounded in-memory LRU for instant replays and back-skips.
 * - Layer 2: Atomic JSON files under [cacheDir] (`ansimuz/lyrics`) with
 *   `videoId` alias mapping, size-cap eviction, and corrupt-file auto-cleanup.
 *
 * Retention rules:
 * - WORD / LINE synced lyrics: 30 days
 * - PLAIN unsynchronized lyrics: 3 days
 * - Clean negative miss (online, no error/backoff): 12 hours
 */
internal class LyricsCache(
    cacheRootDir: File,
    private val maxMemoryEntries: Int = DEFAULT_MAX_MEMORY_ENTRIES,
    private val maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES,
    private val maxDiskFiles: Int = DEFAULT_MAX_DISK_FILES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val storageDir = File(cacheRootDir, "ansimuz/lyrics")
    private val diskMutex = Mutex()
    private val memoryLock = Any()

    private sealed interface MemoryEntry {
        val expiresAtMs: Long

        data class Positive(
            val lyrics: LyricsResult,
            override val expiresAtMs: Long,
        ) : MemoryEntry

        data class Negative(
            override val expiresAtMs: Long,
        ) : MemoryEntry
    }

    private val lruEntries =
        object : LinkedHashMap<String, MemoryEntry>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MemoryEntry>?): Boolean =
                size > maxMemoryEntries
        }

    private val videoAliasMemory =
        object : LinkedHashMap<String, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > maxMemoryEntries * 2
        }

    suspend fun get(track: LyricsTrack): LyricsCacheLookup =
        withContext(Dispatchers.IO) {
            val canonicalKey = LyricsTextNormalizer.buildCanonicalTrackKey(track)
            val videoId = normalizedVideoId(track)
            val now = clockMs()

            // 1. Check Layer 1 (memory LRU) under canonical key or videoId alias.
            val memKeyToCheck = resolveMemoryKey(canonicalKey, videoId)
            val memHit =
                synchronized(memoryLock) {
                    val entry = lruEntries[memKeyToCheck]
                    if (entry != null && now < entry.expiresAtMs) {
                        if (videoId != null) videoAliasMemory[videoId] = memKeyToCheck
                        entry
                    } else {
                        if (entry != null) lruEntries.remove(memKeyToCheck)
                        null
                    }
                }
            if (memHit != null) {
                return@withContext when (memHit) {
                    is MemoryEntry.Positive -> LyricsCacheLookup.Hit(memHit.lyrics)
                    is MemoryEntry.Negative -> LyricsCacheLookup.NegativeHit
                }
            }

            // 2. Check Layer 2 (atomic disk files) guarded by Mutex.
            diskMutex.withLock {
                var resolvedKey = canonicalKey
                var diskFile = entryFile(resolvedKey)
                if (!diskFile.exists() && videoId != null) {
                    val aliasTarget = readAliasFileLocked(videoId)
                    if (aliasTarget != null) {
                        val aliasFile = entryFile(aliasTarget)
                        if (aliasFile.exists()) {
                            resolvedKey = aliasTarget
                            diskFile = aliasFile
                        }
                    }
                }
                if (!diskFile.exists()) {
                    return@withContext LyricsCacheLookup.Miss
                }

                val parsed = parseDiskFileLocked(diskFile, now)
                if (parsed == null) {
                    // Corrupt, incompatible schema, or expired -> delete cleanly.
                    safeDeleteFile(diskFile)
                    return@withContext LyricsCacheLookup.Miss
                }

                synchronized(memoryLock) {
                    lruEntries[resolvedKey] = parsed
                    if (videoId != null) {
                        videoAliasMemory[videoId] = resolvedKey
                    }
                }

                if (videoId != null && resolvedKey != canonicalKey) {
                    writeAliasFileLocked(videoId, resolvedKey)
                }

                when (parsed) {
                    is MemoryEntry.Positive -> LyricsCacheLookup.Hit(parsed.lyrics)
                    is MemoryEntry.Negative -> LyricsCacheLookup.NegativeHit
                }
            }
        }

    suspend fun putHit(
        track: LyricsTrack,
        result: LyricsResult,
    ) {
        withContext(Dispatchers.IO) {
            val canonicalKey = LyricsTextNormalizer.buildCanonicalTrackKey(track)
            val videoId = normalizedVideoId(track)
            val now = clockMs()
            val ttl =
                when (result.syncType) {
                    SyncType.WORD, SyncType.LINE -> SYNCED_TTL_MS
                    SyncType.PLAIN -> PLAIN_TTL_MS
                }
            val expiresAt = now + ttl
            val entry = MemoryEntry.Positive(result, expiresAt)

            synchronized(memoryLock) {
                lruEntries[canonicalKey] = entry
                if (videoId != null) {
                    videoAliasMemory[videoId] = canonicalKey
                }
            }

            diskMutex.withLock {
                ensureDirLocked()
                val json =
                    encodePositiveJson(
                        key = canonicalKey,
                        result = result,
                        createdAtMs = now,
                        expiresAtMs = expiresAt,
                    )
                atomicWriteLocked(entryFile(canonicalKey), json.toString())
                if (videoId != null) {
                    writeAliasFileLocked(videoId, canonicalKey)
                }
                evictDiskIfNeededLocked(protectedKeys = setOf(canonicalKey))
            }
        }
    }

    suspend fun putNegativeMiss(track: LyricsTrack) {
        withContext(Dispatchers.IO) {
            val canonicalKey = LyricsTextNormalizer.buildCanonicalTrackKey(track)
            val videoId = normalizedVideoId(track)
            val now = clockMs()
            val expiresAt = now + NEGATIVE_MISS_TTL_MS
            val entry = MemoryEntry.Negative(expiresAt)

            synchronized(memoryLock) {
                lruEntries[canonicalKey] = entry
                if (videoId != null) {
                    videoAliasMemory[videoId] = canonicalKey
                }
            }

            diskMutex.withLock {
                ensureDirLocked()
                val json =
                    JSONObject().apply {
                        put("schemaVersion", SCHEMA_VERSION)
                        put("type", "negative")
                        put("canonicalKey", canonicalKey)
                        put("createdAtMs", now)
                        put("expiresAtMs", expiresAt)
                    }
                atomicWriteLocked(entryFile(canonicalKey), json.toString())
                if (videoId != null) {
                    writeAliasFileLocked(videoId, canonicalKey)
                }
                evictDiskIfNeededLocked(protectedKeys = setOf(canonicalKey))
            }
        }
    }

    suspend fun clear() {
        withContext(Dispatchers.IO) {
            synchronized(memoryLock) {
                lruEntries.clear()
                videoAliasMemory.clear()
            }
            diskMutex.withLock {
                if (storageDir.exists()) {
                    storageDir.listFiles()?.forEach { file ->
                        safeDeleteFile(file)
                    }
                }
            }
        }
    }

    private fun resolveMemoryKey(
        canonicalKey: String,
        videoId: String?,
    ): String {
        synchronized(memoryLock) {
            if (lruEntries.containsKey(canonicalKey)) return canonicalKey
            if (videoId != null) {
                val aliased = videoAliasMemory[videoId]
                if (aliased != null && lruEntries.containsKey(aliased)) {
                    return aliased
                }
            }
            return canonicalKey
        }
    }

    private fun normalizedVideoId(track: LyricsTrack): String? = track.videoId?.trim()?.takeIf { it.isNotEmpty() }

    private fun entryFile(canonicalKey: String): File = File(storageDir, "$canonicalKey.json")

    private fun aliasFile(videoId: String): File =
        File(storageDir, "alias_${LyricsTextNormalizer.sha256Hex(videoId)}.alias")

    private fun ensureDirLocked() {
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
    }

    private fun readAliasFileLocked(videoId: String): String? {
        val file = aliasFile(videoId)
        if (!file.exists()) return null
        return runCatching {
            val content = file.readText(Charsets.UTF_8).trim()
            if (content.length == 64 && content.all { it in '0'..'9' || it in 'a'..'f' }) {
                content
            } else {
                file.delete()
                null
            }
        }.getOrElse {
            safeDeleteFile(file)
            null
        }
    }

    private fun safeDeleteFile(file: File) {
        try {
            file.delete()
        } catch (_: Throwable) {
            // Best-effort cleanup.
        }
    }

    private fun writeAliasFileLocked(
        videoId: String,
        canonicalKey: String,
    ) {
        ensureDirLocked()
        atomicWriteLocked(aliasFile(videoId), canonicalKey)
    }

    private fun atomicWriteLocked(
        target: File,
        content: String,
    ) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Throwable) {
                    // Best-effort fd sync on platforms/filesystems without sync support.
                }
            }
            if (!temp.renameTo(target)) {
                if (target.exists()) {
                    target.delete()
                }
                if (!temp.renameTo(target)) {
                    target.writeText(content, Charsets.UTF_8)
                    temp.delete()
                }
            }
        } catch (t: Throwable) {
            safeDeleteFile(temp)
            throw t
        }
    }

    private fun parseDiskFileLocked(
        file: File,
        nowMs: Long,
    ): MemoryEntry? {
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            if (obj.optInt("schemaVersion", -1) != SCHEMA_VERSION) return@runCatching null
            val expiresAtMs = obj.optLong("expiresAtMs", -1L)
            if (expiresAtMs <= nowMs) return@runCatching null

            when (obj.optString("type", "")) {
                "negative" -> MemoryEntry.Negative(expiresAtMs)
                "positive" -> {
                    val result = decodeLyricsResult(obj.getJSONObject("lyrics")) ?: return@runCatching null
                    MemoryEntry.Positive(result, expiresAtMs)
                }
                else -> null
            }
        }.getOrNull()
    }

    private fun evictDiskIfNeededLocked(protectedKeys: Set<String>) {
        val allFiles =
            storageDir
                .listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".tmp") }
                ?.toMutableList()
                ?: return

        var totalBytes = allFiles.sumOf { it.length() }
        var totalCount = allFiles.size
        if (totalBytes <= maxDiskBytes && totalCount <= maxDiskFiles) return

        // Sort oldest first.
        allFiles.sortBy { it.lastModified() }
        val protectedNames = protectedKeys.map { "$it.json" }.toSet()

        for (file in allFiles) {
            if (totalBytes <= maxDiskBytes && totalCount <= maxDiskFiles) break
            if (file.name in protectedNames) continue
            val len = file.length()
            if (file.delete()) {
                totalBytes -= len
                totalCount -= 1
            }
        }
    }

    private fun encodePositiveJson(
        key: String,
        result: LyricsResult,
        createdAtMs: Long,
        expiresAtMs: Long,
    ): JSONObject =
        JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("type", "positive")
            put("canonicalKey", key)
            put("createdAtMs", createdAtMs)
            put("expiresAtMs", expiresAtMs)
            put("lyrics", encodeLyricsResult(result))
        }

    private fun encodeLyricsResult(result: LyricsResult): JSONObject {
        val linesArray = JSONArray()
        for (line in result.lines) {
            linesArray.put(encodeLine(line, allowBackground = true))
        }

        return JSONObject().apply {
            put("source", result.source)
            put("providerId", result.providerId.id)
            put("attribution", result.attribution)
            put("syncType", result.syncType.name)
            put("title", result.title)
            put("artist", result.artist)
            if (result.album != null) put("album", result.album)
            if (result.isrc != null) put("isrc", result.isrc)
            if (result.durationSeconds != null) put("durationSeconds", result.durationSeconds)
            if (result.language != null) put("language", result.language)
            put("plainLyrics", result.plainLyrics)
            put("lines", linesArray)
        }
    }

    private fun encodeLine(
        line: LyricLine,
        allowBackground: Boolean,
    ): JSONObject {
        val wordsArray = JSONArray()
        for (word in line.words) {
            val sylArray = JSONArray()
            for (syl in word.syllables) {
                sylArray.put(
                    JSONObject().apply {
                        put("text", syl.text)
                        if (syl.startMs != null) put("startMs", syl.startMs)
                        if (syl.endMs != null) put("endMs", syl.endMs)
                    },
                )
            }
            wordsArray.put(
                JSONObject().apply {
                    put("text", word.text)
                    if (word.startMs != null) put("startMs", word.startMs)
                    if (word.endMs != null) put("endMs", word.endMs)
                    if (sylArray.length() > 0) put("syllables", sylArray)
                },
            )
        }
        return JSONObject().apply {
            put("text", line.text)
            if (line.startMs != null) put("startMs", line.startMs)
            if (line.endMs != null) put("endMs", line.endMs)
            if (line.isBackground) put("isBackground", true)
            if (line.singer != 0) put("singer", line.singer)
            if (wordsArray.length() > 0) put("words", wordsArray)
            if (allowBackground && line.background != null) {
                put("background", encodeLine(line.background, allowBackground = false))
            }
        }
    }

    private fun decodeLyricsResult(obj: JSONObject): LyricsResult? {
        val providerId = LyricsProviderId.fromId(obj.getString("providerId")) ?: return null
        val syncType = runCatching { SyncType.valueOf(obj.getString("syncType")) }.getOrNull() ?: return null
        val linesArray = obj.getJSONArray("lines")
        val lines = ArrayList<LyricLine>(linesArray.length())

        for (i in 0 until linesArray.length()) {
            val lObj = linesArray.getJSONObject(i)
            lines += decodeLine(lObj, allowBackground = true)
        }
        if (lines.isEmpty()) return null

        return LyricsResult(
            source = obj.getString("source"),
            providerId = providerId,
            attribution = obj.getString("attribution"),
            syncType = syncType,
            lines = lines,
            title = obj.getString("title"),
            artist = obj.optString("artist", ""),
            album = obj.optString("album", "").takeIf { it.isNotEmpty() },
            isrc = obj.optString("isrc", "").takeIf { it.isNotEmpty() },
            durationSeconds = obj.optDouble("durationSeconds", Double.NaN).takeIf { !it.isNaN() && it > 0.0 },
            language = obj.optString("language", "").takeIf { it.isNotEmpty() },
            plainLyrics = obj.optString("plainLyrics", ""),
        )
    }

    private fun decodeLine(
        lObj: JSONObject,
        allowBackground: Boolean,
    ): LyricLine {
        val wordsArray = lObj.optJSONArray("words")
        val words =
            if (wordsArray != null) {
                buildList(wordsArray.length()) {
                    for (j in 0 until wordsArray.length()) {
                        val wObj = wordsArray.getJSONObject(j)
                        val sylArray = wObj.optJSONArray("syllables")
                        val syllables =
                            if (sylArray != null) {
                                buildList(sylArray.length()) {
                                    for (k in 0 until sylArray.length()) {
                                        val sObj = sylArray.getJSONObject(k)
                                        add(
                                            LyricSyllable(
                                                text = sObj.getString("text"),
                                                startMs = sObj.optLong("startMs", -1L).takeIf { it >= 0L },
                                                endMs = sObj.optLong("endMs", -1L).takeIf { it >= 0L },
                                            ),
                                        )
                                    }
                                }
                            } else {
                                emptyList()
                            }
                        add(
                            LyricWord(
                                text = wObj.getString("text"),
                                startMs = wObj.optLong("startMs", -1L).takeIf { it >= 0L },
                                endMs = wObj.optLong("endMs", -1L).takeIf { it >= 0L },
                                syllables = syllables,
                            ),
                        )
                    }
                }
            } else {
                emptyList()
            }
        val nestedBg =
            if (allowBackground) {
                lObj.optJSONObject("background")?.let { decodeLine(it, allowBackground = false) }
            } else {
                null
            }
        return LyricLine(
            text = lObj.getString("text"),
            startMs = lObj.optLong("startMs", -1L).takeIf { it >= 0L },
            endMs = lObj.optLong("endMs", -1L).takeIf { it >= 0L },
            words = words,
            isBackground = lObj.optBoolean("isBackground", false),
            singer = lObj.optInt("singer", 0),
            background = nestedBg,
        )
    }

    companion object {
        const val SCHEMA_VERSION = 2
        const val DEFAULT_MAX_MEMORY_ENTRIES = 24
        const val DEFAULT_MAX_DISK_BYTES = 16L * 1024L * 1024L
        const val DEFAULT_MAX_DISK_FILES = 500
        const val SYNCED_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val PLAIN_TTL_MS = 3L * 24L * 60L * 60L * 1000L
        const val NEGATIVE_MISS_TTL_MS = 12L * 60L * 60L * 1000L
    }
}
