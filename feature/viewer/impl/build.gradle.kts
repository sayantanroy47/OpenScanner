// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:viewer:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    // The annotate mode's remembered colours and widths (FR-ANN-005): one settings file, provided by the app graph.
    implementation(project(":core:datastore"))
    // The import queue an outside PDF is added to the library through (M3 3.2, FR-VWR-008).
    implementation(project(":core:domain"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    // The reader's contract: documents, pages, tiles, search. The engine's implementation is provided by `app`.
    implementation(project(":engine:pdf:api"))
    // Fill & Sign's form logic: field order, comb cells, flat-form marks, page selection and the profile matching (M4 4.1).
    implementation(project(":engine:pdf:forms"))
    // The signature kinds (signature, initials, stamp) the library's pictures are read as (M4 4.1, FR-SIG-005).
    implementation(project(":engine:signature:api"))
    // Fill and sign's signature step draws or types a new signature through the maker contract (R.14d2); never the signature impl.
    implementation(project(":feature:signature:api"))
    implementation(platform(libs.compose.bom))
    // Front-buffered ink (FR-ANN-002): the wet stroke is drawn on the display's front buffer; the Compose overlay is the fallback.
    implementation(libs.graphics.core)
    // The photo picker's launcher for the annotation image tool (FR-ANN-004).
    implementation(libs.androidx.activity.compose)
    // The KTX helpers (`String.toUri`, `createBitmap`) the viewer's files and tests use.
    implementation(libs.androidx.core)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    // The screenshot fixture: `OsScreenshotRule`, `ThemeVariant`, `TestDispatchers`, and the document store fake.
    testImplementation(project(":core:testing"))
    // The OCR fallback's recogniser registry, which the ViewModel tests build with no recogniser (M3 5.2, FR-OCR-008).
    testImplementation(project(":engine:ocr:api"))
    testImplementation(project(":core:database"))
    // `Dispatchers.setMain` for the ViewModel tests: `viewModelScope` runs on `Dispatchers.Main`.
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
