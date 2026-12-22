plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.chaquopy)
}

val generatedBackendPythonDir = layout.buildDirectory.dir("generated/ansimuzBackendPython")

// Package only Android-compatible backend modules directly from ../backend so
// Android shares the single source of truth without copying desktop-only
// providers (lyrics, artwork/Pillow, ytmusic wrapper which imports Pillow) or tests.
val syncBackendPythonSources = tasks.register<Sync>("syncBackendPythonSources") {
    from(rootProject.file("../backend")) {
        include("exceptions.py")
        include("providers/ytdlp/*.py")
        include("providers/spotify/*.py")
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

    composeCompiler {
        if (providers.gradleProperty("composeCompilerReports").orNull == "true") {
            val reportsDir = layout.buildDirectory.dir("compose_compiler")
            reportsDestination.set(reportsDir)
            metricsDestination.set(reportsDir)
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("debug")
        }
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
    implementation(libs.coil.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.session)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

chaquopy {
    defaultConfig {
        version = "3.14"

        pip {
            // Exact YouTube resolver and pure-Python search dependencies pinned in ../requirements.lock.
            install("yt-dlp==2026.11.23")
            install("yt-dlp-ejs==0.8.0")
            install("ytmusicapi==1.12.4")
            install("spotifyscraper==3.9.2")
            install("httpx==0.29.0")
            install("httpcore==1.0.9")
            install("h11==0.16.0")
            install("anyio==4.16.0")
            install("typing-extensions==4.16.0")
            install("requests==2.34.2")
            install("urllib3==2.8.0")
            install("certifi==2026.11.20")
            install("idna==3.20")
            install("charset-normalizer==3.5.3")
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
