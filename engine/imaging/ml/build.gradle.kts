// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":engine:imaging:api"))
    api(project(":engine:ml:onnx"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.onnxruntime.desktop)
}

// The host lane runs the shipped `.onnx` through ONNX Runtime's desktop build (M1 plan D7); see `engine:ml:onnx`.
configurations.matching { it.name.contains("UnitTest", ignoreCase = true) }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

// The device lane reads the same held-out frames the host test does, from the test APK's assets.
extensions.configure<com.android.build.api.dsl.LibraryExtension> {
    sourceSets.getByName("androidTest").assets.directories.add("src/test/resources")
}

dependencies {
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

// ONNX Runtime's desktop build needs the Microsoft C++ runtime at 14.40 or newer, and the runtime that ships *inside*
// a JDK is older, so a Windows host test that loads ONNX Runtime dies with an access violation in `msvcp140.dll`.
// Point this variable at a copy of the JDK whose three runtime DLLs were replaced with the system's (docs/eval.md).
// Nothing is needed on Linux or macOS, nor anywhere in the Android build.
providers.environmentVariable("OPENSCANNER_ORT_JAVA_HOME").orNull?.let { home ->
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        javaLauncher.unset()
        executable = File(home, "bin/java" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "").path
    }
}
