// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:document:api"))
    implementation(project(":feature:editor:api"))
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)

    // `FakeDocumentStore`, the temporary file store and the test dispatchers: FR-LIB-005 is about the
    // rename reaching the screen, which needs a document, not a device (1.1-24).
    testImplementation(project(":core:testing"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
