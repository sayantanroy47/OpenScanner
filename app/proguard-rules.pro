# SPDX-License-Identifier: AGPL-3.0-or-later
# OpenScanner R8 rules.
#
# Everything here is a keep rule for something R8 cannot see through: a type the app looks up by
# name at runtime, a JNI entry point, or a serialized wire format. R8's full mode is on
# (`android.enableR8.fullMode=true`), and the release builds are the ones that matter, so a rule is
# added when a release-only failure proves it is needed rather than speculatively.

# ---------------------------------------------------------------------------------------------
# Navigation 3 routes (ADR-0001)
#
# NavKey implementations are serialized into the saved back stack, so their serializers are resolved
# reflectively from the `@Serializable` companion. R8 keeps `@Serializable` classes and their
# generated serializers, but the companion's `serializer()` function is looked up by name.
# ---------------------------------------------------------------------------------------------
-keepclassmembers class **$$serializer {
    *** serializer(...);
}
-keepclasseswithmembers, allowobfuscation, allowshrinking class kotlinx.serialization.KSerializer {
    *** serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keep, allowshrinking, allowobfuscation class <1>$$serializer {
    *;
}

# ---------------------------------------------------------------------------------------------
# kotlinx.serialization runtime
# ---------------------------------------------------------------------------------------------
-keepattributes RuntimeVisibleAnnotations, AnnotationDefault
-dontnote kotlinx.serialization.**

# ---------------------------------------------------------------------------------------------
# JNI
#
# Every native bridge is reached from C++ through a JNI symbol name derived from the class and
# method name, so the class cannot be renamed and the method cannot be removed or renamed. The
# classes are named one by one as their native build lands (1.1-21 libjpeg-turbo, 1.3-05 ORT,
# 1.3-06 OpenCV, 1.7-07 zxing-cpp, 1.11-01 MuPDF); an engine without a native build has no JNI
# class and therefore no rule here.
# ---------------------------------------------------------------------------------------------
-keepclasseswithmembernames, includedescriptorclasses class * {
    native <methods>;
}

# ONNX Runtime's JNI goes the other way too: its C++ finds Java classes and constructors by name
# (TensorInfo, OnnxTensor, OrtException, ...) to hand results back, and the AAR ships no rule for it.
# Renamed, the first detector run aborts the process ("JNI DETECTED ERROR: java_class == null" in
# OrtSession.run), which is the camera closing a second after it opens.
-keep class ai.onnxruntime.** { *; }

# ---------------------------------------------------------------------------------------------
# WorkManager (1.1-17)
#
# Workers are constructed by name from the persisted work database, which survives process death and
# an app upgrade, so a renamed worker class is work that can never run again.
# ---------------------------------------------------------------------------------------------
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ---------------------------------------------------------------------------------------------
# Room 3
#
# Room generates its implementations at compile time and resolves them by name; the generated
# `_Impl` suffix and the entity constructors it reflects into must stay.
# ---------------------------------------------------------------------------------------------
-keep class * extends androidx.room3.RoomDatabase { <init>(); }
-keep @androidx.room3.Entity class * { *; }
-dontwarn androidx.room3.paging.**

# ---------------------------------------------------------------------------------------------
# Compose
# ---------------------------------------------------------------------------------------------
-dontwarn androidx.compose.**

# ---------------------------------------------------------------------------------------------
# Coroutines
# ---------------------------------------------------------------------------------------------
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
