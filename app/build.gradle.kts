plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.livetvnow.player"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.livetvnow.player"
        minSdk = 21
        targetSdk = 34
        versionCode = 182
        versionName = "2.7.16"
    }

    // One fixed signing key for every build (GitHub makes a new random one otherwise, and Android then refuses to
    // install an update over the old app). Needed for in-app updates.
    signingConfigs {
        getByName("debug") {
            storeFile = file("fixed-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Your private release key. It never sits in the project: GitHub writes it from the repository's Secrets
        // during the build (see .github/workflows/build.yml). Without those, no release app is signed at all.
        create("release") {
            val ks = System.getenv("LTN_KEYSTORE_FILE")
            if (!ks.isNullOrBlank()) {
                storeFile = file(ks)
                storePassword = System.getenv("LTN_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("LTN_KEY_ALIAS")
                keyPassword = System.getenv("LTN_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8: removes unused code and scrambles names (smaller app, harder to copy). Resources are left alone.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (System.getenv("LTN_KEYSTORE_FILE").isNullOrBlank()) null else signingConfigs.getByName("release")
        }
    }

    // A release build otherwise stops on style warnings that never mattered for the debug builds.
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        freeCompilerArgs += "-opt-in=androidx.media3.common.util.UnstableApi"
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    // Same networking library TiviMate / OTT Navigator use; lets us prefer IPv4 and follow redirects reliably.
    implementation("androidx.media3:media3-datasource-okhttp:1.3.1")
    // Secure DNS (like OTT Navigator's built-in DNS) so video servers resolve to their real address.
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("androidx.media3:media3-ui:1.3.1")
}
