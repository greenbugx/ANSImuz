plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.ktlint)
}

// Detekt runs through its official CLI because the 2.0.0-alpha.8 Gradle plugin requires
// Kotlin Gradle Plugin API classes that are not exposed on the AGP 9 built-in Kotlin classpath.
val detektCli =
    configurations.create("detektCli") {
        isCanBeConsumed = false
        isCanBeResolved = true
        description = "Detekt CLI used by the detekt and detektBaseline verification tasks."
    }

val detektConfigFile = rootProject.file("config/lint/detekt.yml")
val detektBaselineFile = rootProject.file("config/lint/detekt-baseline.xml")
val detektReportDir =
    layout.buildDirectory
        .dir("reports/detekt")
        .get()
        .asFile
val detektSourceDirs =
    listOf(
        "src/main/kotlin",
        "src/main/java",
        "src/test/kotlin",
        "src/test/java",
        "src/androidTest/kotlin",
        "src/androidTest/java",
    ).map(::file)
val detektSourceFiles =
    files(
        detektSourceDirs.map { dir ->
            fileTree(dir) {
                include("**/*.kt")
            }
        },
    )
val detektInputPaths =
    detektSourceDirs
        .filter(File::isDirectory)
        .joinToString(File.pathSeparator, transform = File::getAbsolutePath)
require(detektInputPaths.isNotEmpty()) {
    "Detekt requires at least one Kotlin source directory under $projectDir."
}
val detektExcludes = "**/build/**,**/generated/**,**/.gradle/**"

dependencies.add("detektCli", libs.detekt.cli)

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

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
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
        // Release signing requires all four ANSIMUZ_RELEASE_* Gradle properties.
        // Debug, lint, and test tasks work for contributors without them.
        val releaseStoreFile = providers.gradleProperty("ANSIMUZ_RELEASE_STORE_FILE").orNull
        val releaseStorePassword = providers.gradleProperty("ANSIMUZ_RELEASE_STORE_PASSWORD").orNull
        val releaseKeyAlias = providers.gradleProperty("ANSIMUZ_RELEASE_KEY_ALIAS").orNull
        val releaseKeyPassword = providers.gradleProperty("ANSIMUZ_RELEASE_KEY_PASSWORD").orNull
        if (
            releaseStoreFile != null &&
            releaseStorePassword != null &&
            releaseKeyAlias != null &&
            releaseKeyPassword != null
        ) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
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

            signingConfigs.findByName("release")?.let {
                signingConfig = it
            }

            // Owner release APKs are signed with the configured real keystore.
        }
    }
}

room {
    // Exports versioned schema JSON for future listening-history migrations.
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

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

tasks.register<JavaExec>("detekt") {
    group = "verification"
    description = "Runs Detekt on app main, unit test, and Android instrumentation test Kotlin sources."
    mainClass.set("dev.detekt.cli.Main")
    classpath = detektCli

    inputs.files(detektSourceFiles).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(detektConfigFile).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(detektBaselineFile).withPathSensitivity(PathSensitivity.RELATIVE)

    val reportFiles =
        mapOf(
            "checkstyle" to File(detektReportDir, "detekt.xml"),
            "html" to File(detektReportDir, "detekt.html"),
            "markdown" to File(detektReportDir, "detekt.md"),
            "sarif" to File(detektReportDir, "detekt.sarif"),
        )
    outputs.files(reportFiles.values)

    args(
        "--input",
        detektInputPaths,
        "--config",
        detektConfigFile.absolutePath,
        "--baseline",
        detektBaselineFile.absolutePath,
        "--analysis-mode",
        "light",
        "--build-upon-default-config",
        "--parallel",
        "--base-path",
        projectDir.absolutePath,
        "--excludes",
        detektExcludes,
        "--fail-on-severity",
        "Error",
    )
    reportFiles.forEach { (reportId, reportFile) ->
        args("--report", "$reportId:${reportFile.absolutePath}")
    }
    doFirst {
        detektReportDir.mkdirs()
    }
}

tasks.register<JavaExec>("detektBaseline") {
    group = "verification"
    description = "Creates or updates the Detekt baseline for app sources at config/lint/detekt-baseline.xml."
    mainClass.set("dev.detekt.cli.Main")
    classpath = detektCli

    inputs.files(detektSourceFiles).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(detektConfigFile).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(detektBaselineFile)

    args(
        "--input",
        detektInputPaths,
        "--config",
        detektConfigFile.absolutePath,
        "--baseline",
        detektBaselineFile.absolutePath,
        "--create-baseline",
        "--analysis-mode",
        "light",
        "--build-upon-default-config",
        "--parallel",
        "--base-path",
        projectDir.absolutePath,
        "--excludes",
        detektExcludes,
        "--fail-on-severity",
        "Never",
    )
}

tasks.matching { it.name == "check" }.configureEach {
    dependsOn("detekt")
}
