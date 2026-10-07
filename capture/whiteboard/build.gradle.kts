plugins {
    id("openscanner.android.module")
}

dependencies {
    implementation(project(":feature:camera:api"))
    implementation(project(":core:model"))
}
