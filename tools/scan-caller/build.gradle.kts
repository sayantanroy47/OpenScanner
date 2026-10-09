// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * A stand-in for another app that asks OpenScanner for a scan (M1 plan 1.13-07, spike S10).
 *
 * It sends each of the intents the scanner answers - its own, `ACTION_IMAGE_CAPTURE`, `GET_CONTENT` and `OPEN_DOCUMENT` - and
 * writes what comes back (or that nothing did) to the log under the tag `ScanCaller`, one line per request, so a script can
 * read the outcome. It is deliberately dependency-free Java: it stands for an app that has never heard of OpenScanner's code.
 * `tools/scan-caller/exercise.py` drives it on an emulator.
 */
plugins {
    id("com.android.application")
    id("openscanner.quality")
}

// The numbers are the app's own (`AndroidConfig`), which a build script outside `build-logic` cannot read.
android {
    namespace = "app.openscanner.scancaller"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.openscanner.scancaller"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // A throw-away test harness: it is not shipped, and its screen is a column of buttons.
        checkReleaseBuilds = false
    }
}
