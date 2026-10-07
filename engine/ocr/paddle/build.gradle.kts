plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":engine:ocr:api"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onnxruntime.android)

}
