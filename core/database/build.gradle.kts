// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    id("com.google.devtools.ksp")
    id("androidx.room3")
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    api(libs.room3.runtime)
    implementation(libs.sqlite.bundled)
    implementation(libs.kotlinx.coroutines.android)
    ksp(libs.room3.compiler)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.room3.testing)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // `ApplicationProvider`, and `runTest` for a DAO test. Neither is inherited from the `test`
    // configuration: they are separate source sets with separate classpaths.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.kotlin.test)
}
