// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    // Contributes its IntentDestinations to the app's graph (phase 2.4, ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:domain"))
    implementation(project(":core:model"))
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    // The KTX toUri (the form of Uri.parse) is used by the test fixtures only.
    testImplementation(libs.androidx.core)
}
