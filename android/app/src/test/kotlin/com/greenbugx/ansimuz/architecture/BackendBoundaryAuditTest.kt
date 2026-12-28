package com.greenbugx.ansimuz.architecture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static boundary checks for the Kotlin-native Android backend.
 *
 * These complement the behavioral tests by proving the Android production
 * sources contain no Python/Chaquopy/`yt-dlp`/QuickJS runtime path, no lyrics
 * calls from music/recommendation/playback code, and no stream-resolver
 * dependency in the Home feed or Monochrome layers.
 */
class BackendBoundaryAuditTest {
    private val appDir: File =
        run {
            val cwd = File(System.getProperty("user.dir") ?: ".").absoluteFile
            var candidate: File? = cwd
            while (candidate != null) {
                if (File(candidate, "src/main/kotlin").isDirectory) return@run candidate
                if (File(candidate, "app/src/main/kotlin").isDirectory) {
                    return@run File(candidate, "app")
                }
                candidate = candidate.parentFile
            }
            error("Could not locate Android app module from $cwd")
        }

    private fun kotlinSources(relativeDir: String): List<File> {
        val root = File(appDir, relativeDir)
        if (!root.exists()) return emptyList()
        return root
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
    }

    private fun stripKotlinComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var blockDepth = 0
        var inString = false
        var inChar = false
        var escaped = false
        var lineComment = false
        while (i < source.length) {
            val c = source[i]
            val next = source.getOrNull(i + 1)
            if (lineComment) {
                if (c == '\n') {
                    lineComment = false
                    out.append(c)
                }
                i++
                continue
            }
            if (blockDepth > 0) {
                if (c == '/' && next == '*') {
                    blockDepth++
                    i += 2
                } else if (c == '*' && next == '/') {
                    blockDepth--
                    i += 2
                } else {
                    i++
                }
                continue
            }
            if (inString) {
                out.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"' && !(source.getOrNull(i + 1) == '"' && source.getOrNull(i + 2) == '"')) {
                    inString = false
                }
                i++
                continue
            }
            if (inChar) {
                out.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '\'') {
                    inChar = false
                }
                i++
                continue
            }
            when {
                c == '/' && next == '/' -> {
                    lineComment = true
                    i += 2
                }
                c == '/' && next == '*' -> {
                    blockDepth = 1
                    i += 2
                }
                c == '"' -> {
                    inString = true
                    out.append(c)
                    i++
                }
                c == '\'' -> {
                    inChar = true
                    out.append(c)
                    i++
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun allProductionCode(): Map<File, String> =
        kotlinSources("src/main/kotlin").associateWith {
            stripKotlinComments(it.readText(Charsets.UTF_8))
        }

    @Test
    fun androidProductionDoesNotShipLegacyPythonChaquopyOrQuickJsArtifacts() {
        val forbiddenPaths =
            listOf(
                "src/main/python",
                "src/test/python",
                "src/main/jniLibs",
                "scripts",
                "third_party/quickjs-ng",
            )
        for (path in forbiddenPaths) {
            assertFalse("Legacy artifact directory must stay removed: $path", File(appDir, path).exists())
        }
        val mainTree = File(appDir, "src/main")
        val strayFiles =
            mainTree
                .walkTopDown()
                .filter { it.isFile }
                .map { it.name.lowercase() }
                .toList()
        assertTrue("No Python sources in Android main", strayFiles.none { it.endsWith(".py") })
        assertTrue("No QuickJS native binary in Android main", strayFiles.none { it.contains("qjs") })
    }

    @Test
    fun androidProductionCodeHasNoPythonBridgeChaquopyOrYtDlpRuntimeCalls() {
        val forbiddenTokens =
            listOf(
                "com.chaquo",
                "chaquopy",
                "python.getinstance",
                "libqjs",
                "quickjs",
                "yt_dlp",
                "ansimuz.music.bridge",
                "backend/bridge",
                "getmodule(",
                "callattr(",
            )
        for ((file, code) in allProductionCode()) {
            val lower = code.lowercase()
            for (token in forbiddenTokens) {
                assertFalse(
                    "${file.relativeTo(appDir)} must not reference legacy token '$token'",
                    lower.contains(token),
                )
            }
        }
    }

    @Test
    fun buildConfigurationUsesPinnedNativeDependenciesOnly() {
        val gradleFiles =
            listOf(
                File(appDir, "build.gradle.kts"),
                File(appDir, "proguard-rules.pro"),
                File(appDir, "src/main/AndroidManifest.xml"),
                File(appDir.parentFile, "gradle/libs.versions.toml"),
                File(appDir.parentFile, "settings.gradle.kts"),
                File(appDir.parentFile, "gradle.properties"),
            )
        val forbidden = listOf("chaquopy", "com.chaquo", "quickjs", "yt-dlp", "yt_dlp", "libqjs", "python")
        for (file in gradleFiles) {
            assertTrue("Expected build file ${file.path}", file.isFile)
            val lower = file.readText(Charsets.UTF_8).lowercase()
            for (token in forbidden) {
                assertFalse("${file.name} must not mention legacy token '$token'", lower.contains(token))
            }
        }
        val versions = File(appDir.parentFile, "gradle/libs.versions.toml").readText(Charsets.UTF_8)
        assertTrue(
            "InnerTubeX must stay pinned to the reviewed post-v0.14.0 commit",
            versions.contains("innertubex = \"c49be6d7f7e00763bbe2879e0e16c0ef01ab3b2e\""),
        )
        assertTrue(
            "Stream resolver version label must match the pinned InnerTubeX commit",
            File(
                appDir,
                "src/main/kotlin/com/greenbugx/ansimuz/music/stream/InnerTubeXStreamResolver.kt",
            ).readText(Charsets.UTF_8).contains("LIBRARY_VERSION = \"0.14.0+c49be6d7\""),
        )
        assertTrue(versions.contains("ktor = \"3.6.2\""))
        assertTrue(versions.contains("room = \"2.8.5\""))
    }

    @Test
    fun homeAndMonochromeLayersDoNotDependOnStreamResolutionOrLyrics() {
        val homeAndMonochrome =
            kotlinSources("src/main/kotlin/com/greenbugx/ansimuz/home") +
                kotlinSources("src/main/kotlin/com/greenbugx/ansimuz/music/monochrome")
        assertTrue(homeAndMonochrome.isNotEmpty())
        val forbidden =
            listOf(
                "audiostreamresolver",
                "innertubexstreamresolver",
                "resolveyoutubestream",
                "refreshyoutubestream",
                "streamresolver",
                "lyrics",
            )
        for (file in homeAndMonochrome) {
            val code = stripKotlinComments(file.readText(Charsets.UTF_8)).lowercase()
            for (token in forbidden) {
                assertFalse(
                    "${file.relativeTo(appDir)} must not depend on '$token'",
                    code.contains(token),
                )
            }
        }
    }

    @Test
    fun onlyPlaybackServiceCallsStreamResolutionAndBackendHasNoLyricsCode() {
        val resolutionFiles =
            allProductionCode()
                .filterValues { it.contains("resolveYouTubeStream") || it.contains("refreshYouTubeStream") }
                .keys
                .map { it.relativeTo(appDir).invariantSeparatorsPath }
                .sorted()
        assertTrue(resolutionFiles.contains("src/main/kotlin/com/greenbugx/ansimuz/music/MusicBackendClient.kt"))
        assertTrue(resolutionFiles.contains("src/main/kotlin/com/greenbugx/ansimuz/playback/AnsimuzPlaybackService.kt"))
        for (path in resolutionFiles) {
            assertTrue(
                "Stream resolution must stay confined to backend plus playback service, found in $path",
                path == "src/main/kotlin/com/greenbugx/ansimuz/music/MusicBackendClient.kt" ||
                    path == "src/main/kotlin/com/greenbugx/ansimuz/playback/AnsimuzPlaybackService.kt",
            )
        }
        val backendPackages =
            listOf(
                "src/main/kotlin/com/greenbugx/ansimuz/music",
                "src/main/kotlin/com/greenbugx/ansimuz/home",
                "src/main/kotlin/com/greenbugx/ansimuz/history",
                "src/main/kotlin/com/greenbugx/ansimuz/playback",
            )
        for (packageDir in backendPackages) {
            for (file in kotlinSources(packageDir)) {
                val code = stripKotlinComments(file.readText(Charsets.UTF_8)).lowercase()
                assertFalse(
                    "${file.relativeTo(appDir)} must not contain lyrics integration",
                    code.contains("lyrics"),
                )
            }
        }
    }

    @Test
    fun homeFeedDoesNotCallStreamResolutionFromFeedEntryPoints() {
        val client =
            stripKotlinComments(
                File(appDir, "src/main/kotlin/com/greenbugx/ansimuz/music/MusicBackendClient.kt")
                    .readText(Charsets.UTF_8),
            )
        val feedMarker = client.indexOf("private fun feedJson(")
        assertTrue("feedJson must exist", feedMarker >= 0)
        val feedBody =
            client.substring(
                feedMarker,
                client
                    .indexOf("@Suppress(\"UNUSED_PARAMETER\")", feedMarker)
                    .takeIf { it > feedMarker } ?: (feedMarker + 1200).coerceAtMost(client.length),
            )
        assertFalse("Home/Explore feed loading must not resolve streams", feedBody.contains("streamResolver"))
        assertFalse("Home/Explore feed loading must not call InnerTubeX", feedBody.contains("InnerTubeX"))
    }
}
