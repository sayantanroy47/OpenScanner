// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":core:domain"))
    implementation(project(":core:navigation"))
    implementation(project(":engine:imaging:api"))
    implementation(project(":engine:ocr:api"))
    implementation(project(":feature:camera:api"))
    implementation(project(":feature:editor:api"))
    // The privacy promise that waits for the first saved page (R.10, FirstSaveSettings).
    implementation(project(":core:datastore"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core)
    // BackHandler: leaving Review by the system back commits what is still pending, as the header's back does.
    implementation(libs.androidx.activity.compose)
    // AsyncImage itself lives in coil-compose-core; coil-compose only adds the singleton loader.
    implementation(libs.coil.compose.core)

    // `FakeDocumentStore` and the screenshot fixtures: the editor needs a page and a cached render, and
    // neither needs SQLite (1.1-11).
    testImplementation(project(":core:testing"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
