// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:security"))
    // The `ocr.json` format: a page's recognised text is written back from its file when the page returns (Undo, Put back).
    implementation(project(":engine:ocr:api"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.core)
    implementation(libs.androidx.core)

    // The temporary file tree and the test dispatchers every storage test used to copy (1.1-04).
    testImplementation(project(":core:testing"))
    // The signature library's tests build a real SecretStore, which takes a Tink AEAD.

    // The device lane (1.1-13). `CapturePersistence`'s ordering guarantees are about a real database and
    // real files together, so they are checked where both work: `sqlite-bundled` ships no host-JVM native
    // library, so these cannot run under Robolectric. See `docs/database.md` section 4.
    androidTestImplementation(project(":core:testing"))
    androidTestImplementation(project(":core:database"))
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.kotlin.test)
}
