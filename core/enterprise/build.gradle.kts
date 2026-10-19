// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    // Compose, because the Settings section that names what the organisation enforces is part of this module (core modules may hold
    // Compose: core:ui and core:designsystem already do). It has no Metro bindings: the app builds the section and its policy.
    id("openscanner.android.compose")
}

dependencies {
    implementation(platform(libs.compose.bom))
    api(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:ui"))
    // The egress ledger's contract (EgressAuditLog, EgressEntry), which the CSV export reads.
    implementation(project(":core:security"))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    // rememberLauncherForActivityResult, for the system's "save as" picker that the network-log export uses.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
