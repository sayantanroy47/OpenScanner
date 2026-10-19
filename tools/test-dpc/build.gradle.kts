// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * A test device-owner app for the managed configuration (M7 phase 7.6, FR-INT-004, D13).
 *
 * It stands for the device-management tool an organisation would use: it writes the app's restrictions with
 * `DevicePolicyManager.setApplicationRestrictions`, so the app's own reading of them (`ManagedConfigSource`) can be tested on a real
 * device. It is built here, like `tools/scan-caller`, so no third-party management app is downloaded. It is not shipped.
 * `tools/test-dpc/README.md` gives the commands.
 */
plugins {
    id("com.android.application")
    id("openscanner.quality")
}

// The numbers are the app's own (`AndroidConfig`), which a build script outside `build-logic` cannot read.
android {
    namespace = "app.openscanner.testdpc"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.openscanner.testdpc"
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
        // A throw-away test harness: it is not shipped, and its screen is empty.
        checkReleaseBuilds = false
    }
}
