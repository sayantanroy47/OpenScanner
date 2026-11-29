// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * Flowed text to PDF (FR-CNV-011): plain text, Markdown, HTML, EPUB and FB2, laid out with the platform's text stack and written
 * with `PdfDocument`. Nothing here opens a network connection; a web page is fetched in `core:domain` through `EgressClient` and
 * arrives here as a string and its pictures as bytes.
 *
 * It is an Android module because the layout is `StaticLayout` over a `Spanned`, which is the only text layout that matches what
 * the person sees on the phone, and the PDF is `android.graphics.pdf.PdfDocument`. Nothing in it reads a database or a setting.
 */
plugins {
    id("openscanner.android.module")
}

dependencies {
    // `findAllIn` and `replaceEach`: regex scans that copy the text once (DEFERRALS 1.24-02).
    implementation(project(":core:model"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.core)
}
