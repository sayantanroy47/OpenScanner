// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // This module contributes an `EntryInstaller` to the app's graph (1.1-19), which needs Metro to
    // process its annotations here. ADR-0008 keeps the *graph* in `app`; a module only contributes to it.
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:library:api"))
    implementation(project(":feature:document:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    implementation(project(":core:flags"))
    implementation(project(":core:datastore"))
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
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)

    // The screenshot and database fixtures (1.1-11): `OsScreenshotRule`, `ThemeVariant`,
    // `TemporaryFileStoreRule`, `TestDispatchers`, and the DAO types a real `DocumentRepository` needs.
    testImplementation(project(":core:testing"))
    testImplementation(project(":core:database"))
    // The ViewModel's stored view settings (grid or list, sort) are a `TypedSettingsStore` over a DataStore; a test supplies an
    // in-memory DataStore, which needs the DataStore types on the test classpath.
    testImplementation(libs.datastore)

    // `@ViewModelKey` and `@Inject` for the ViewModel this module contributes to the app's graph
    // (1.1-19 step 5).
    implementation(libs.metrox.viewmodel)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
