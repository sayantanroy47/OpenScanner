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

// The JDK launcher and the Robolectric opens live in `prepareUnitTests()`, which the app module
// calls after it has declared its own `testOptions`, so the module keeps the last word.
configureAndroidApplication(namespace = "app.openscanner.app")

extensions.configure<ApplicationExtension> {
    defaultConfig {
        applicationId = "app.openscanner"
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        versionCode = 1_000_000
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
