plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.camoufox.browser"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.camoufox.browser"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // English-only app resources (the product ships an English UI);
        // trims translated string tables out of resources.arsc.
        resConfigs("en")
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // CI optionally signs via CAMOUFOX_* environment variables.
            signingConfig = signingConfigs.getByName("debug").takeIf {
                System.getenv("CAMOUFOX_KEYSTORE_FILE") == null
            } ?: signingConfigs.create("release") {
                storeFile = file(System.getenv("CAMOUFOX_KEYSTORE_FILE") ?: "unused.jks")
                storePassword = System.getenv("CAMOUFOX_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("CAMOUFOX_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("CAMOUFOX_KEY_PASSWORD") ?: ""
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            // Compress native libs in the APK (smaller artifacts — required
            // for the <100MB per-APK size gate; GeckoView's libxul alone is
            // ~100MB uncompressed per ABI).
            useLegacyPackaging = true
            // Do not re-strip the Go/C binaries (liblyrebird, libtor,
            // wireguard-go): upstream ships them release-ready and the
            // toolchain strip step has proven unreliable for Go ELFs.
            keepDebugSymbols += setOf("**/*.so")
            // GeckoView ships libcrashtools.so that nothing references
            // (zero hits in classes.dex, every other .so, and omni.ja) —
            // drop it: ~2.5MB compressed per published ABI.
            excludes += "**/libcrashtools.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Duplicate license/notice files shipped by the BouncyCastle jars
            // (bcprov/bcpg/bcutil) and other deps; licenses live in the repo LICENSE.
            excludes += setOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE.md",
                "META-INF/NOTICE.txt",
            )
        }
    }

    // One APK per ABI: the size gate applies to each artifact (<100MB).
    // Universal APK disabled — a single fat APK with every ABI's
    // libxul/libtor/lyrebird cannot fit the budget.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.06.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("com.google.android.material:material:1.14.0")

    // Real Gecko engine (GeckoView), version-matched to Camoufox's Firefox 159.0.
    implementation("org.mozilla.geckoview:geckoview-beta:159.0.20261021090508")

    // Proton VPN official WireGuard tunnel library (Apache-2.0).
    implementation("me.proton.vpn:wireguard-android:1.0.20230512.29")

    // WireGuard-Go JNI bridge (WgAndroid + libgojni.so) that the library's
    // GoBackend calls into. Published as compileOnly by wireguard-android
    // itself, so consumers must ship it explicitly — without it
    // setStateInternal dies with NoClassDefFoundError on the first tunnel UP.
    // Pinned to the exact version wireguard-android compiles against.
    implementation("me.proton.vpn:go-vpn-lib:0.1.62")

    // Embedded Tor API (TorService + control classes) from
    // guardianproject/tor-android (BSD-3-Clause). The jar (classes only —
    // no resources, no bundled geoip) and the libtor.so binaries are
    // extracted from the pinned AAR by CI before Gradle runs; keeping them
    // out of the AAR dependency saves ~27MB of geoip data per APK.
    val torApiJar = file("libs/tor-android-api.jar")
    if (torApiJar.exists()) {
        implementation(files(torApiJar))
    }

    // Networking for the Proton API integration.
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:logging-interceptor:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Encrypted credential storage.
    implementation("androidx.security:security-crypto:1.1.0")

    // TorService (extracted classes.jar) broadcasts status through
    // LocalBroadcastManager — declared dependency of guardianproject's AAR.
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")

    // Proton crypto: Ed25519 key handling (certificate) and OpenPGP verification
    // of the signed SRP modulus. BouncyCastle also provides the Ed25519 fallback
    // on API levels where the platform lacks it.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.bouncycastle:bcpg-jdk18on:1.87")

    // bcrypt for the Proton SRP password hash (version 3/4 scheme).
    implementation("org.mindrot:jbcrypt:0.4")

    testImplementation("junit:junit:4.13.2")
    // Prefetched so the emulator jobs find it in the Gradle cache instead of
    // hitting Maven Central (espresso-core -> hamcrest-library:1.3).
    testImplementation("org.hamcrest:hamcrest-library:1.3")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // Real org.json for the WARP API fixtures (the mockable android.jar
    // stubs its methods).
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    // ActivityTestRule used by LauncherSmokeTest.
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // UiAutomator for the VpnService consent dialog in the tunnel tests
    // (android.app.UiSelector is not in the public SDK).
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}


// GeckoView 159's POM pins androidx.core 1.19.1 / lifecycle 2.11.0, whose
// AAR metadata demands AGP 9.1+. This project builds with AGP 8.13.2, so we
// force the newest AGP8-compatible versions across all configurations. The
// deltas are not used by our code or by GeckoView's supported API range.
configurations.all {
    resolutionStrategy {
        force(
            "androidx.core:core:1.18.0",
            "androidx.core:core-ktx:1.18.0",
            "androidx.lifecycle:lifecycle-common:2.10.0",
            "androidx.lifecycle:lifecycle-process:2.10.0",
            "androidx.lifecycle:lifecycle-runtime:2.10.0",
            "androidx.lifecycle:lifecycle-service:2.10.0",
            "androidx.lifecycle:lifecycle-viewmodel:2.10.0",
            "androidx.lifecycle:lifecycle-viewmodel-savedstate:2.10.0",
            "androidx.lifecycle:lifecycle-livedata:2.10.0",
            "androidx.lifecycle:lifecycle-livedata-core:2.10.0",
            "androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0",
            "androidx.lifecycle:lifecycle-runtime-compose:2.10.0",
        )
    }
}
