// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.AndroidConfig
import app.openscanner.buildlogic.configureAndroidApplication
import app.openscanner.buildlogic.registerOfflineManifestCheck
import com.android.build.api.dsl.ApplicationExtension
import org.gradle.kotlin.dsl.configure

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    // `ktlintCheck` and `ktlintFormat` (1.1-05).
    id("openscanner.quality")
}

// 1.0.2: major*1_000_000 + minor*10_000 + patch*100.
val BASE_VERSION_CODE = 1_000_200

// The JDK launcher and the Robolectric opens live in `prepareUnitTests()`, which the app module
// calls after it has declared its own `testOptions`, so the module keeps the last word.
configureAndroidApplication(namespace = "app.openscanner.app")

// Each per-ABI APK carries its own version code, so a store or an updater can tell them apart and a phone is offered the one
// that fits it: `versionCode = major*1_000_000 + minor*10_000 + patch*100 + abiOffset` (ARD 17), with 0 for the universal APK.
extensions.configure<com.android.build.api.variant.ApplicationAndroidComponentsExtension> {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier
            val offset = when (abi) {
                "armeabi-v7a" -> 1
                "arm64-v8a" -> 2
                "x86_64" -> 4
                else -> 0
            }
            output.versionCode.set(BASE_VERSION_CODE + offset)
        }
    }
    // Debug APKs store the native libraries uncompressed: deflating ~60 MB of ONNX Runtime, Paddle and MuPDF on
    // every build, and inflating it again on a 2 GB emulator at install, was most of an incremental build's
    // packaging time. Release keeps them compressed (see `packaging` below).
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.packaging.jniLibs.useLegacyPackaging.set(false)
    }
    // The offline gate (D12): every `fossOffline` variant's merged manifest is read, and the build fails if it asks for INTERNET.
    registerOfflineManifestCheck(this)
}

// `-Popenscanner.devAbi=x86_64`: a local build for one device makes one split APK instead of four (three ABIs and
// the universal one). Never for a release: those must carry every ABI.
val devAbi = providers.gradleProperty("openscanner.devAbi").orNull
if (devAbi != null && gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }) {
    throw GradleException("openscanner.devAbi=$devAbi is for local debug builds; remove it for a release build.")
}

extensions.configure<ApplicationExtension> {
    defaultConfig {
        applicationId = "app.openscanner"
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        versionCode = BASE_VERSION_CODE
        versionName = "1.0.2"
        vectorDrawables.useSupportLibrary = true
    }

    // ADR-0006: `foss` (F-Droid, OSS only) and `play`. Both ship the same engines in v1.0.
    // D12: `fossOffline` is the third, `foss` with no INTERNET permission (its manifest is in app/src/fossOffline). The
    // `OFFLINE` field tells the code which build it is, so the app can pin egress consent to None and hide the pack download.
    flavorDimensions += AndroidConfig.FLAVOR_DIMENSION
    productFlavors {
        create("foss") {
            dimension = AndroidConfig.FLAVOR_DIMENSION
            buildConfigField("boolean", "OFFLINE", "false")
        }
        create("play") {
            dimension = AndroidConfig.FLAVOR_DIMENSION
            buildConfigField("boolean", "OFFLINE", "false")
        }
        create(AndroidConfig.OFFLINE_FLAVOR) {
            dimension = AndroidConfig.FLAVOR_DIMENSION
            buildConfigField("boolean", "OFFLINE", "true")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
    }

    // ADR-0013: per-ABI APK splits for `foss`; AAB for `play`.
    splits {
        abi {
            isEnable = true
            reset()
            if (devAbi != null) {
                include(devAbi)
                isUniversalApk = false
            } else {
                include("arm64-v8a", "armeabi-v7a", "x86_64")
                isUniversalApk = true
            }
        }
    }

    // The native libraries are compressed inside the APK (M1 1.26-03). Stored uncompressed they map straight from the file and cost
    // no disk twice, which is right for a store that serves its own compression; the ONNX Runtime library alone is 31 MB of that,
    // and a per-ABI APK that people download from GitHub or F-Droid should not carry it at full size. The price is the library
    // being unpacked to the app's storage on install.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    bundle {
        language.enableSplit = true
        density.enableSplit = true
        abi.enableSplit = true
    }

    lint {
        // Determinism (ARD §17): no build timestamps in the APK.
        checkReleaseBuilds = true
    }
}
