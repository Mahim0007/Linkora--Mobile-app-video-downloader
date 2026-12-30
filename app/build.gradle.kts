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
        versionCode = 14
        versionName = "1.2.8"
        // Google sign-in (optional): set GOOGLE_CLIENT_ID env var or
        // -PgoogleClientId=... to the OAuth *web* client ID (same value the
        // server uses as GOOGLE_CLIENT_ID). Empty = tapping the Google
        // button explains the missing setup; no fake success. See README.
        val googleClientId = System.getenv("GOOGLE_CLIENT_ID")
            ?: (findProperty("googleClientId") as String?)
            ?: "482400356131-n6vgckr07cl6dtqjp25ei8csudbtfg0u.apps.googleusercontent.com"
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        // Only ship the ABIs real phones use -> smaller APK
        ndk {
            // Emulator CI passes -PtestAbi=x86_64 so the release APK can
            // be launch-tested; real releases stay arm64-v8a only.
            abiFilters += listOf((findProperty("testAbi") as String?) ?: "arm64-v8a")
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        // youtubedl-android ships native python/ffmpeg binaries that
        // must be extracted to disk to execute.
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/DEPENDENCIES",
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
    // Google sign-in via Credential Manager (works API 24+ through
    // Play services; guarded at runtime when unavailable)
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // On-device yt-dlp + FFmpeg engine (SnapTube-style, no server):
    // resolves/downloads YouTube/Facebook/Instagram/X/Reddit on phone.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    // JVM unit tests (CI: :app:testDebugUnitTest)
    testImplementation("junit:junit:4.13.2")
}
