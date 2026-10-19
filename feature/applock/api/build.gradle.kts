// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    // Pure contract: a state and a lock-now call. Nothing here names the PIN, the Keystore or a screen.
    api(libs.kotlinx.coroutines.core)
}
