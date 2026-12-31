plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A key of your own, if given, so that a new build installs over the old one.
// Without it Android Studio's (or the build machine's) throwaway key is used.
val keystore: String? = System.getenv("LANTERN_KEYSTORE")?.takeIf { it.isNotEmpty() }

android {
    namespace = "lantern.app"
    // the newest Compose asks for the 37.1 headers
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.tdfb.lantern"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }

    signingConfigs {
        getByName("debug") {
            if (keystore != null) {
                storeFile = file(keystore)
                storePassword = System.getenv("LANTERN_KEYSTORE_PASSWORD")
                keyAlias = "lantern"
                keyPassword = System.getenv("LANTERN_KEYSTORE_PASSWORD")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    // leave the list of libraries Google Play wants out of the APK
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(project(":core"))

    val compose = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(compose)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    val camera = "1.7.0"
    implementation("androidx.camera:camera-camera2:$camera")
    implementation("androidx.camera:camera-lifecycle:$camera")
    implementation("androidx.camera:camera-compose:$camera") // not camera-view, which records video too

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
