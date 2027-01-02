import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

// Optional dev defaults in apps/android/spike.properties (git-ignored). They only prefill the
// login screen of the debug build; release builds get empty defaults.
val devProps = Properties().apply {
    val f = rootProject.file("spike.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun devProp(key: String): String = devProps.getProperty(key) ?: ""

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("app/compose-stability.conf"))
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(17) }
}

android {
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // The suite runs in one JVM: Gradle's own 512 MB ran out (2026-12-16, with tests that run a real player and look
        // at drawn frames), and the run died of OutOfMemoryError with no test failed.
        unitTests.all { it.maxHeapSize = "2g" }
    }
    namespace = "tv.roxy.tv"
    compileSdk = 37 // current AndroidX (okhttp-android 5.5, etc.) requires API 37+ to compile

    defaultConfig {
        applicationId = "tv.roxy.tv"
        minSdk = 28
        targetSdk = 36
        versionCode = 395
        versionName = "0.8.67"

        buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
        buildConfigField("String", "DEFAULT_USERNAME", "\"\"")
        buildConfigField("String", "DEFAULT_PASSWORD", "\"\"")

        ndk {
            // libmpv AAR ships four ABIs; TVs are arm. Drop x86 to keep the APK small.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"${devProp("server.url")}\"")
            buildConfigField("String", "DEFAULT_USERNAME", "\"${devProp("server.username")}\"")
            buildConfigField("String", "DEFAULT_PASSWORD", "\"${devProp("server.password")}\"")
        }
        release {
            // Never ship dev defaults (spike.properties) in a published build.
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
            buildConfigField("String", "DEFAULT_USERNAME", "\"\"")
            buildConfigField("String", "DEFAULT_PASSWORD", "\"\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The debug app (same id and key, so it installs over it and keeps the
        // sign-in) built the release way: R8, no debug checks. What the TV is measured with.
        create("perf") {
            initWith(getByName("debug"))
            isDebuggable = false
            // perf builds are what gets published to the in-app update channel: the dev
            // defaults from spike.properties (debug only) must never end up in one.
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
            buildConfigField("String", "DEFAULT_USERNAME", "\"\"")
            buildConfigField("String", "DEFAULT_PASSWORD", "\"\"")
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            matchingFallbacks += listOf("release", "debug")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // Fonts stay uncompressed in the APK: libmpv's fonts are copied out at first start, and
    // a stored asset copies without inflating.
    androidResources {
        noCompress += listOf("ttf", "otf", "ttc")
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs { useLegacyPackaging = false }
    }
}

dependencies {
    // Guava comes with Media3 (33.3.1 there), which has GHSA-xxph-c9ww-hj94 (deserializing its collections
    // allocates without bound): held at the release that fixes it until Media3 brings a newer one itself.
    constraints {
        implementation("com.google.guava:guava:33.8.0-android") { because("GHSA-xxph-c9ww-hj94, fixed in 33.7.2") }
    }
    implementation(libs.androidx.core)
    // Installs src/main/baseline-prof.txt on sideloaded installs (no Play Store to do it).
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // Sign in a TV: the phone's QR scanner (CameraX + ML Kit's bundled barcode model).
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.tv.material)
    // Android TV's Watch Next store (the launcher's "Continue watching" row).
    implementation("androidx.tvprovider:tvprovider:1.1.0")
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // libmpv: our build of libmpv-android v1.0.0 with libplacebo 7.387.0 (GL sync leak and AV1
    // film-grain fixes) and libass 0.17.5 with upstream's fixes since and the web's threads (it
    // renders a frame's events on four; libass/0001-0002, mpv/0015; p16); mpv 0.42.0. With Roxy's
    // patches (tools/libmpv-patches, each checked in the AAR by LibmpvPatchTest): FFmpeg's
    // MediaCodec decoder ends its stream, mpv draws its subtitles on a second surface over a
    // native-HDR picture (MPVLib.attachOsdSurface), its sound output's and subtitles' fixes
    // (mpv/0002-0007), and styled subtitles that do not hold the picture: libass says how long a
    // frame of them stands and a thread of their own renders them (libass/0003, mpv/0008, 0009,
    // 0013); a frame of them many times the picture's size is drawn into one picture before the
    // GPU gets it, the GPU's texture for them is let go at a new file (mpv/0010, 0011); the sound's
    // start after a seek as its timestamps measured it (mpv/0014); HTTPS streams verified against
    // the system's certificates (ffmpeg/0003, mpv/0016). Recipe: tools/build-libmpv.md.
    implementation(files("libs/libmpv-roxy-1.0.0-pl7.387-p26.aar"))
    implementation(libs.timber)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)
    // JVM unit tests (src/test): ./gradlew testDebugUnitTest
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // Screens drawn on the JVM (no device): ROXY_SHOTS=1 ./gradlew testDebugUnitTest --tests '*Shots*'
    // writes PNGs to app/build/shots. Skipped otherwise (CI included).
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(libs.androidx.media3.test.utils)
    testImplementation(libs.androidx.media3.test.utils.robolectric)
    testImplementation("androidx.compose.ui:ui-test-junit4:1.12.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.12.1")
}
