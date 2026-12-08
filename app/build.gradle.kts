plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---------------------------------------------------------------------------
// Dynamic version metadata
//
// Overridable from the command line / CI:
//   gradle assembleRelease -PversionName=1.2.0 -PversionCode=17
//
// Falls back to the defaults below so plain `gradle assembleDebug` keeps working.
// ---------------------------------------------------------------------------
val appVersionName: String = (project.findProperty("versionName") as String?)
    ?.trim()
    ?.takeIf { it.isNotEmpty() && it != "unspecified" }
    ?: "1.1.0"

val appVersionCode: Int = (project.findProperty("versionCode") as String?)
    ?.trim()
    ?.toIntOrNull()
    ?.takeIf { it > 0 }
    ?: 2

android {
    namespace = "com.mathhandwrite.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mathhandwrite.app"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Locale filtering (v1.3.0 size trim). `androidResources.localeFilters`
        // only exists from AGP 8.8+ and this project pins AGP 8.7.3, where it is
        // an unresolved-reference script failure; `resourceConfigurations` is the
        // 8.7.x spelling (deprecated but still functional from 8.8+).
        resourceConfigurations += listOf("zh", "zh-rCN", "en")
    }

    // -----------------------------------------------------------------------
    // ABI splits (v1.3.0 size trim, v1.4.0 restores the universal package)
    //
    // ML Kit text-recognition ships a fat .so set that includes x86 / x86_64
    // emulator builds no real phone ever loads. Splitting per ABI and keeping
    // only the two ARM variants drops the emulator binaries entirely and emits
    // one slim APK per ABI instead of a single fat one.
    //
    // v1.4.0: `isUniversalApk = true` keeps both slim ARM APKs *and* adds a
    // third all-ABI package. That universal build is the only variant that
    // also carries x86 / x86_64, so emulator users (and anyone who does not
    // know their ABI) get a single download that always installs.
    //
    // Output consumed by .github/workflows/release.yml:
    //   app/build/outputs/apk/release/app-arm64-v8a-release.apk    (~16 MB)
    //   app/build/outputs/apk/release/app-armeabi-v7a-release.apk  (~15 MB)
    //   app/build/outputs/apk/release/app-universal-release.apk    (all ABIs)
    // The workflow renames the universal one to ...-all-release.apk on dist.
    // -----------------------------------------------------------------------
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    // -----------------------------------------------------------------------
    // Signing
    //
    // Release signing is injected entirely from the environment so no secret
    // ever lives in the repository:
    //   SIGNING_KEYSTORE_PATH, SIGNING_KEYSTORE_PASSWORD,
    //   SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD
    //
    // When the keystore is absent (local dev, forks, PR builds) the release
    // build type degrades to the debug signing config instead of failing —
    // so `assembleRelease` still produces an installable APK for testing R8.
    // -----------------------------------------------------------------------
    signingConfigs {
        create("release") {
            val ksPath = System.getenv("SIGNING_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("SIGNING_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            val releaseSigning = signingConfigs.getByName("release")
            signingConfig = if (releaseSigning.storeFile != null) {
                releaseSigning
            } else {
                logger.lifecycle(
                    "Release keystore not configured (SIGNING_KEYSTORE_PATH unset) — " +
                        "signing the release build with the debug config."
                )
                signingConfigs.getByName("debug")
            }
        }
        debug {
            // Keep the fast local build path untouched.
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }

        // -------------------------------------------------------------------
        // v1.3.0 size trim: store native libraries compressed.
        //
        // AGP 8.x defaults `useLegacyPackaging = false`, which stores every
        // jniLibs entry STORED (uncompressed) — the classic reason an
        // ML Kit OCR APK balloons. Setting it back to `true` packs the .so
        // files with deflate, and the ~30–40% native-lib compression gain
        // lands directly in the download size.
        // -------------------------------------------------------------------
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
