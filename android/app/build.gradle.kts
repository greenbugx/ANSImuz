plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

val releaseStoreFile = providers.gradleProperty("ANSIMUZ_RELEASE_STORE_FILE").get()
val releaseStorePassword = providers.gradleProperty("ANSIMUZ_RELEASE_STORE_PASSWORD").get()
val releaseKeyAlias = providers.gradleProperty("ANSIMUZ_RELEASE_KEY_ALIAS").get()
val releaseKeyPassword = providers.gradleProperty("ANSIMUZ_RELEASE_KEY_PASSWORD").get()

android {
    namespace = "com.greenbugx.ansimuz"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.greenbugx.ansimuz"

        minSdk = 24
        targetSdk = 35

        versionCode = 3
        versionName = "1.0.0-alpha.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    sourceSets {
        // Export schemas are also packaged for Room MigrationTestHelper.
        getByName("androidTest").assets.directories.add("$projectDir/schemas")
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

    signingConfigs {
        create("release") {
            storeFile = file(
                providers.gradleProperty("ANSIMUZ_RELEASE_STORE_FILE").get()
            )
            storePassword =
                providers.gradleProperty("ANSIMUZ_RELEASE_STORE_PASSWORD").get()
            keyAlias =
                providers.gradleProperty("ANSIMUZ_RELEASE_KEY_ALIAS").get()
            keyPassword =
                providers.gradleProperty("ANSIMUZ_RELEASE_KEY_PASSWORD").get()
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

            signingConfig = signingConfigs.getByName("release")

            // Release APKs use the configured real release keystore.
        }
    }

}

room {
    // Exports versioned schema JSON for future listening-history migrations.
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.activity.compose)
    implementation(libs.coil.compose)
    implementation(libs.lottie.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.session)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Pinned Kotlin-native YouTube InnerTube/catalog and stream extraction stack.
    implementation(libs.innertubex)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.org.json)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)
}
