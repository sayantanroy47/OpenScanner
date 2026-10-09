// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":engine:ocr:api"))
    api(project(":engine:ml:onnx"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(libs.kotlinx.coroutines.android)

    // The host lane runs the shipped models through ONNX Runtime's desktop build, over pages rendered by
    // `tools/ocr/make_fixtures.py`; the Android artefact carries no library a host JVM can load.
    testImplementation(libs.onnxruntime.desktop)
    testImplementation(libs.kotlinx.serialization.json)
    // The table eval reads drawn tables with the real models and finds their cells (M1 1.22-01).
    testImplementation(project(":engine:ocr:table"))
}

configurations.matching { it.name.contains("UnitTest", ignoreCase = true) }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

// ONNX Runtime's desktop build needs a newer Microsoft C++ runtime than the one inside a JDK (docs/models.md, "Running
// ONNX Runtime on the host on Windows"); nothing is needed elsewhere.
providers.environmentVariable("OPENSCANNER_ORT_JAVA_HOME").orNull?.let { home ->
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        javaLauncher.unset()
        executable = File(home, "bin/java" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "").path
    }
}

// The device lane reads the same rendered pages the host test does, from the test APK's assets.
extensions.configure<com.android.build.api.dsl.LibraryExtension> {
    sourceSets.getByName("androidTest").assets.directories.add("src/test/resources")
}

dependencies {
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
