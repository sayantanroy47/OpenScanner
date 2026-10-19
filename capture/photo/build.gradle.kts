// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    implementation(project(":feature:camera:api"))
    implementation(project(":core:model"))
    // `FakeCaptureContext`: a mode is tested from what it asked the session to do, with no camera.
    testImplementation(project(":core:testing"))
}
