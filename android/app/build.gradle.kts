plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.chaquopy)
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

        ndk {
                abiFilters += "arm64-v8a"
        }
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.activity.compose)
}

chaquopy {
    defaultConfig {
        version = "3.14"

        pip {
            install("../third_party/quickjs/quickjs-1.19.4-cp314-cp314-android_24_arm64_v8a.whl")
        }
    }
}
