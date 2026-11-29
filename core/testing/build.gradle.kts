// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
}

/**
 * Test fixtures shared by every module's `test` lane (1.1-04).
 *
 * Nothing under any module's `src/main` may depend on this module: it exists so a test can get a
 * dispatcher, a temporary file tree, a clock and a themed screenshot without copying one, not so the
 * app can ship a fake. `app` and every feature module add it as `testImplementation` only, and the
 * Konsist layering rule (1.1-06) holds the line.
 *
 * Its own dependencies are `api` rather than `implementation` because the fixtures *are* these types:
 * `OsScreenshotRule` hands out a `ComposeContentTestRule` and `TestDispatchers` implements
 * `AppDispatchers` over kotlinx-coroutines-test types, so a consumer's test source set must be able
 * to name every one of them. The convention plugin's `testImplementation` block does not cover
 * `src/main`, which is why this module states them itself.
 */
dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(project(":core:designsystem"))
    // The window size a screenshot is taken at (FR-UX-008) is provided through `core:ui`'s CompositionLocal.
    implementation(project(":core:ui"))
    // `TemporaryFileStoreRule` is the only reason this module knows about storage. It is a test-only
    // module, so this does not put `core:data` on any shipped classpath.
    api(project(":core:data"))
    // `FakeDocumentStore` implements the three DAO interfaces, so a test that builds a
    // `DocumentRepository` can name every method and both entity types without repeating this
    // dependency (1.1-24).
    api(project(":core:database"))
    // `testSealedText` makes the Tink primitive the barcode history seals its text with, so a test can name `SealedText`.
    api(project(":core:security"))
    // `FakeImageOps` implements `ImageOps`, so a consumer that builds a `FilterStep` or `FilterSwatches` can name it.
    api(project(":engine:imaging:api"))
    // `FakeMarkerPdfEditor` implements `PdfEditor`, so a consumer that merges PDFs by file can name the editor it is given.
    api(project(":engine:pdf:api"))
    // `FakeCaptureContext` implements the capture contract, so a capture module can test its mode without a camera.
    api(project(":feature:camera:api"))
    // `TestViewModelFactory` extends `MetroViewModelFactory`, so a consumer's test source set must be
    // able to name it (1.1-19). `api` for the same reason the other fixtures are: the type is handed out.
    api(libs.metrox.viewmodel)

    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.ui.test.junit4)
    api(libs.kotlinx.coroutines.test)
    api(libs.robolectric)
    api(libs.roborazzi)
    api(libs.roborazzi.compose)
    api(libs.roborazzi.junit.rule)
    api(libs.junit)
    api(libs.kotlin.test)
    api(libs.truth)
    api(libs.androidx.test.core)
    // The accessibility checks every screenshot runs (OsScreenshotRule.capture). Test classpath only.
    implementation(libs.accessibility.test.framework)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
