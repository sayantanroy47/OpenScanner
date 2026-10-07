// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    api(project(":core:model"))
    // The OCR record's own format is JSON, so the codec lives here rather than in the data layer.
    implementation(libs.kotlinx.serialization.json)
}
