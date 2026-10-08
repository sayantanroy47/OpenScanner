// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    // `ai.onnxruntime` is part of this module's public surface: a model engine receives an `OrtSession`.
    api(libs.onnxruntime.android)
    api(project(":core:common"))

    // The host lane runs the same `.onnx` files through ONNX Runtime's desktop build (M1 plan D7). The two
    // artefacts publish the same Java classes, so a unit test classpath must carry exactly one of them.
    testImplementation(libs.onnxruntime.desktop)
}

// The Android runtime has no native library a host JVM can load; the desktop one does.
configurations.matching { it.name.contains("UnitTest", ignoreCase = true) }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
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
