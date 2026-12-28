import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing config — paths come from android/keystore.properties (gitignored),
// passwords come from environment variables (sourced from `pass` or another
// secret store at build time; never written to disk).
//
// keystore.properties format (non-secret, gitignored):
//   storeFile=/absolute/path/to/upload.jks
//   keyAlias=upload
//
// Required env vars at build time:
//   NOSPOON_KEYSTORE_PASSWORD   — keystore password (PKCS12 single password)
//   NOSPOON_KEY_PASSWORD        — key entry password (defaults to keystore pw)
//
// See docs/PLAYSTORE.md for the `pass`+YubiKey workflow.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        load(FileInputStream(keystorePropertiesFile))
    }
}

val keystorePasswordEnv: String? = System.getenv("NOSPOON_KEYSTORE_PASSWORD")
val keyPasswordEnv: String? = System.getenv("NOSPOON_KEY_PASSWORD") ?: keystorePasswordEnv
val hasSigningConfig: Boolean =
    keystorePropertiesFile.exists() &&
    keystoreProperties["storeFile"] != null &&
    !keystorePasswordEnv.isNullOrEmpty()

android {
    namespace = "com.nospoon.vpn"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.nospoon.vpn"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "0.1.4"
        ndk {
            // libhyperdht_jni.so is shipped only for arm64-v8a; restrict
            // the APK to that ABI so we don't end up with broken builds
            // on other ABIs.
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            if (hasSigningConfig) {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystorePasswordEnv
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keyPasswordEnv
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }

        release {
            // R8 minify + resource shrink for size reduction. Kotlin
            // coroutines, JNI methods, and the
            // hyperdht-cpp Kotlin wrapper are preserved by
            // proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Falls back to unsigned output if env / properties missing;
            // ./gradlew assembleRelease still succeeds for CI verification.
            if (hasSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    // Native providers strip with their pinned toolchain; package those exact bytes.
    packaging.jniLibs.keepDebugSymbols += "**/libhyperdht_jni.so"

    buildFeatures {
        viewBinding = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    sourceSets {
        getByName("main") {
            // libhyperdht_jni.so goes in jniLibs/arm64-v8a/
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }
}

// AGP's generated startup profiles can vary between otherwise identical builds.
tasks.configureEach {
    if (name.contains("ArtProfile")) {
        enabled = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")

    // Coroutines — required by the hyperdht-cpp Kotlin wrapper
    // (HyperDHT uses suspend fns + Channel/Flow for stream data).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Material Design 3 (includes RecyclerView)
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // activity-ktx provides enableEdgeToEdge() and registerForActivityResult
    implementation("androidx.activity:activity-ktx:1.9.3")
    // SDK 31+ Splash Screen API with backwards-compat for older versions
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    // Bundled, Apache-2.0 scanner; no Play Services or first-use download.
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
