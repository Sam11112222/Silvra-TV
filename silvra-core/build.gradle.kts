plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "xyz.sam1112220.silvra.core"
    compileSdk = 34
    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true   // required by the Jellyfin FFmpeg decoder AAR
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    api("androidx.core:core-ktx:1.13.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    api("eu.agno3.jcifs:jcifs-ng:2.1.10")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    // Player: Media3 + prebuilt FFmpeg audio decoders (Jellyfin build matching Media3 1.3.1), LibVLC for software video.
    api("androidx.media3:media3-exoplayer:1.3.1")
    api("androidx.media3:media3-datasource-okhttp:1.3.1")
    api("androidx.media3:media3-ui:1.3.1")
    api("org.jellyfin.media3:media3-ffmpeg-decoder:1.3.1+2")
    api("org.videolan.android:libvlc-all:3.6.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
