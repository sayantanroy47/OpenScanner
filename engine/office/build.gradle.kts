// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    // The layout model every writer reads: pages, blocks, lines and figure boxes (M5 5.3, ARD 12.1).
    api(project(":engine:ocr:api"))
    // `findAllIn` and `replaceEach`: regex scans that copy the text once (DEFERRALS 1.24-02).
    implementation(project(":core:model"))
    // The JSON writer and the EPUB navigation file are built with kotlinx.serialization's tree model, so quoting is never hand-made.
    implementation(libs.kotlinx.serialization.json)
}

// Pure Kotlin on purpose (M1 1.22-03): the writers are plain arithmetic over strings and a ZIP, so a host test can open the
// bytes they make. Milestone M5's Office exports (M5 5.3) reuse them without an Android dependency.
