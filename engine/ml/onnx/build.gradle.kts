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
