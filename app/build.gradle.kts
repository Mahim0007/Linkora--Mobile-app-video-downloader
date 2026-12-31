plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.linkora"
    compileSdk = 35

    val testAbiProp = findProperty("testAbi") as String?

    defaultConfig {
        applicationId = "app.linkora"
        minSdk = 24
        targetSdk = 35
        versionCode = 32
        versionName = "1.5.1"
        if (testAbiProp != null) {
            // Emulator CI passes -PtestAbi=x86_64 to build a single release APK.
            ndk {
                abiFilters += listOf(testAbiProp)
            }
        }
    }

    if (testAbiProp == null) {
        // Per-ABI split APKs: keeps modern 64-bit phones at ~55 MB while
        // shipping a separate ~50 MB 32-bit APK for devices with 32-bit Android
        // userland (e.g. Samsung Galaxy F13 / A13 / M13).
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a")
                isUniversalApk = false
            }
        }
    }

    applicationVariants.all {
        if (testAbiProp == null && buildType.name == "release") {
            outputs.all {
                val out = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
                val abi = out.getFilter(com.android.build.OutputFile.ABI)
                out.outputFileName = when (abi) {
                    "arm64-v8a" -> "app-release.apk"
                    "armeabi-v7a" -> "app-armeabi-v7a-release.apk"
                    else -> out.outputFileName
                }
            }
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrEmpty()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "linkora"
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        // youtubedl-android ships native python/ffmpeg binaries that
        // must be extracted to disk to execute.
        jniLibs.useLegacyPackaging = true
        // Never strip/rename the engine payloads: libpython.zip.so and
        // libffmpeg.zip.so are zip archives disguised as .so files and
        // are unzipped at runtime; libpython.so/libffmpeg.so are the
        // executables. No jniLibs excludes/pickFirsts may touch them.
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/DEPENDENCIES",
            "META-INF/INDEX.LIST",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*"
        )
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    // Downloadable Google Fonts (Instrument Sans + JetBrains Mono,
    // Figma type system). Version comes from the Compose BOM
    // (2024.12.01 -> ui-text-google-fonts 1.7.6); fonts download via
    // Play services, so APK size is unchanged and text falls back
    // to the system font until loaded / without Play services.
    implementation("androidx.compose.ui:ui-text-google-fonts")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    // Player (hardware accelerated, low RAM)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // Background audio: MediaSessionService + media notification
    // (lock-screen / headset controls). Same version as exoplayer/ui.
    implementation("androidx.media3:media3-session:1.5.1")
    // Networking: streaming downloads, never whole file in RAM
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Thumbnails with bounded memory cache
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Fast YouTube extractor (1-3s pure JVM/OkHttp, no Python boot).
    // v0.27.1 is the latest Java-17 release compatible with Kotlin 2.0 / AGP 8.7.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    // On-device yt-dlp + FFmpeg engine (SnapTube-style, no server):
    // resolves/downloads Facebook/Instagram/X/Reddit + YouTube fallback,
    // and supplies bundled native FFmpeg for muxing & MP3/M4A conversion.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    // JVM unit tests (CI: :app:testDebugUnitTest)
    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (Android stub throws "not mocked")
    testImplementation("org.json:json:20240303")
}
