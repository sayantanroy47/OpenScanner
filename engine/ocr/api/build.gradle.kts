plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    api(project(":core:model"))
    // The text layer's output type is the PDF writer's own word type, so the conversion needs it.
    api(project(":engine:pdf:api"))
    // The OCR record's own format is JSON, so the codec lives here rather than in the data layer.
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.truth)
}
