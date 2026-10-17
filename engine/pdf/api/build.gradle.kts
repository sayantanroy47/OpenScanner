// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    api(project(":core:model"))
    // `PdfTextLayer` turns recognised words into the invisible text layer, so the PDF engine consumes
    // the OCR contract. The dependency runs this way round on purpose: the writer is what needs text,
    // and OCR must not have to know a PDF exists (STATE.md §3).
    api(project(":engine:ocr:api"))
    // The reader's contract is asynchronous: documents are opened, pages are rendered and searched as flows and suspend
    // functions, cancelled by the caller (M3 3.1).
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlinx.coroutines.test)
}
