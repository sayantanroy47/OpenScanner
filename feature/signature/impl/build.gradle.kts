// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes the page layer the viewer draws over its pages, and the injected services the layer uses (M3 3.4).
    id("openscanner.metro")
}

dependencies {
    // The maker contract other features call (R.14d2): Fill and sign draws or types a signature through it.
    implementation(project(":feature:signature:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    implementation(project(":core:domain"))
    implementation(project(":core:datastore"))
    // The app lock's confirmation before a signature is used (FR-SIG-002). The lock itself is never reached directly.
    implementation(project(":feature:applock:api"))
    // The signature engine (cleaning, strokes, rules, placement geometry) and the PDF contracts the page layer and Finalize use.
    implementation(project(":engine:signature:api"))
    implementation(project(":engine:pdf:api"))
    implementation(project(":engine:imaging:api"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core)
    // The camera and the gallery picker are the platform's own: the photo is taken by the system camera, and the picture is chosen
    // in the system picker, so the feature needs neither camera nor storage permission.
    implementation(libs.androidx.activity.compose)
    testImplementation(project(":core:testing"))
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
