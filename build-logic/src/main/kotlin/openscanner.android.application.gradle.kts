// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.AndroidConfig
import app.openscanner.buildlogic.configureAndroidApplication
import com.android.build.api.dsl.ApplicationExtension
import org.gradle.kotlin.dsl.configure

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    // `ktlintCheck` and `ktlintFormat` (1.1-05).
    id("openscanner.quality")
}

// 1.0.0: major*1_000_000 + minor*10_000 + patch*100.
val BASE_VERSION_CODE = 1_000_000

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
}

extensions.configure<ApplicationExtension> {
    defaultConfig {
        applicationId = "app.openscanner"
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        versionCode = BASE_VERSION_CODE
        versionName = "1.0.0"
        vectorDrawables.useSupportLibrary = true
    }

    // ADR-0006: `foss` (F-Droid, OSS only) and `play`. Both ship the same engines in v1.0.
    flavorDimensions += AndroidConfig.FLAVOR_DIMENSION
    productFlavors {
        create("foss") {
            dimension = AndroidConfig.FLAVOR_DIMENSION
        }
        create("play") {
            dimension = AndroidConfig.FLAVOR_DIMENSION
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
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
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
