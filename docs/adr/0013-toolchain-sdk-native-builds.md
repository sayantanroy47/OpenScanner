# 0013. Toolchain, SDK levels and from-source native builds

- Status: Accepted
- Date: 2026-10-06
- Related: ARD §16 Performance, ARD §17 Build, flavors and delivery (§17.1 pinned versions); ADR-0006,
  ADR-0008, ADR-0009

## Context
ARD §17 assumed compileSdk = targetSdk = 36, convention plugins that apply the Kotlin Android plugin, KSP
in many modules and an unpinned slim OpenCV build. It also listed "minSdk choice" as a planned ADR. Since
then:
- Google Play has required **targetSdk 36** for new apps and updates since 31 Aug 2026.
- Compose 1.12 requires **compileSdk 37**. Android 17 (API 37) ignores orientation and resizability
  restrictions for apps that target it.
- Raising minSdk from 26 to 28 would drop only about 3 points of active devices; raising it to 31 would
  drop about 29. Every library floor checked is at or below API 24, except Room 3 and the zxing-cpp
  wrapper, whose floors aren't documented.
- Since AGP 9.0, Kotlin support is built into AGP. AGP 9.4.0 needs Gradle 9.6+ and JDK 17, compiles up to
  API 37 and defaults to NDK 28.2, which gives 16 KB page alignment.
- F-Droid requires native code to be built from source. The official OpenCV AAR is 153 MB (33.5 MB arm64
  library). The KleidiCV HAL, on by default for Android arm64 since OpenCV 4.11, accelerates most of the
  scanner's hot primitives. OpenCV 5.0 moves `convexHull` and `findHomography` into a new module and
  restructures the Java API.
- F-Droid warns that `baseline.prof` is sometimes not reproducible, and that R8 output can depend on the
  build machine's CPU core count.

## Decision
- **Toolchain:** Kotlin 2.4.20 (K2) through **AGP 9.4.0's built-in Kotlin**; convention plugins don't
  apply `org.jetbrains.kotlin.android` and use the new variant DSL only. Gradle 9.8.0 (9.7.1 is the
  zero-warning fallback), **JDK 24**, NDK 28.2.13676358. Configuration cache on; Isolated Projects off.
  KSP2 2.3.12 runs only in `core:database` (Room 3).
- **SDK levels:** **compileSdk 37, targetSdk 36, minSdk 26.** targetSdk moves to 37 only after the
  portrait-locked camera and review screens are tested under API 37's orientation and resizability rules.
  `RenderEffect` (API 31) and AGSL (API 33) are gated at runtime.
- **Native code is built from source in-tree** with CMake and NDK 28.2, in both flavors:
  - **OpenCV 4.14.0** with only `core`, `imgproc` and `photo`, no Java bindings, and the **KleidiCV HAL**.
    Sauvola/Wolf thresholding is our own code, not opencv_contrib. OpenCV 5.x waits until the imaging
    engine has golden tests.
  - ONNX Runtime 1.30.0 (ADR-0009), zxing-cpp 3.1.1, libjpeg-turbo 3.2.0 and MuPDF 1.28.5 (ADR-0002).
- **Release builds:** R8 full mode with AGP's `optimization { enable = true }`, Baseline Profiles and
  Startup Profiles.
- **Reproducible `foss` builds:** pin AGP and R8, and build in a container with a fixed CPU core count.
  Spike S16 checks that profiles and R8 output rebuild bit-identically.
- Exact versions live in ARD §17.1 and the version catalog.
- This decision replaces the planned "minSdk choice" ADR.

## Consequences
- + Current toolchain and Compose 1.12, Play-compliant target, and 16 KB page alignment by default.
- + Native libraries are F-Droid-acceptable and far smaller than the official prebuilt packages.
- + minSdk 26 keeps nearly every active device.
- − We maintain five native builds. CI caches them, and Renovate proposes upgrades for review.
- − The AGP 9 DSL migration means some third-party Gradle plugins may lag.
- − Kotlin upgrades are tied to Metro (ADR-0008) and KSP2 releases.

## Alternatives considered
- **minSdk 28:** a few newer APIs for about 3 points of devices; not needed yet.
- **minSdk 31:** drops about 29 points of active devices.
- **targetSdk 37 now:** API 37's orientation and resizability changes are untested on our portrait-locked
  screens.
- **Official OpenCV AAR or other prebuilt native AARs:** too large, and F-Droid rejects prebuilt binaries.
- **OpenCV 5.0 now:** module churn, a C++17 requirement and a restructured Java API, while both reference
  open-source scanners are still on 4.x.

## Amendment (2026-10-07)
- **JDK 24** replaces JDK 17 as the toolchain: it runs Gradle, compiles every module and runs every test. Android
  bytecode stays at `JvmTarget.JVM_17`. The JDK 21 test pin added during the MVP (for Robolectric) and the foojay
  auto-provisioning are removed; Robolectric is made to run on JDK 24, or its tests move to the emulator lane
  ([ROADMAP §2.2](../ROADMAP.md#22-toolchain)).
- **Timing of the from-source builds:** each native library is built from source in the phase whose feature first
  needs it (ONNX Runtime in 1.3, zxing-cpp in 1.7, MuPDF in 1.11; OpenCV and libjpeg-turbo with the first imaging
  phase that needs them). The MVP plan's "prebuilt until the release phase" stage is dropped, so no prebuilt native
  AAR ships in any release. The decision itself (from source, in-tree, CMake + NDK 28.2) is unchanged.
