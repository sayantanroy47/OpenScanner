// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:navigation"))
    api(project(":core:ui"))
    // The read-aloud controller's state is a flow (ReadAloud.kt), shared with the viewer and the document screens.
    implementation(libs.kotlinx.coroutines.android)
}
