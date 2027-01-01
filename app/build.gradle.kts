import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.linkora"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.linkora"
        minSdk = 24
        targetSdk = 35
        versionCode = 42
        versionName = "1.7.0"
        // Build one ABI per APK to keep downloads small:
        // default = arm64-v8a (64-bit), -PtestAbi=armeabi-v7a (32-bit), -PtestAbi=x86_64 (emulator CI).
        val targetAbi = (findProperty("testAbi") as String?) ?: "arm64-v8a"
        buildConfigField("boolean", "IS_ARM32_BUILD", (targetAbi == "armeabi-v7a").toString())
        // CI / emulator test builds must never show the in-app update popup
        // (the popup blocks monkey/UI smoke tests and tapping Update in that
        // phase fails while release assets are still uploading). x86_64 is
        // emulator-only and never published; -PciTest=true marks any other
        // explicit test build. Published APKs (arm64-v8a / armeabi-v7a) keep
        // update checks enabled.
        val testBuild = targetAbi == "x86_64" ||
            (findProperty("ciTest") as String?)?.equals("true", ignoreCase = true) == true
        buildConfigField("boolean", "IS_TEST_BUILD", testBuild.toString())
        ndk {
            abiFilters += listOf(targetAbi)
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

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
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
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.3")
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
