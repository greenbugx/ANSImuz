plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.chaquopy)
}

val generatedBackendPythonDir = layout.buildDirectory.dir("generated/ansimuzBackendPython")

// Package only the YouTube resolver backend modules directly from ../backend so
// Android shares the single source of truth without copying desktop-only
// providers (Spotify, YouTube Music search, lyrics, artwork) or tests.
val syncBackendPythonSources = tasks.register<Sync>("syncBackendPythonSources") {
    from(rootProject.file("../backend")) {
        include("exceptions.py")
        include("providers/ytdlp/*.py")
    }
    into(generatedBackendPythonDir)
    doLast {
        val providersInit = generatedBackendPythonDir.get().file("providers/__init__.py").asFile
        providersInit.parentFile.mkdirs()
        if (!providersInit.exists()) {
            providersInit.writeText("\"\"\"Subset of ANSImuz backend providers packaged for Android.\"\"\"\n")
        }
    }
}

android {
    namespace = "com.greenbugx.ansimuz"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.greenbugx.ansimuz"

        minSdk = 24
        targetSdk = 35

        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            // Required so Android extracts libqjs.so into applicationInfo.nativeLibraryDir
            // with execute permissions for subprocess execution under targetSdk 35 / API 29+.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.activity.compose)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

chaquopy {
    defaultConfig {
        version = "3.14"

        pip {
            // Exact YouTube resolver dependencies pinned in ../requirements.lock.
            install("yt-dlp==2026.11.23")
            install("yt-dlp-ejs==0.8.0")
            install("requests==2.34.2")
            install("urllib3==2.8.0")
            install("certifi==2026.11.20")
            install("idna==3.20")
            install("charset-normalizer==3.5.3")

            // Retained during QuickJS-NG / yt-dlp-ejs validation phase.
            install("../third_party/quickjs/quickjs-1.19.4-cp314-cp314-android_24_arm64_v8a.whl")
        }
    }

    sourceSets {
        getByName("main") {
            srcDir(generatedBackendPythonDir)
        }
    }
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("PythonSources") }.configureEach {
    dependsOn(syncBackendPythonSources)
}
