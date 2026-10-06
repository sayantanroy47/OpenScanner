plugins {
    id("openscanner.android.compose")
}

dependencies {
    implementation(platform(libs.compose.bom))
    api(project(":core:model"))
    api(project(":core:designsystem"))
    api(libs.navigation3.runtime)
    api(libs.navigation3.ui)
    implementation(libs.lifecycle.viewmodel.navigation3)
    api(libs.androidx.savedstate)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.metro.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.compose.ui.test.junit4)
}
