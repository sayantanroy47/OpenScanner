// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
    // The profile editor's route is a @Serializable NavKey (M7 phase 7.1), so the back stack can be saved.
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":core:data"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    implementation(project(":core:presets"))
    implementation(project(":core:security"))
    // The share-safe check reads recognised text and boxes, and masks regions with the imaging API (FR-SND-018).
    implementation(project(":engine:ocr:api"))
    implementation(project(":engine:imaging:api"))
    // A profile's password protects its PDF before the send (M7 phase 7.1, FR-PDF-007): the same engine call the recipe's protect step makes.
    implementation(project(":engine:pdf:api"))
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
    implementation(libs.work.runtime)

    // `FakeDocumentStore` and the screenshot fixtures: the share sheet is a pure function of a document and
    // a page source, and neither needs SQLite (1.1-11).
    testImplementation(project(":core:testing"))
    // The upload worker is tested the way WorkManager tests its own workers: a worker built with its params, a
    // work manager initialised in-process (phase 2.4, FR-SND-007).
    testImplementation(libs.work.testing)
    // `MemoryDataStore` implements DataStore, which core:datastore keeps as an implementation detail.
    testImplementation(libs.datastore)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
