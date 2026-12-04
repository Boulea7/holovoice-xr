import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

// ---------------------------------------------------------------------------
// Release signing (T05).
//
// Signing material is never committed. Credentials are read from, in order:
//   1. HOLOVOICE_KEYSTORE_PATH / HOLOVOICE_KEYSTORE_PASSWORD /
//      HOLOVOICE_KEY_ALIAS / HOLOVOICE_KEY_PASSWORD environment variables
//      (CI and local release builds use these),
//   2. android/keystore.properties (copy android/keystore.properties.example;
//      the real file and the keystore itself must stay out of git).
//
// When no credentials are available (e.g. ordinary PR CI), the release build
// stays unsigned (app-release-unsigned.apk), exactly as before T05.
// See release/SIGNING.md for the full procedure and the versioning rule.
// ---------------------------------------------------------------------------
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

fun releaseSecret(envName: String, propertyKey: String): String? =
    System.getenv(envName)?.takeIf { it.isNotBlank() }
        ?: keystoreProperties.getProperty(propertyKey)?.takeIf { it.isNotBlank() }

val releaseKeystorePath = releaseSecret("HOLOVOICE_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = releaseSecret("HOLOVOICE_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = releaseSecret("HOLOVOICE_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = releaseSecret("HOLOVOICE_KEY_PASSWORD", "keyPassword")

val releaseSigningConfigured = releaseKeystorePath != null &&
    releaseStorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null

val releaseKeystoreFile: File? = releaseKeystorePath?.let { path ->
    val candidate = File(path)
    if (candidate.isAbsolute) candidate else rootProject.file(path)
}

android {
    namespace = "dev.holovoice.xr"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.holovoice.xr"
        minSdk = 32
        targetSdk = 35
        // Versioning rule (release/SIGNING.md): versionName is the release-train
        // version aligned with engine/internal/api/server.go Version and the
        // README/Release strings (0.2.0); versionCode is a monotonic integer
        // bumped by one for every release APK. 0.1.0/1 was the first debug-track
        // build; the first store-track signed release is 0.2.0/2.
        versionCode = 2
        versionName = "0.2.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        androidResources {
            noCompress += listOf(".bundle", ".glb", ".ktx", ".usdz", ".onnx")
        }

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // AGP defaults select the signature schemes appropriate for
                // minSdk 32 (APK Signature Scheme v2/v3; v1 not required).
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Keep shared libraries uncompressed so Android 15/16 & PICO OS 6 mmap them with 16 KB (0x4000) ELF alignment.
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
        disable += setOf("GradleDependency", "OldTargetApi", "AndroidGradlePluginVersion")
    }
}

dependencies {
    // Snapdragon 8 Elite / Android 16 SIGILL (#3490) fixed static ORT >=1.24.4 AAR (16 KB ELF aligned)
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-2.0.3.aar"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.foundation)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Required by PICO Spatial BOM 6.3.4 so upstream Jetpack Compose UI artifacts do not collide with Spatial UI.
configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
