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
    implementation(project(":core:security"))
    api(project(":core:evidence"))
    implementation(project(":core:presets"))
    implementation(project(":engine:office"))
    implementation(project(":engine:ocr:table"))
    implementation(project(":engine:pdf:api"))
    implementation(project(":engine:imaging:api"))
    implementation(project(":engine:barcode:api"))
    // The flowed-text layout is part of this module's public use cases (FlowToPdf takes a FlowLayout), so callers need it too.
    api(project(":engine:flow"))
    implementation(project(":engine:ocr:api"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.work.runtime)
    implementation(libs.androidx.core)

    // `FakeDocumentStore` and `TemporaryFileStoreRule`: the undo contract in `DocumentActions` is about
    // rows and files, and neither needs SQLite, so it is checked in the host lane (1.1-24).
    testImplementation(project(":core:testing"))

    testImplementation(libs.work.testing)

    // The device lane: a page's text through the real Room database and its FTS index to a search hit. Neither the
    // bundled SQLite nor FTS has a host-JVM build, so this is checked where the app runs (M1 1.8-08, 1.8-11).
    androidTestImplementation(project(":core:testing"))
    androidTestImplementation(project(":core:database"))
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.kotlin.test)
}
