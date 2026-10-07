plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":engine:pdf:api"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)

}
