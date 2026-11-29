// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    // Contributes its UploadDestination to the app's graph (phase 2.4, ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:common"))
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    // The KTX toUri (the form of Uri.parse) builds the folder tree URI.
    implementation(libs.androidx.core)
}
