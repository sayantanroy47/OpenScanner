// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // This module contributes navigation entries, a document action and a tools hub entry to the app's graph (ADR-0014), which
    // needs Metro to process its annotations here. ADR-0008 keeps the graph itself in `app`.
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    // The designer's pure rules, detector and form-data codecs (M4 4.2), and the PDF contracts its screens name.
    implementation(project(":engine:pdf:api"))
    implementation(project(":engine:pdf:forms"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)

    // `@ViewModelKey`, `@ViewModelAssistedFactoryKey` and the assisted factories for the ViewModels this module contributes.
    implementation(libs.metrox.viewmodel)

    testImplementation(project(":core:testing"))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
