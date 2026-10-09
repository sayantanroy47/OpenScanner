// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    api(project(":engine:ocr:api"))
    // `table.json` is JSON, so the codec lives beside the types it writes.
    implementation(libs.kotlinx.serialization.json)
}
