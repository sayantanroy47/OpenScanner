# Test environment notes

Two constraints of this build machine shape how the test suite is written. Both are recorded here
rather than worked around silently, because both are properties of the machine and not of the app.

## Robolectric cannot run under the JDK that launches Gradle

Robolectric 4.17 reaches into `java.io.FileDescriptor` internals through its `AndroidInterceptors`.
A JDK newer than 21 refuses that access, and this machine's only JDK is 24, so any test annotated
`@RunWith(RobolectricTestRunner::class)` fails during environment setup with:

```
java.lang.RuntimeException: Failed to interact with raw FileDescriptor internals; perhaps JRE has changed?
    at org.robolectric.interceptors.AndroidInterceptors$FileDescriptorInterceptor.setInt
```

The build already pins what it can:

- `build-logic` compiles on a provisioned JDK 21 toolchain;
- `ANDROID_JAVA_TOOLCHAIN` in `AndroidCommon.kt` pins every Android module's Kotlin toolchain to 21
  and gives each `Test` task that JDK's launcher.

That is not enough, because Robolectric resolves its own runtime JVM. Two ways out, in order of
preference:

1. **Install a JDK 21 and run Gradle on it.** `org.gradle.java.home` in `gradle.properties` pointing
   at a JDK 21 makes every Robolectric test work with no code change. This is the fix to apply on a
   machine that has the JDK.
2. Keep unit tests free of Robolectric. That is what the current suite does, and it shaped one
   design decision: `core:data`'s storage tests exercise `FileStore` directly, because `FileStore`
   takes `File` objects and needs no Android framework at all.

Tests that genuinely need the Android framework - the Room migration tests, the FTS5 tests of
Phase 10, the instrumented CameraX smoke test - are `androidTest` sources and run on a device or an
emulator, which is where the plan puts them anyway.

## Native engines and models

MuPDF, ONNX Runtime, OpenCV and zxing-cpp are wired as prebuilt Gradle dependencies, but no model
files ship: the detector, page-orientation, OCR and barcode weights are all downloads. Every path
that needs one therefore runs behind its feature flag with the documented fallback (the classic
detector for detection, "original" for the filters that need a model), which is the plan's own cut
line rather than a silent stub.

Perf gates (NFR-PERF-002/003/004) and the golden-image and OCR eval harnesses need a physical
device with real photographs; they cannot be run here.