import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing comes from keystore.properties (gitignored, see keystore.properties.example). Without that file a
// release build falls back to the debug key, so a fresh clone still builds; published updates must use the release key.
val releaseSigning = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val hasReleaseKey = !releaseSigning.getProperty("storeFile").isNullOrBlank()

// App version: bump both for every GitHub Release (the updater compares the tag with versionName; Android needs a
// higher versionCode to install over the old app).
val appVersionName = "1.0.0"
val appVersionCode = 1

// APK file name: Silvra-TV-Modern-v<version>-release.apk (upload it as the GitHub Release asset).
base { archivesName.set("Silvra-TV-Modern-v$appVersionName") }

android {
    namespace = "xyz.sam1112220.silvra.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "xyz.sam1112220.silvra.tv"
        minSdk = 28          // Android 9.0+, like VidHub TV
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKey) {
                storeFile = file(releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true   // required by the Jellyfin FFmpeg decoder AAR
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs { useLegacyPackaging = true }   // compressed native libraries: smaller APK
        resources {
            excludes += listOf("META-INF/versions/**", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.kotlin_module", "module-info.class", "META-INF/BCKEY.*")
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// Android 7+ treats values-zh as Simplified script; generate the Traditional-Chinese locales from it.
val zhVariantsDir = layout.buildDirectory.dir("generated/res/zhVariants").get().asFile
val copyZhVariants = tasks.register("copyZhVariants") {
    val source = file("src/main/res/values-zh/strings.xml")
    inputs.file(source)
    outputs.dir(zhVariantsDir)
    doLast {
        listOf("values-zh-rTW", "values-zh-rHK", "values-zh-rMO").forEach { d ->
            val dir = File(zhVariantsDir, d).apply { mkdirs() }
            source.copyTo(File(dir, "strings.xml"), overwrite = true)
        }
    }
}
android.sourceSets.getByName("main").res.srcDir(zhVariantsDir)
tasks.named("preBuild") { dependsOn(copyZhVariants) }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Remote-control receiver (HTTP JSON-RPC + WebSocket); started only while its toggle is on.
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    testImplementation("junit:junit:4.13.2")
}
