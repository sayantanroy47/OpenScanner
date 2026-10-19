// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller, its Tools-hub entry and its ViewModel to the app's graph (ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    // The documents are exported to PDF with the same pipeline the share sheet uses (ARD 13.1).
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    // The local server lives in core:security, the one module allowed sockets (M7 D9, LayeringTest).
    implementation(project(":core:security"))
    // The address is shown as a QR code, drawn with the encoder the cards shelf re-draws barcodes with (FR-LIB-016).
    implementation(project(":engine:barcode:api"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core)

    // `@ViewModelKey` and `@Inject` for the ViewModel this module contributes.
    implementation(libs.metrox.viewmodel)

    testImplementation(libs.kotlinx.coroutines.test)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
