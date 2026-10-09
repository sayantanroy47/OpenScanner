// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The PDF engine: MuPDF 1.28.5 (M1 plan 1.11-01, ADR-0002).
 *
 * MuPDF is vendored under `third_party/mupdf` and built from source with the pinned NDK, with only the parts the app
 * uses: the PDF parser, writer and renderer, the image loaders, the CCITT fax codec and FreeType. Kotlin decides what a
 * page is (its geometry, its content stream, the text layer); MuPDF owns the object graph and writes the bytes. The
 * writer's output was checked by reading it back with MuPDF and with the platform's own `PdfRenderer`, which are two
 * independent parsers of the same file.
 */
plugins {
    id("openscanner.android.native")
}

dependencies {
    api(project(":engine:pdf:api"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.core)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(project(":core:testing"))
}
