plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.example.myplayer"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.myplayer"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        // Filled from the GitHub secret OPENSUBTITLES_KEY while building
        buildConfigField("String", "OS_KEY", "\"${System.getenv("OPENSUBTITLES_KEY") ?: ""}\"")
        // Phone processors only, so the APK is smaller
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    signingConfigs {
        getByName("debug") {
            val key = rootProject.file("debug.keystore")
            if (key.exists()) {
                storeFile = key
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes {
        // Same signing key as before, so it installs over the old app
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
    lint { checkReleaseBuilds = false }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.0")
}
