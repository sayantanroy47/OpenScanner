// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(project(":core:data"))
    implementation(project(":core:database"))
    implementation(project(":core:presets"))
    implementation(project(":engine:pdf:api"))
    implementation(project(":engine:imaging:api"))
    implementation(project(":engine:ocr:api"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.work.runtime)
    implementation(libs.androidx.core)

    // `FakeDocumentStore` and `TemporaryFileStoreRule`: the undo contract in `DocumentActions` is about
    // rows and files, and neither needs SQLite, so it is checked in the host lane (1.1-24).
    testImplementation(project(":core:testing"))

    testImplementation(libs.work.testing)
}
