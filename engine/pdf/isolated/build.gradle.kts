// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The isolated PDF reader (phase 4.5, FR-SEC-013): the app-side proxy that reads PDFs from external sources in a separate process.
 *
 * This module holds no native code and no MuPDF. It is the client (a [PdfEngine] whose documents live in the worker process), the
 * wire protocol shared with the worker, and the worker's request handler. The worker service itself is declared and wired by `app`,
 * which is the only place that can name both this module and the MuPDF engine (ADR-0014: an impl never depends on another impl).
 */
plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":engine:pdf:api"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
