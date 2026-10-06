# Document detection, geometric correction and image enhancement on Android (as of 6 Oct 2026)

Scope: the classic CV library, on-device ML runtimes, open models for each task, and GPU acceleration for filters, for OpenScanner (AGPL-3.0, Kotlin + Compose + C++ engine, minSdk 26, `foss` + `play` flavors, Pixel 6a / Galaxy A55 reference devices).

Method note: release dates and versions come from the GitHub Releases API, Maven Central / Google Maven `maven-metadata.xml`, and the GitLab API, all queried on 2026-10-06. AAR native-library sizes were measured by reading each AAR's ZIP central directory over HTTP range requests (exact uncompressed arm64-v8a `.so` sizes). "Inference" bullets are my reasoning, not sourced facts.

---

## 1. Classic CV library: which OpenCV version, Maven artifact, binary size, slim builds, KleidiCV/NEON, alternatives

### Takeaway
OpenCV ships two maintained lines. 5.0.0 came out on 2026-06-06 and 4.14.0 on 2026-07-19. Both are on Maven Central as `org.opencv:opencv`, but the official AAR is huge: about 33.5 MB of arm64 `.so` and a 153 MB AAR. A from-source slim build (core + imgproc + photo, plus `geometry` on 5.x) with the KleidiCV HAL is the right choice. That HAL has been on by default for Android arm64 since 4.11 and accelerates almost every primitive a scanner needs, including YUV→RGB, resize, warpPerspective, blur, morphology, threshold, Sobel and LK optical flow. It is also what F-Droid's build-from-source expectation needs anyway.

### Cited Findings
**Versions and dates**
- OpenCV release dates (GitHub Releases API): 4.14.0 on 2026-07-19, 5.0.0 on 2026-06-06, 4.13.0 on 2025-12-31, 4.12.0 on 2025-07-02 and 4.11.0 on 2025-01-09. 5.0.0-alpha was a pre-release on 2024-12-05. — [opencv/opencv releases](https://github.com/opencv/opencv/releases)
- The 4.x line kept getting feature releases after 5.0: 4.14.0 shipped six weeks after 5.0.0. — [opencv/opencv releases](https://github.com/opencv/opencv/releases)
- 5.0.0 release note: the original Android SDK "was built with old NDK and includes standard C++ library not properly aligned for devices with 16kb pages. Please use the package with '16kb-page-fix' suffix for Google Play releases." — [OpenCV 5.0.0 release](https://github.com/opencv/opencv/releases/tag/5.0.0)

**Maven artifact and size**
- Maven Central `org.opencv:opencv`: latest/release is 5.0.0 (metadata lastUpdated 2026-07-21), and 4.14.0 is also published. — [Maven Central org/opencv/opencv](https://repo1.maven.org/maven2/org/opencv/opencv/maven-metadata.xml)
- Measured sizes:
  - `opencv-5.0.0.aar` is 153.0 MB. Its `jni/arm64-v8a/libopencv_java5.so` is 33.48 MB uncompressed (13.60 MB compressed), plus `libc++_shared.so` at 1.33 MB.
  - `opencv-4.14.0.aar` is 123.4 MB.
  - The official GitHub `opencv-5.0.0-android-sdk.zip` is 318 MB.
  - Sources: [opencv-5.0.0.aar](https://repo1.maven.org/maven2/org/opencv/opencv/5.0.0/opencv-5.0.0.aar), [OpenCV 5.0.0 release assets](https://github.com/opencv/opencv/releases/tag/5.0.0)

**opencv-mobile (prebuilt minimal OpenCV)**
- opencv-mobile (nihui, Apache-2.0) is a prebuilt minimal OpenCV. v36 was released 2026-07-12 and ships 4.13.0 and 5.0.0 Android packages.
- Its 5.0.0 Android zip is 25–26 MB, against 303 MB for the official one.
- It is built with NDK r29, and the "KleidiCV HAL [is] enabled for Android arm64-v8a".
- It shrinks the binary by:
  - re-implementing highgui with stb;
  - disabling RTTI and exceptions;
  - keeping only selected modules.
- It states: "opencl on android is slow… Write metal on ios and opengles/vulkan on android if you need good gpu acceleration."
- Sources: [nihui/opencv-mobile README](https://github.com/nihui/opencv-mobile), [v36 release](https://github.com/nihui/opencv-mobile/releases/tag/v36)
- Measured arm64-v8a static-library sizes in opencv-mobile 5.0.0 (`.a` before linking):

  | Library | Size |
  |---|---|
  | core | 5.82 MB |
  | imgproc | 7.31 MB |
  | photo | 1.80 MB |
  | geometry | 2.62 MB |
  | features | 1.19 MB |
  | video | 0.87 MB |
  | highgui | 0.27 MB |
  | libkleidicv | 2.13 MB |
  | kleidicv_thread | 0.42 MB |
  | kleidicv_hal | 0.04 MB |

  — [opencv-mobile-5.0.0-android.zip](https://github.com/nihui/opencv-mobile/releases/download/v36/opencv-mobile-5.0.0-android.zip)

**OpenCV 4 → 5 migration**
- calib3d is split into `geometry` (findHomography, solvePnP), `calib`, `stereo` and `ptcloud`.
- features2d is renamed `features`.
- Computational geometry (`convexHull`, `fitEllipse`, `Subdiv2D`) moves from imgproc to `geometry`.
- ML and G-API move to opencv_contrib.
- The legacy C API is removed and C++17 is required.
- The Java API is still provided, but restructured (e.g., `org.opencv.calib3d.Calib3d` → `org.opencv.geometry.Geometry`).
- Source: [OpenCV 4→5 migration guide](https://github.com/opencv/opencv/wiki/OpenCV-4-to-5-migration)

**KleidiCV (Arm's acceleration HAL)**
- Apache-2.0; "high-performance image processing functions for AArch64", plugged in through the OpenCV HAL. — [KleidiCV README](https://gitlab.arm.com/kleidi/kleidicv)
- Versioning: 0.7.0 on 2025-12-17, then calendar versions 26.03 (2026-03-26), 26.06 (2026-06-26) and 26.09 (2026-09-30). — [KleidiCV releases (GitLab API)](https://gitlab.arm.com/kleidi/kleidicv/-/releases)
- "The OpenCV Android SDK from version 4.11 includes KleidiCV acceleration already." — [KleidiCV doc/opencv.md](https://gitlab.arm.com/kleidi/kleidicv/-/blob/main/doc/opencv.md); [Arm Newsroom](https://newsroom.arm.com/blog/arm-kleidicv-opencv-integration) (it is "enabled by default in OpenCV 4.11 on Android", with an "up to 4x performance uplift")
- KleidiCV 0.2.0 plugged into OpenCV's multithreading framework. — [Arm community blog](https://developer.arm.com/community/arm-community-blogs/b/ai-blog/posts/kleidicv030-updates)
- Accelerated functions listed in KleidiCV's functionality doc include:
  - YUV420/YUV422 → RGB/RGBA conversion (`cvtColor`);
  - Resize (linear), WarpPerspective, Remap, Rotate, Transpose, Flip;
  - Gaussian Blur (any kernel size), Median Blur, Filter2D/sepFilter2D, Sobel;
  - Dilate/Erode/Morphology;
  - Threshold binary, InRange, Compare, Add/Sub/Absdiff, MinMax;
  - LK optical-flow pyramid.
  - Source: [KleidiCV functionality.md](https://gitlab.arm.com/kleidi/kleidicv/-/blob/main/doc/functionality.md)

**Line detection and binarization functions**
- LSD (`LineSegmentDetector`) was removed in OpenCV 3.4.6–3.4.15 and 4.1.0–4.5.3 over a license conflict. It was restored once the "Computation of a NFA" code was published under MIT, so it is available in current 4.x and 5.x. — [OpenCV LineSegmentDetector docs](https://docs.opencv.org/4.12.0/javadoc/org/opencv/imgproc/LineSegmentDetector.html)
- Sauvola, Wolf and NICK binarization are in opencv_contrib's `ximgproc` (`niBlackThreshold(..., BINARIZATION_SAUVOLA | BINARIZATION_WOLF | BINARIZATION_NICK)`), not in the main repo. opencv_contrib is Apache-2.0. — [ximgproc.hpp](https://github.com/opencv/opencv_contrib/blob/4.x/modules/ximgproc/include/opencv2/ximgproc.hpp)

**What open-source scanners do**
- MakeACopy (on F-Droid) builds OpenCV 4.13.0 native libraries from source via a Git submodule (`scripts/build_opencv_android.sh`) and vendors the needed OpenCV Java classes into its own tree. — [egdels/makeacopy README](https://github.com/egdels/makeacopy)
- OSS Document Scanner (Akylas, MIT) uses the prebuilt opencv-mobile 4.13.0 package rather than building OpenCV itself. — [OSS-DocumentScanner README](https://github.com/ossappscollective/OSS-DocumentScanner)

### Inferences
- **Recommendation:** build OpenCV from source in CMake with:
  - `BUILD_LIST=core,imgproc,photo` (+ `geometry` on 5.x if `findHomography`/`convexHull` are used; `approxPolyDP`/`findContours` stay in imgproc per the migration guide's list);
  - `WITH_KLEIDICV=ON`;
  - no Java bindings (call it from your own JNI/C++ engine);
  - NDK r28+ for 16 KB alignment.
- Expected linked size is a few MB for arm64. That estimate comes from the opencv-mobile static sizes above with dead-code stripping, and it is unmeasured. It beats both the 33.5 MB official `.so` and a Maven dependency, which F-Droid would rather see built from source anyway.
- **4.14 vs 5.0 for the MVP:** 4.x is still getting releases, and both reference OSS scanners use 4.13. 5.0 brings module churn (geometry/features) but is where development is heading. Choose 4.14.x for the MVP with a planned 5.x migration, or start on 5.0 if the team accepts early-major-release risk. Either is buildable from source under Apache-2.0.
- **Sauvola/Wolf:** either pull just `ximgproc` from contrib, or implement it directly. It is about 50 lines using integral images for local mean/variance, which avoids the contrib dependency.
- **libyuv + custom kernels as an alternative:** viable for YUV→RGB/scale/rotate. However, KleidiCV already accelerates these inside OpenCV, so libyuv mainly helps if OpenCV is dropped altogether. That would mean hand-writing contours, LSD/Hough, warpPerspective and morphology, which costs significant effort for little size gain.

### Gaps
- I could not find a published linked `.so` size for a core+imgproc+photo-only OpenCV Android build. It has to be measured.
- I didn't verify whether the official Maven `org.opencv:opencv` 5.0.0 AAR has the 16 KB fix (the note refers to the GitHub SDK zip). It is irrelevant if building from source.
- No independent benchmark of KleidiCV speedups on Tensor G1 or Exynos 1480 was found. Arm's "up to 4x" is a vendor claim.
- I did not verify libyuv's current version or license (its source repo is Chromium-hosted).

---

## 2. Inference runtimes on Android: LiteRT, ONNX Runtime, ncnn, MNN, ExecuTorch — size, speed, accelerators, F-Droid compatibility

### Takeaway
For small (≤ 2 GFLOP) document models, a from-source CPU runtime is fast enough and fully FOSS. Two good choices:
- ONNX Runtime, operator-stripped and built from source, which MakeACopy already ships on F-Droid;
- ncnn (BSD-3, CMake, self-contained).

The proprietary pieces are all in the accelerator paths:
- LiteRT 2.x's new GPU accelerator is closed-source and bundled in the official AAR;
- every NPU path (Qualcomm QNN/QAIRT, MediaTek NeuroPilot, Google Tensor SDK) uses vendor binaries;
- NNAPI is deprecated since Android 15 and measured 12× slower than plain CPU in a real scanner.

The reference devices also have no supported LiteRT NPU path (Tensor G1 is not on the list).

### Cited Findings
**LiteRT (formerly TensorFlow Lite), Google, Apache-2.0**
- Releases: v2.2.0 on 2026-08-13 (latest), v2.1.6 on 2026-07-02, v2.1.0 on 2025-12-19, v2.0.2 on 2025-09-17. — [LiteRT releases](https://github.com/google-ai-edge/LiteRT/releases)
- v2.1.0 note: "LiteRT APIs are stable and have achieved feature parity… full feature parity with TensorFlow Lite… we are officially recommending that developers begin their transition to LiteRT." It added an Interpreter API (CPU only) to the Maven v2.1.0+ packages. — [LiteRT v2.1.0](https://github.com/google-ai-edge/LiteRT/releases/tag/v2.1.0)
- The CompiledModel API is the recommended interface. The Interpreter API stays for backward compatibility. — [LiteRT overview](https://developers.google.com/edge/litert/overview)
- GPU accelerator:
  - "The new LiteRT GPU Accelerator isn't open sourced yet. But prebuilts are available." The Android backends are "OpenCL + OpenGL".
  - "For the Kotlin users, the LiteRT Maven package already contains GPU Accelerators."
  - It is powered by "ML Drift".
  - Source: [LiteRT GPU docs](https://developers.google.com/edge/litert/next/gpu)
- Measured: `com.google.ai.edge.litert:litert:2.2.0` (Google Maven) contains arm64 `libLiteRt.so` at 5.51 MB and `libLiteRtClGlAccelerator.so` at 3.11 MB. The second is the closed-source GPU accelerator. The legacy `litert-gpu` artifact's latest is 1.4.2 (2026-03-16). — [litert-2.2.0.aar](https://dl.google.com/android/maven2/com/google/ai/edge/litert/litert/2.2.0/litert-2.2.0.aar), [Google Maven metadata](https://dl.google.com/android/maven2/com/google/ai/edge/litert/litert-gpu/maven-metadata.xml)
- The legacy open-source GPU delegate source (OpenCL `cl/` and GL paths) is still in the LiteRT repo under `tflite/delegates/gpu`. — [LiteRT tflite/delegates/gpu](https://github.com/google-ai-edge/LiteRT/tree/main/tflite/delegates/gpu)
- NPU:
  - Vendors: Google Tensor (AOT; JIT in beta), Qualcomm AI Engine Direct, MediaTek NeuroPilot, Intel OpenVINO, Samsung Exynos AI LiteCore.
  - "API level 31+ is required for NPU support."
  - Vendor runtime libraries are delivered via Play Feature Delivery / AI Packs, or a `litert_npu_runtime_libraries.zip`.
  - Source: [LiteRT NPU docs](https://developers.google.com/edge/litert/next/npu)
- v2.1.3 "Expanded MediaTek NPU support to all applicable Android versions (only Android 15 previously) by supporting bundling MediaTek libraries". v2.2.0 updated Qualcomm QAIRT to SDK 2.47. — [LiteRT releases](https://github.com/google-ai-edge/LiteRT/releases)
- Google Tensor generations: the Tensor SDK page lists Tensor G5 and G6 as supported; the codelab ships G3/G4/G5-compiled models. On both lists, the Pixel 6a's Tensor G1 is absent. — [Tensor SDK page](https://developers.google.com/edge/litert/next/tensor-sdk); [Google Tensor codelab](https://codelabs.developers.google.com/codelabs/google-tensor-ml-sdk) (the two disagree on G3/G4 vs G6)
- F-Droid-oriented fork:
  - `de.schliweb:tensorflow-lite-fdroid` 1.4.1-fdroid (Maven Central, updated 2026-04-19) is "A patched build of TensorFlow Lite (LiteRT) compiled entirely from source without proprietary dependencies (Google Play Services, ai-delivery)". It is Apache-2.0, from the MakeACopy author, with source at egdels/LiteRT.
  - Measured arm64 `libtensorflowlite_jni.so`: 3.20 MB.
  - Sources: [Sonatype page](https://central.sonatype.com/artifact/de.schliweb/tensorflow-lite-fdroid), [egdels/LiteRT](https://github.com/egdels/LiteRT), [AAR](https://repo1.maven.org/maven2/de/schliweb/tensorflow-lite-fdroid/1.4.1-fdroid/tensorflow-lite-fdroid-1.4.1-fdroid.aar)

**NNAPI**
- "NNAPI is deprecated. While you can continue to use NNAPI, we expect the majority of devices in the future to use the CPU backend… we recommend migrating to alternative solutions, for example the TF Lite GPU runtime." It was deprecated in Android 15. — [Android NDK NNAPI guide](https://developer.android.com/ndk/guides/neuralnetworks)
- ONNX Runtime 1.21.0: "Marked NNAPI EP for deprecation (following Google's deprecation of NNAPI)." — [ORT v1.21.0](https://github.com/microsoft/onnxruntime/releases/tag/v1.21.0). The ORT NNAPI EP doc page, however, still presents it without a deprecation notice. — [ORT NNAPI EP docs](https://onnxruntime.ai/docs/execution-providers/NNAPI-ExecutionProvider.html)
- Measured in a production scanner (MakeACopy, Pixel 7a): "NNAPI made inference ~12× slower… (≈620 ms vs. ≈54 ms) with bit-identical results, XNNPACK brought no gain." — [MakeACopy training/README](https://github.com/egdels/makeacopy/blob/main/training/README.md)

**ONNX Runtime (Microsoft, MIT)**
- Releases: v1.30.0 on 2026-09-10 (latest feature release); v1.28.3 patch on 2026-10-02; v1.29.0 on 2026-08-12; v1.25.0 on 2026-04-20. There are separate plugin EP releases (`plugin-ep-webgpu/v0.4.0` on 2026-09-22, `plugin-ep-cuda/v0.1.0`). — [ORT releases](https://github.com/microsoft/onnxruntime/releases)
- v1.25.0 removed the ArmNN EP ("migrate to the MLAS/KleidiAI-backed CPU EP or QNN EP") and "Added 16KB page size alignment for Android". — [ORT v1.25.0](https://github.com/microsoft/onnxruntime/releases/tag/v1.25.0)
- v1.29.0: "POSIX telemetry is now available on Linux, macOS, Android, and iOS when ONNX Runtime is built with telemetry enabled… setting `ORT_DISABLE_TELEMETRY=1`… disables non-Windows telemetry." — [ORT v1.29.0](https://github.com/microsoft/onnxruntime/releases/tag/v1.29.0)
- Measured AAR sizes:
  - `onnxruntime-android` 1.30.0 AAR is 53.0 MB; arm64 `libonnxruntime.so` is 32.99 MB (12.4 MB compressed).
  - `onnxruntime-android-qnn` 1.29.0 has a 23.99 MB arm64 `.so` and depends on `com.qualcomm.qti:qnn-runtime:2.42.0`, which is Qualcomm's proprietary runtime.
  - Sources: [onnxruntime-android 1.30.0](https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.30.0/), [onnxruntime-android-qnn 1.29.0 POM](https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.29.0/onnxruntime-android-qnn-1.29.0.pom)
- Size reduction: `--minimal_build` (ORT-format models only), `--include_ops_by_config` (only your model's operators), `--disable_ml_ops`, `--disable_exceptions`. The docs give no concrete Android size numbers. — [ORT custom build docs](https://onnxruntime.ai/docs/build/custom.html)
- MakeACopy precedent:
  - Both editions use "an operator-stripped ONNX Runtime build that includes only the operators required for document detection". The light edition uses "a minimal ONNX Runtime AAR".
  - ORT is "built from source (CPU execution provider, Java bindings) using the submodule at `external/onnxruntime`".
  - The app is on F-Droid.
  - Sources: [MakeACopy README](https://github.com/egdels/makeacopy), [F-Droid listing](https://f-droid.org/packages/de.schliweb.makeacopy)

**ncnn (Tencent, BSD-3-Clause)**
- Releases: 20260526 (latest, 2026-05-26), 20260113, 20250916, 20250503. 20250503 enabled "Android 16KB pagesize compilation by default". The Android prebuilt package is about 17–23 MB (with/without Vulkan, all ABIs). — [ncnn releases](https://github.com/Tencent/ncnn/releases)
- License: ncnn source and binary are under BSD 3-Clause, with some third-party exceptions. — [ncnn LICENSE](https://github.com/Tencent/ncnn/blob/master/LICENSE.txt)
- Measured by ncnn's `benchncnn` on a Pixel 4a 5G (Snapdragon 765G, Adreno 620):

  | Model | CPU, 4 threads | Vulkan GPU |
  |---|---|---|
  | mobilenet_v3 | 12.54 ms | 32.87 ms |
  | squeezenet | 10.36 ms | 25.53 ms |
  | nanodet_m | 22.85 ms | 47.73 ms |
  | yolo-fastestv2 | 12.15 ms | 39.13 ms |

  The GPU is slower than the CPU for small nets on this mid-range SoC. — [ncnn benchmark README](https://github.com/Tencent/ncnn/blob/master/benchmark/README.md)

**MNN (Alibaba, Apache-2.0)**
- Releases: 3.6.1 on 2026-07-23 (Hexagon NPU backend for Qualcomm), 3.6.0 on 2026-06-16, 3.5.0 on 2026-04-07 (Vulkan LLM), 3.4.0 on 2026-02-07.
- Backends: CPU, OpenCL, Vulkan, QNN, MediaTek NPU.
- Source: [MNN releases](https://github.com/alibaba/MNN/releases)

**ExecuTorch (Meta/PyTorch, BSD)**
- Releases:
  - v1.0.0 on 2025-10-18, which marked "the official transition out of beta status";
  - v1.2.0 on 2026-04-01 (Vulkan int8, Vulkan 1.0 support, smaller binaries);
  - v1.5.0 on 2026-09-16;
  - v1.5.1 on 2026-09-23 (latest).
  - Sources: [ExecuTorch releases](https://github.com/pytorch/executorch/releases), [newreleases 1.0.0](https://newreleases.io/project/pypi/executorch/release/1.0.0)
- Vulkan backend (ET-VK): GLSL compute-shader library, FP32/FP16, 8/4-bit quantized linear, "specific focus for Android GPUs". It ships in the `executorch-android-vulkan` package. — [ExecuTorch Vulkan docs](https://docs.pytorch.org/executorch/1.0/backends/vulkan/vulkan-overview.html)
- Measured: `org.pytorch:executorch-android:1.5.1` AAR is 7.6 MB, with arm64 `libexecutorch.so` at 9.06 MB (XNNPACK CPU). The Vulkan variant's `.so` is 18.25 MB. — [Maven Central executorch-android](https://repo1.maven.org/maven2/org/pytorch/executorch-android/maven-metadata.xml)
- License: BSD. — [ExecuTorch LICENSE](https://github.com/pytorch/executorch/blob/main/LICENSE)

**F-Droid policy**
- Forum reply, 2025-11-19, Licaon_Kter: pre-compiled binaries from Maven Central are allowlisted, but Maven Central "offers no guarantee that the artifact vend from there is built from OSS code". The recommended path is to build the AAR in F-Droid's pipeline. — [F-Droid forum](https://forum.f-droid.org/t/policy-clarification-can-applications-integrate-pre-compiled-aar-libraries/33624)

**Cross-runtime benchmarks**
- I found no rigorous, recent public benchmark comparing LiteRT vs ORT vs ncnn vs MNN on the same mid-range phone and model. Search results were opinion pieces or forum posts (e.g., an unverified Product Hunt thread on a Galaxy A33). — [search result example](https://www.producthunt.com/p/general/i-ported-my-ios-ai-dashcam-to-android-and-the-neural-engine-gap-is-brutal-here-are-the-numbers)

### Inferences
**Runtime choice**
- **For `foss`:** use ONNX Runtime, built from source as a minimal/reduced-ops build with the CPU EP (MLAS, with KleidiAI on arm64). Second choice is ncnn built from source. Both are proven, fully FOSS, and ORT has a working F-Droid precedent.
- If you build ORT, keep telemetry disabled. It is opt-in at build time per the 1.29 notes, but verify, so F-Droid doesn't flag a tracking anti-feature.
- **LiteRT in `foss`:** usable only via the legacy open-source Interpreter + XNNPACK path, built from source (as egdels/LiteRT does). The official 2.x AAR is effectively a `foss` blocker because it bundles the closed GPU accelerator (`libLiteRtClGlAccelerator.so`).
- **For `play`:** the official LiteRT 2.x CompiledModel with the GPU accelerator is permissible. But the ncnn data above suggests GPUs rarely beat CPU for sub-2-GFLOP models on mid-range SoCs, so the GPU path is unlikely to help the detector.
- **NPU:**
  - Every path is vendor-proprietary, so none can ship in `foss`.
  - LiteRT NPU needs API 31+, Play delivery for vendor libs, and AOT per-SoC compiled models.
  - Tensor G1 (Pixel 6a) isn't supported, and the Exynos 1480 isn't mentioned in the sources I found.
  - Low payoff for the MVP even in `play`.
- **Avoid NNAPI in both flavors:** it is deprecated and measured slower.
- **Runtime consolidation:** one runtime for detection, orientation and (later) dewarp/shadow models keeps APK size down. ORT reads ONNX, which the open models export natively (DocAligner, DocQuadNet, DocShadow-ONNX, paddle2onnx outputs). That is the strongest argument for ORT over ncnn or LiteRT.

**Binary size**
- Ranking of the measured arm64 `.so` sizes:
  1. ORT full: 33 MB
  2. ExecuTorch + Vulkan: 18.3 MB
  3. ExecuTorch XNNPACK: 9.1 MB
  4. LiteRT 2.2.0 core + GPU accelerator: 5.5 + 3.1 MB
  5. TFLite F-Droid fork: 3.2 MB
- An operator-stripped ORT minimal build should land in the low single-digit MB, by analogy with MakeACopy's light edition. I have not measured this.

**Startup cost**
- Not measured in any source I found. In general, ORT-format models with minimal builds skip graph-optimization at load, and ncnn loads quickly (param+bin). Benchmark cold start on the Pixel 6a.

**ExecuTorch**
- Mature (1.x) and BSD, with a Vulkan backend that is fully open source.
- The ecosystem is PyTorch-native, but it is weaker for classic CV ONNX models, and its LLM-focused releases matter little here.
- Reasonable as a secondary option if the team trains in PyTorch and wants an open GPU path.

### Gaps
- Startup/cold-load times for any runtime on Pixel 6a or Galaxy A55: no measured sources.
- The size of an ORT 1.30 minimal build containing only a MobileNetV3 heatmap model's operators: not published. MakeACopy's light edition likely has it, but I didn't extract the number.
- Whether F-Droid accepts the official `org.tensorflow`/`com.google.ai.edge.litert` AARs: the forum thread doesn't name them. The existence of an "fdroid" fork removing "ai-delivery" implies the official artifacts are problematic, but that is not a policy statement.
- OpenCL/Vulkan driver quality on the Galaxy A55's Xclipse 530 (AMD RDNA2-based) GPU: no source found. — [GSMArena A55 GPU](https://m.gsmarena.com/samsung_galaxy_a55_runs_geekbench_xclipse_530_gpu_confirmed-news-60977.php)
- ai-benchmark.com results for these SoCs were not retrieved.

---

## 3. Open models for real-time document quad detection — licenses, size, accuracy, speed, training data; what OSS scanners ship

### Takeaway
The best-fit open options are small corner-heatmap networks:
- MakeACopy's DocQuadNet-256: MobileNetV3, corner heatmaps + mask, Apache-2.0 ONNX weights, about 54 ms on a Pixel 7a CPU, shipping on F-Droid;
- DocsaidLab DocAligner: Apache-2.0 code; its LC050/LC100 models have 0.4–1.2 M params, 1.2–1.6 GFLOPs and 0.98–0.99 Jaccard on SmartDoc 2015, but the weight license and training data are not stated.

Generic segmenters are open but poorly matched:
- YOLO-seg is AGPL-3.0, compatible with an AGPL app;
- RF-DETR-Seg is Apache-2.0 but 33 M+ params;
- MobileSAM/EfficientSAM are Apache-2.0 but prompt-based and far from real-time on a phone CPU.

### Cited Findings
**MakeACopy DocQuadNet-256 (shipping on F-Droid)**
- Architecture: MobileNetV3 (large or small) backbone; 256×256 RGB input; outputs four 64×64 corner heatmaps plus a 64×64 document-mask head.
- Training: pretrained on the UVDoc dataset, fine-tuned on SmartDoc 2015, DTD background replacement and CORD receipts. No datasets are redistributed. The training pipeline and scripts are in the repo.
- License: "The exported ONNX inference model is an independently created work and is licensed under the Apache License 2.0."
- Sources: [MakeACopy README](https://github.com/egdels/makeacopy), [training/README](https://github.com/egdels/makeacopy/blob/main/training/README.md)
- Runtime pipeline:
  - Live preview: one pass per analysed frame (throttled), smoothed with a One-Euro filter, with OpenCV contour/Hough detection as fallback.
  - Crop screen: test-time rotation when confidence is low. Confidence is "heatmap peak probability × the agreement between the corner quad and the segmentation mask".
  - It compares against the OpenCV candidate and finally "snapped to image gradients at full resolution".
  - Source: [MakeACopy README](https://github.com/egdels/makeacopy)
- Measured accuracy (mean corner error relative to image diagonal, failures count as 100%, shipped model vs previous):

  | Test set | Single pass | Crop screen |
  |---|---|---|
  | Tilted hold-out, n=150 | 5.2% → 1.4% | 1.9% → 1.0% |
  | Upright own photos, n=61 | 3.9% → 2.5% | — |
  | SmartDoc val, n=75 | 0.45% → 0.40% | — |

  "What remains hard… small documents and cluttered, low-contrast backgrounds." Without rotation augmentation the model "fails on documents tilted by more than ~20°". — [training/README](https://github.com/egdels/makeacopy/blob/main/training/README.md)
- Latency: about 54 ms per pass on a Pixel 7a, ORT CPU EP, 2 threads. — [training/README](https://github.com/egdels/makeacopy/blob/main/training/README.md)

**DocAligner (DocsaidLab, Apache-2.0 code)**
- Repo last pushed 2026-01-13. — [DocsaidLab/DocAligner](https://github.com/DocsaidLab/DocAligner)
- Two families:
  - a point-regression model (PP-LCNet + cross-attention, 128×128 input);
  - heatmap models (LCNet / FastViT / MobileNetV2 backbones + BiFPN, Adaptive Wing loss).
- Distributed as ONNX for ONNX Runtime.
- Source: [DocAligner README](https://github.com/DocsaidLab/DocAligner)
- SmartDoc 2015 benchmark (Jaccard index):

  | Model | Params | FP32 size | GFLOPs | Jaccard |
  |---|---|---|---|---|
  | LC050 | 0.4 M | 1.7 MB | 1.2 | 0.9826 |
  | LC100 | 1.2 M | 4.9 MB | 1.6 | 0.9892 |
  | FastViT_T8 | 3.3 M | 13.1 MB | 1.7 | 0.9906 |
  | MBV2_140 | 3.7 M | 14.7 MB | 2.4 | 0.9909 |
  | FastViT_SA24 | 20.8 M | 83.1 MB | 8.5 | 0.9937 |
  | PReg-LC050-XAtt (regression) | 1.1 M | 4.5 MB | 0.22 | 0.9596 |

  No latency, weight-license or training-data details are given on that page. — [DocAligner benchmark](https://docsaid.org/en/docs/docaligner/benchmark)
- The README notes that early SmartDoc papers "split the SmartDoc 2015 dataset into training and testing sets by themselves to improve scores" (benchmark overfitting). — [DocAligner README](https://github.com/DocsaidLab/DocAligner)
- Note: arXiv 2306.05749 "DocAligner: Annotating Real-world Photographic Document Images…" is a different, unrelated project (a dataset-annotation method). — [arXiv 2306.05749](https://arxiv.org/abs/2306.05749v1)

**LDRNet (MIT)**
- Corner-point, border-line and document-class branches with a "Line Loss".
- Claims "up to 790 FPS… 47x faster" with comparable Jaccard.
- The repo has 24 stars and was last pushed in 2023.
- Sources: [arXiv 2206.02136](https://arxiv.org/abs/2206.02136), [niuwagege/LDRNet](https://github.com/niuwagege/LDRNet)

**Generic detection/segmentation models**
- Ultralytics:
  - The repo is AGPL-3.0 and now advertises YOLO27/YOLO26/YOLO11/YOLOv8. — [ultralytics/ultralytics](https://github.com/ultralytics/ultralytics)
  - YOLO26 (Oct 2025) is NMS-free and edge-optimized, with tasks including instance segmentation. Ultralytics offers AGPL-3.0 "free for open-source projects but requires derivative works to be open-sourced". Weights download from Ultralytics assets. — [Ultralytics docs](https://docs.ultralytics.com/)
- YOLOv8-Seg (AGPL-3.0, from RF-DETR's table): N has 3.4 M params at 640², 28.3 COCO mask AP; S has 11.8 M params. — [roboflow/rf-detr](https://github.com/roboflow/rf-detr)
- RF-DETR (Roboflow):
  - The `rfdetr` package and "Apache-designated models" are Apache-2.0; RF-DETR-XL/2XL detection is under the "PML 1.0" licence.
  - RF-DETR-Seg-N has 33.6 M params at 312×312, 40.3 mask AP, 3.4 ms on an NVIDIA T4 with TensorRT FP16. All Seg sizes, N through 2XL, are Apache-2.0.
  - The backbone is DINOv2.
  - Source: [roboflow/rf-detr README](https://github.com/roboflow/rf-detr)
- Other Apache/MIT real-time detectors:
  - D-FINE (Apache-2.0; N has 3.8 M params);
  - DEIM (Apache-2.0);
  - RT-DETR (Apache-2.0);
  - MultimediaTechLab/YOLO ("An MIT License of YOLOv9, YOLOv7");
  - YOLOv10 (AGPL-3.0).
  - Sources: [D-FINE](https://github.com/Peterande/D-FINE), [DEIM](https://github.com/Intellindust-AI-Lab/DEIM), [RT-DETR](https://github.com/lyuwenyu/RT-DETR), [MultimediaTechLab/YOLO](https://github.com/MultimediaTechLab/YOLO), [THU-MIG/yolov10](https://github.com/THU-MIG/yolov10)
- Prompt-based segmenters:
  - MobileSAM (Apache-2.0) supports ONNX export, but its CPU demo "takes around 3s" on a Mac i5. — [MobileSAM](https://github.com/ChaoningZhang/MobileSAM)
  - EfficientSAM is Apache-2.0. — [EfficientSAM](https://github.com/yformer/EfficientSAM)
- Lightweight learned edge detectors (a possible drop-in for Canny, Dropbox-style):
  - TEED has "only 58K parameters", MIT. — [xavysp/TEED](https://github.com/xavysp/TEED)
  - PiDiNet has an MIT text but adds "It is just for research purpose, and commercial use should be contacted with authors first" (ambiguous). — [hellozhuo/pidinet LICENSE](https://github.com/hellozhuo/pidinet)

**What OSS scanners actually use**
- MakeACopy: OpenCV 4.13 classic pipeline plus the DocQuadNet ONNX model on an ORT CPU build from source. On F-Droid. — [MakeACopy](https://github.com/egdels/makeacopy)
- OSS Document Scanner (Akylas/ossappscollective, MIT, NativeScript + C++):
  - OpenCV (opencv-mobile 4.13 prebuilt) + Tesseract; no ML detection model is mentioned in the README.
  - Distributed via IzzyOnDroid/GitHub/Obtainium; the F-Droid badge is commented out in the README.
  - Sources: [OSS-DocumentScanner](https://github.com/ossappscollective/OSS-DocumentScanner), [IzzyOnDroid](https://apt.izzysoft.de/packages/com.akylas.documentscanner)
- Proprietary baseline for the `play` flavor: ML Kit Document Scanner.
  - It "requires Google Play services".
  - It provides auto-capture, edge detection, auto-rotation, filters, and shadow/stain/finger removal.
  - Its UI is customizable only in page limit, gallery import and editing mode.
  - Source: [ML Kit Document Scanner](https://developers.google.com/ml-kit/vision/doc-scanner)

### Inferences
**Primary detector**
- Train an in-house corner-heatmap + mask model in the DocQuadNet/DocAligner style: MobileNetV3-small or LCNet backbone, 192–256 px input, 64×64 heatmaps, Apache-2.0 or AGPL weights.
- Reuse MakeACopy's open training recipe. Its Apache-2.0 ONNX weights are an immediate, license-compatible baseline (Apache-2.0 is generally regarded as GPLv3/AGPLv3-compatible).
- Heatmap + mask gives a built-in confidence signal for fallback decisions, as MakeACopy does.

**Meeting ≥ 24 fps**
- At about 54 ms per inference (~18 Hz max) on a Tensor G2-class CPU, running the model on every frame won't reach 24 fps on a Pixel 6a.
- Instead, decouple preview fps from detection rate:
  - run the model at ~10–15 Hz;
  - track the quad between detections with LK optical flow, which KleidiCV accelerates;
  - smooth with a One-Euro filter;
  - lower the input to 192 px or use an LC050-class model (0.4 M params / 1.2 GFLOPs) if more headroom is needed.
- This meets the requirement for the rendered overlay. Whether it meets the PRD's wording ("live detection ≥ 24 fps") should be checked.

**Weights and training data**
- Treat DocAligner's weights as license-unclear until DocsaidLab states a weight license.
- Its FastViT variants depend on Apple's FastViT architecture/pretrained weights, whose license I did not verify (see Gaps).
- **Ultralytics:** AGPL-3.0 is OSI-approved and compatible with an AGPL app, and not a `foss` blocker. It does tie OpenScanner to AGPL permanently (no future relicensing of model-bearing code without an Ultralytics enterprise licence). YOLO-seg masks at 640² are also overkill for a single quad.
- **RF-DETR-Seg-N (33.6 M params):** Apache-2.0 but likely 10–30× too heavy for 24 fps on a mid-range CPU. Not recommended for live use; it may suit an offline "hard case" re-detection at capture time.
- **≥ 95 % detection target:** SmartDoc 2015 is nearly saturated (Jaccard 0.98–0.99) and covers only 5 backgrounds. The eval set needs in-house captures:
  - low-contrast backgrounds (white paper on a white desk);
  - receipts;
  - book spreads;
  - whiteboards with glare;
  - small documents.
  
  These are exactly MakeACopy's reported failure modes.

### Gaps
- DocAligner weight license and training datasets: not stated on the pages fetched.
- On-device latency for DocAligner models: none published.
- License and terms of SmartDoc 2015, MIDV-500/2020 and other corner-annotated datasets for training openly licensed weights: not verified here. MakeACopy says it avoids "third-party datasets whose terms or agreements exclude this use".
- Apple FastViT code/weight license: not checked.
- Whiteboard-specific or book-spread-specific open detection models or datasets: none found.
- No measured latency of YOLO26-seg-n or RF-DETR-Seg-N on Pixel 6a / A55 CPU was found.

---

## 4. Classic fallback detection algorithms and their pitfalls (low contrast, glare, book spreads)

### Takeaway
The proven classic fallback is edge map → line extraction (Hough/LSD) → quad enumeration scored by edge support along the perimeter, with contour/approxPolyDP as a cheap first try. Its known failure is that raw Canny boosts text and weakens the actual paper edges. Production scanners therefore use a learned edge map or a learned model first and keep classic CV as fallback and refinement, for example snapping corners to full-resolution gradients.

### Cited Findings
- Dropbox's pipeline:
  - "Canny… amplified text sections inside documents while making actual document edges appear weak", so they trained an ML edge detector.
  - Hough transform → line intersections ("Intersections with very acute angles are unlikely to be document corners") → enumerate quads → score by summing edge probabilities along the perimeter.
  - It runs at "about 8–10 frames per second" on iOS.
  - It was "60% less likely to be manually corrected by users than those found by Apple's API".
  - Source: [Dropbox Tech blog](https://dropbox.tech/machine-learning/fast-and-accurate-document-detection-for-scanning)
- MakeACopy's fallback is OpenCV contour/Hough. Its eval treats the "fallback rectangle" (full-frame) as a FAIL, and it uses a best-of policy combining shape score and confidence. Reflection fill is used in augmentation because "a constant fill adds a straight high-contrast border that detectors mistake for a document edge". — [MakeACopy EVALUATION.md](https://github.com/egdels/makeacopy/blob/main/training/EVALUATION.md)
- LSD is available again in OpenCV (MIT-licensed NFA code). — [OpenCV LSD docs](https://docs.opencv.org/4.12.0/javadoc/org/opencv/imgproc/LineSegmentDetector.html)
- TEED (58 K params, MIT) is a tiny learned edge detector suited as a "Dropbox-style" learned edge map. — [TEED](https://github.com/xavysp/TEED)

### Inferences
**Recommended classic chain (C++, all KleidiCV-accelerated where possible)**
1. Downscale the Y plane to ~320–480 px long side. Using Y avoids YUV→RGB.
2. Bilateral or median blur, then morphological close to suppress text.
3. Canny with adaptive thresholds (median-based) per frame, or a TEED-style learned edge map.
4. Branch A: `findContours` → `approxPolyDP` → convex quads with area/angle constraints.
5. Branch B: LSD or HoughLinesP → cluster into 4 dominant directions → intersect → quad candidates scored by perimeter edge support (Dropbox method).
6. Pick by score, then sub-pixel corner refinement on the full-res still.

**Pitfalls**
- Low-contrast background (white on white): edges vanish. Mitigate with gradient magnitude in Lab/chroma channels, and by the ML model.
- Glare/specular highlights (whiteboards, glossy paper): create false strong edges and wipe out true edges. Mitigate by:
  - masking saturated regions (V > ~250) before edge detection;
  - scoring quads only on non-saturated perimeter pixels;
  - temporal voting across frames.
- Text and tables inside the page produce more edges than the paper boundary (Dropbox).
- Partial documents or a document touching the frame edge leave no 4th edge. Allow frame-border lines as candidate edges with a penalty.
- GrabCut-like iterative segmentation is too slow for live preview (hundreds of ms+). It is only plausible as a one-shot refinement on the still.

**Book spreads**
- After the quad is found, detect the spine as a dark/high-gradient vertical valley in a column projection profile near the centre of the rectified spread.
- Alternatively, extend the heatmap model with 2 extra spine keypoints (top/bottom). Neither has an open reference implementation found here.

### Gaps
- No open, sourced reference for glare-tolerant whiteboard quad detection or for book-spine split detection was found. These need in-house design and eval data.
- No measured latency for the classic chain on Pixel 6a/A55 was found. It needs benchmarking, though at ~400 px it is typically a few ms (not verified).

---

## 5. Enhancement: shadow removal, illumination normalization, paper whitening, binarization (classic vs ML, mobile speed, licenses)

### Takeaway
For the MVP, classic methods are the realistic choice for live-preview filters under 100 ms:
- background (illumination) estimation by downscaled morphology/median and a divide;
- adaptive or Sauvola/Wolf thresholding.

A commercial scanner (Readdle Scanner Pro) shipped a classical Lambertian illumination model at about 400 ms after GPU and coarse-to-fine work, and limited full shadow removal to B&W mode because color fidelity suffered.

Open ML models exist, but code-only licenses dominate. Weights are distributed via OneDrive or GitHub without separate terms, and the models are research-scale with no mobile latency reported:
- DocRes, GCDRNet and DocShadow are MIT;
- BEDSR-Net has only an unlicensed unofficial implementation.

### Cited Findings
**Classic methods**
- Sauvola/Wolf/NICK/Niblack binarization: `cv::ximgproc::niBlackThreshold` in opencv_contrib (Apache-2.0). — [ximgproc.hpp](https://github.com/opencv/opencv_contrib/blob/4.x/modules/ximgproc/include/opencv2/ximgproc.hpp)
- Readdle Scanner Pro:
  - Chose classical algorithms because they "lacked a high-quality, diverse dataset" and wanted something "transparent, debuggable, and deterministic".
  - Models illumination as a Lambertian reflector.
  - Timing went from ~10 s per full-resolution frame on mobile CPU, to ~5 s after the Metal port, to ~400 ms final, via coarse-to-fine mipmaps starting at 32×32 and skipping converged pixels.
  - Shadow removal altered colors, so full removal is limited to "black-and-white mode only".
  - They plan lightweight DL models for shadow masking with classical fallback.
  - Source: [Readdle blog](https://readdle.com/blog/scanner-pro-shadow)

**ML methods**
- DocRes (CVPR 2024):
  - One generalist model for dewarping, deshadowing, appearance enhancement, deblurring and binarization, using "Dynamic Task-Specific Prompt (DTSPrompt)".
  - Code MIT; weights (`docres.pkl`, `mbd.pkl`) on OneDrive.
  - Sources: [ZZZHANG-jx/DocRes](https://github.com/ZZZHANG-jx/DocRes), [arXiv 2405.04408](https://arxiv.org/abs/2405.04408)
- GCDRNet (IEEE TAI 2023, appearance enhancement): code MIT; weights on OneDrive; the RealDAE dataset has 600 real pairs. — [ZZZHANG-jx/GCDRNet](https://github.com/ZZZHANG-jx/GCDRNet)
- DocShadow / SD7K (ICCV 2023, "Frequency-Aware Shadow Erasing Net"):
  - Code MIT; weights in GitHub Releases.
  - The SD7K dataset is 2K resolution and 9 GB compressed; its license is not stated.
  - There is an MIT ONNX/TensorRT port.
  - Sources: [CXH-Research/DocShadow-SD7K](https://github.com/CXH-Research/DocShadow-SD7K), [fabio-sim/DocShadow-ONNX-TensorRT](https://github.com/fabio-sim/DocShadow-ONNX-TensorRT)
- BEDSR-Net (CVPR 2020): the only implementation found is unofficial, with no license (GitHub reports none). — [IsHYuhi/BEDSR-Net](https://github.com/IsHYuhi/BEDSR-Net_A_Deep_Shadow_Removal_Network_from_a_Single_Document_Image)
- LP-IOANet (Samsung, ICASSP 2023): a lightweight Laplacian-pyramid shadow-removal net that is "running real-time in four times the resolution on a mobile device", with a 35% relative MAE improvement. The device, fps and code availability are not stated on the abstract page. — [arXiv 2303.12862](https://arxiv.org/abs/2303.12862)
- ShaDocFormer is a hybrid of threshold detector and transformer refiner, motivated by mobile capture. — [arXiv 2309.06670](https://arxiv.org/html/2309.06670v4)
- ML Kit Document Scanner (Play services only) offers shadow, stain and finger removal. This is the proprietary feature bar. — [ML Kit doc scanner](https://developers.google.com/ml-kit/vision/doc-scanner)

### Inferences
**Recommended classic filter set (MVP)**
1. **Illumination normalization / paper whitening ("Auto", "Magic Color"):**
   - Downscale to 1/8, then dilate (7–15 px) and median blur to get the background estimate B.
   - Upsample B, compute out = I / B × 255 per channel or on L in Lab, then apply gamma/contrast.
   - It is separable, needs only KleidiCV-accelerated ops (resize, dilate, median, divide), and is GPU-shader friendly (two passes).
   - Applied on L only (Lab), it preserves color better and addresses Readdle's color-shift problem.
2. **B&W / receipt:** Sauvola or Wolf on the normalized L, using integral images for O(1) per pixel. Receipts need smaller windows and stronger k.
3. **Whiteboard:** background normalization plus saturation boost of marker colors, with glare clipping. Glare regions can't be recovered and should be flattened to white.
4. **Grayscale:** trivial.

**Latency strategy**
- Previews run on a downscaled (~1–2 MP) image on the GPU (see §7). Full-resolution export runs on CPU/NEON in the C++ engine and is not latency-critical.
- This meets the < 100 ms filter-switch requirement without ML.

**ML shadow removal (post-MVP)**
- DocShadow (MIT, ONNX port exists) is the most deployable candidate but is a 2K high-res model, not validated on mobile.
- LP-IOANet's design (process low-res, Laplacian upsample) is the right blueprint for a custom mobile model trained on SD7K/RealDAE, subject to those datasets' licenses.
- For `foss`, the weights' license must be explicit. "MIT repo + OneDrive weights" should be confirmed with authors, or the models retrained.

### Gaps
- No measured mobile latency for DocRes, GCDRNet or DocShadow was found.
- Licenses of the SD7K, RealDAE, Kligler and Jung datasets: not stated in the sources.
- LP-IOANet code/weights: no public repo found (the guessed `Samsung/LP-IOANet` does not exist).
- No open model for "finger removal" or "stain removal" specifically was found (see §6 for inpainting).

---

## 6. Dewarping (UVDoc, DocTr++, DewarpNet, PaperEdge, DocRes) and finger removal — mobile feasibility and licenses (post-MVP)

### Takeaway
UVDoc is the only mobile-plausible open dewarping model:
- about 8 M params, 488×712 input, a 45×31 grid output;
- MIT code; CC BY 4.0 / MIT dataset;
- Apache-2.0 Paddle weights, 30.3 MB, measured at about 870 ms on a Xeon CPU.

DocTr / DocTr++ are under a custom non-commercial "All Rights Reserved" license, which blocks them for both flavors. DewarpNet (86.9 M params) and PaperEdge (36.6 M, 2×140 MB) are MIT but too heavy. The grid-sampling output of UVDoc maps cleanly onto ORT/ncnn plus an OpenCV `remap`, so it doesn't force a different runtime.

### Cited Findings
**UVDoc**
- SIGGRAPH Asia 2023. 8 M parameters, compared with:
  - DewarpNet 86.9 M
  - DocTr 26.9 M
  - PaperEdge 36.6 M
  - DocGeoNet 24.8 M
  - DDCP 13.3 M
- Input 488×712; predicts a 45×31 grid that is bilinearly upsampled; dataset/code "License: CC BY 4.0".
- Source: [UVDoc paper (arXiv HTML)](https://arxiv.org/html/2302.02887)
- The UVDoc code repo is MIT, with the pretrained `model/best_model.pkl` in-repo. The dataset-creation repo is MIT. — [tanguymagne/UVDoc](https://github.com/tanguymagne/UVDoc), [UVDoc-Dataset](https://github.com/tanguymagne/UVDoc-Dataset)
- PaddleX's UVDoc: 30.3 MB, CER 0.179, 19.05 ms on an NVIDIA T4, 869.82 ms on an Intel Xeon Gold 6271C CPU. The HF model card license is apache-2.0 (Paddle inference format). — [PaddleX text image unwarping](https://paddlepaddle.github.io/PaddleX/latest/en/module_usage/tutorials/ocr_modules/text_image_unwarping.html), [HF PaddlePaddle/UVDoc](https://huggingface.co/PaddlePaddle/UVDoc)

**DocTr / DocTr++ (Hao Feng)**
- LICENSE: "Copyright © Hao Feng 2024. All Rights Reserved", defining "Non-Commercial Use" and "Commercial Use" terms (custom, non-OSI). — [DocTr-Plus LICENSE](https://github.com/fh2019ustc/DocTr-Plus), [DocTr LICENSE](https://github.com/fh2019ustc/DocTr)

**DewarpNet and PaperEdge**
- DewarpNet is MIT. The Doc3D dataset repo is MIT, and its README mentions Creative Commons-licensed magazine sources. — [DewarpNet](https://github.com/cvlab-stonybrook/DewarpNet), [doc3D-dataset](https://github.com/cvlab-stonybrook/doc3D-dataset)
- PaperEdge (SIGGRAPH 2022) is MIT, with pretrained Enet and Tnet at "139.7MB each". — [PaperEdge](https://github.com/cvlab-stonybrook/PaperEdge)

**DocRes**
- Also does dewarping, with MIT code and OneDrive weights. — [DocRes](https://github.com/ZZZHANG-jx/DocRes)

**Inpainting candidates for finger removal**
- MI-GAN (ICCV 2023, Picsart, MIT) is "A Simple Baseline for Image Inpainting on Mobile Devices". — [MI-GAN](https://github.com/Picsart-AI-Research/MI-GAN)
- LaMa is Apache-2.0. — [advimman/lama](https://github.com/advimman/lama)

### Inferences
**Dewarping**
- Use UVDoc as a capture-time (not live) step, either:
  - converting the original PyTorch MIT weights to ONNX; or
  - converting Paddle's Apache-2.0 weights via paddle2onnx.
- With 870 ms on a Xeon CPU, expect roughly 1–3 s on a Pixel 6a CPU (inference, unmeasured). That is acceptable post-capture, and it can be faster with INT8 or FP16 on a GPU in `play`.
- Its output is a coarse grid, so the expensive part (full-resolution `remap`) runs in OpenCV with KleidiCV's Remap.
- No new runtime is needed: ORT (or ncnn) suffices, which supports picking ORT now.

**Finger removal**
- Pipeline: a small hand/finger segmentation model (none sourced) → mask dilation → MI-GAN inpainting.
- MI-GAN is MIT and mobile-targeted, which makes it the natural candidate. LaMa (Apache-2.0) is too heavy for mobile in practice (unverified).

### Gaps
- No measured on-phone latency for UVDoc, DewarpNet or PaperEdge was found.
- UVDoc's in-repo `.pkl` weights are presumably covered by the repo's MIT license, but this isn't stated explicitly.
- No open hand/finger segmentation model for documents was researched.

---

## 7. GPU acceleration for live filter previews: AGSL RuntimeShader, OpenGL ES 3, Vulkan, RenderEffect, Halide; fallback on API 26–32

### Takeaway
AGSL `RuntimeShader` (Android 13 / API 33+) is the simplest way to apply per-pixel filter previews directly in Compose. `RenderEffect` exists from API 31, but `createRuntimeShaderEffect` only from API 33.

For API 26–32 a GL path is needed: an OpenGL ES 3.x fragment shader on a `GLSurfaceView`/`TextureView`, or offscreen into a bitmap. The same GLSL math can be shared with the AGSL version.

Multi-pass filters such as background estimation and Sauvola need either several shader passes or a precomputed low-res background texture computed on CPU (KleidiCV), which is tiny at 1/8 scale.

Halide (MIT, v21.0.0) can generate fused NEON/Vulkan/OpenCL kernels for export-time full-res filters, but adds build complexity.

### Cited Findings
- "AGSL is used by Android 13 and above to define the behavior of programmable `RuntimeShader` objects"; it "shares much of its syntax with GLSL fragment shaders". — [AGSL overview](https://developer.android.com/develop/ui/views/graphics/agsl)
- AGSL is applied via `Paint.shader`, Compose `ShaderBrush`, or `View.setRenderEffect(RenderEffect.createRuntimeShaderEffect(...))`. `RenderEffect` is "more expensive than drawing a custom View". — [Using AGSL](https://developer.android.com/develop/ui/views/graphics/agsl/using-agsl)
- `RenderEffect` was added in API 31; `createRuntimeShaderEffect` in API 33. — [RenderEffect reference](https://developer.android.com/reference/android/graphics/RenderEffect)
- Vulkan support:
  - Devices launching with Android 13+ must support Vulkan 1.3, and Android 16+ Vulkan 1.4. The page's wording for Android 10-era launches is Vulkan 1.1.
  - Vulkan-capable hardware requires OpenGL ES 3.1+ support.
  - Source: [AOSP Implement Vulkan](https://source.android.com/docs/core/graphics/implement-vulkan)
- opencv-mobile disables OpenCL because "opencl on android is slow". It recommends OpenGL ES/Vulkan for real GPU acceleration. — [opencv-mobile README](https://github.com/nihui/opencv-mobile)
- Halide:
  - Latest GitHub release is v21.0.0 (2025-09-16); previous is v19.0.0 (2024-12-17).
  - Targets include ARM, Hexagon, Android, and GPU compute via OpenCL, Vulkan, Metal, CUDA and D3D12.
  - MIT-style license.
  - Sources: [Halide releases](https://github.com/halide/Halide/releases), [Halide README](https://github.com/halide/Halide)
- The ncnn Vulkan benchmark on the Pixel 4a 5G (Adreno 620) shows GPU compute slower than 4-thread CPU for small nets (see §2). This is a caution on Vulkan compute overhead for small workloads on mid-range GPUs. — [ncnn benchmark](https://github.com/Tencent/ncnn/blob/master/benchmark/README.md)
- Readdle got shadow removal from ~10 s to ~400 ms via GPU (Metal) and coarse-to-fine scheduling. — [Readdle blog](https://readdle.com/blog/scanner-pro-shadow)

### Inferences
**Recommended preview architecture**
1. Decode or keep the captured page at preview resolution (~1600 px long side). On CPU (KleidiCV), compute the low-res background estimate B (1/8 scale, ~2–5 ms est.) and the Sauvola mean/std maps if B&W.
2. Upload the full preview and B as textures or child shaders.
3. API 33+: an AGSL `RuntimeShader` per filter (divide-by-background, curves, saturation, threshold), drawn via `ShaderBrush` in Compose. Filter switches then become uniform/shader swaps, well under 100 ms.
4. API 26–32: the same math in GLSL ES 3.0 on an offscreen EGL context (or `GLSurfaceView`). Render to texture, then display (or read back to a `Bitmap` for Compose). AndroidX graphics-core / `GLFrontBufferedRenderer`-type helpers exist, but were not verified here.
5. Export: the C++ engine at full resolution with the same algorithm on NEON (KleidiCV ops). Optionally use Halide-generated fused kernels if profiling shows memory-bound multi-pass costs.

**Shared shader source**
- AGSL and GLSL ES share most syntax. Keep the filter math in a common snippet and generate both variants, so CPU, GL and AGSL output can be pixel-diff-tested against each other.

**Vulkan**
- A Vulkan compute path isn't justified for the MVP. It brings heavy boilerplate, and Compose integration still needs a surface.
- It is only worth considering if a GPU ML runtime (ncnn Vulkan / ExecuTorch Vulkan) is adopted later.

**Halide**
- Value is highest for fused full-res export filters and possible Hexagon/HVX offload. Cost: an LLVM-based AOT generator in the build, which F-Droid can build from source but adds CI time.
- Defer it until profiling shows a need.

### Gaps
- No measured AGSL vs GLES latency for document-filter shaders on Pixel 6a / A55 was found.
- No source verified for OpenGL ES 3.x availability by API level or device share at minSdk 26. Widely true, but not sourced here.
- Halide: I didn't verify whether a release newer than v21.0.0 exists outside GitHub Releases.

---

## 8. Text-orientation detection (0/90/180/270)

### Takeaway
The best ready-made open model is PaddleOCR/PaddleX `PP-LCNet_x1_0_doc_ori`:
- 4 classes, 99.06 % top-1, 7 MB, 3.24 ms on a Xeon CPU;
- Apache-2.0 on Hugging Face, Paddle format, needs paddle2onnx.

A companion `PP-LCNet_x1_0_textline_ori` exists for line-level 0/180. Classic heuristics can resolve 0/90 vs 180/270 axes, but 180° flips need a learned or OCR-confidence signal.

### Cited Findings
- `PP-LCNet_x1_0_doc_ori`: "a document image classification model based on PP-LCNet_x1_0, with four categories: 0°, 90°, 180°, 270°". Top-1 99.06 %; GPU 2.62 ms (T4); CPU 3.24 ms (Xeon Gold 6271C); model size 7 MB. — [PaddleX doc orientation docs](https://paddlepaddle.github.io/PaddleX/latest/en/module_usage/tutorials/ocr_modules/doc_img_orientation_classification.html)
- Hugging Face model cards `PaddlePaddle/PP-LCNet_x1_0_doc_ori` and `PaddlePaddle/PP-LCNet_x1_0_textline_ori` carry `license: apache-2.0`. The files are Paddle inference format (`inference.json`, `inference.pdiparams`). — [HF doc_ori](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori), [HF textline_ori](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_textline_ori)
- PaddleOCR and PaddleX repos are Apache-2.0. — [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR), [PaddleX](https://github.com/PaddlePaddle/PaddleX)
- MakeACopy ships PaddleOCR PP-OCRv5 mobile (det + 8× rec) exported to ORT format and running on its from-source ORT, on F-Droid. This is precedent for converting Paddle models to ORT in a FOSS Android app. — [MakeACopy README](https://github.com/egdels/makeacopy)
- Tesseract (Apache-2.0) is an alternative OCR engine. — [tesseract-ocr/tesseract](https://github.com/tesseract-ocr/tesseract)

### Inferences
**Recommended approach**
- Convert `PP-LCNet_x1_0_doc_ori` to ONNX/ORT (paddle2onnx) and run it in the same ORT build.
- The 7 MB model at 224 px input is ~1 % of the detector budget per page and only runs once per capture.
- Fine-tune on in-house data (receipts, whiteboards) if needed. The weights are Apache-2.0, so derived weights can be open.

**Classic fallback**
- Text-line direction via morphological gradient + projection-profile variance at 0°/90° picks the axis.
- For 180°, use ascender/descender asymmetry, or run OCR at 0° and 180° and compare mean confidence. This is the robust, language-agnostic choice if OCR (PP-OCRv5 or Tesseract) is already bundled.

**Deskew (small-angle)**
- Classic is sufficient: Hough/LSD dominant text-line angle or minAreaRect on the text mask, after perspective correction.

### Gaps
- No on-device latency for PP-LCNet_x1_0_doc_ori on ARM was found. It is expected to be a few ms (inference).
- Tesseract OSD accuracy and latency on mobile were not researched in this session.
- The doc_ori training data composition and license were not found.

---

## 9. Synthesis — recommended stack and `foss`-flavor blocker list

### Takeaway
A single, fully FOSS stack meets the MVP:
- OpenCV (from source, slim, KleidiCV) for geometry, the classic fallback and the export filters;
- ONNX Runtime (from source, reduced-ops/minimal, CPU EP) for the corner-heatmap detector, orientation classifier and later UVDoc;
- AGSL (API 33+) or GLES 3 (API 26–32) shaders for live filter previews.

Proprietary accelerators (LiteRT GPU accelerator, all NPUs, QNN) offer little for these small models on the reference devices and are `foss` blockers. If used at all, keep them `play`-only.

### Cited Findings
- MakeACopy already ships this architecture on F-Droid: OpenCV and ORT built from source, Apache-2.0 ONNX corner model, CPU EP, classic fallback. — [MakeACopy](https://github.com/egdels/makeacopy), [F-Droid listing](https://f-droid.org/packages/de.schliweb.makeacopy)
- On a Pixel 7a, CPU EP beats NNAPI 54 ms vs 620 ms, and XNNPACK gave no gain. — [MakeACopy training/README](https://github.com/egdels/makeacopy/blob/main/training/README.md)
- The LiteRT 2.x GPU Accelerator is not open source and is bundled in the Maven AAR. — [LiteRT GPU docs](https://developers.google.com/edge/litert/next/gpu)
- LiteRT NPU vendor libraries are delivered via Play Feature Delivery and need API 31+. — [LiteRT NPU docs](https://developers.google.com/edge/litert/next/npu)
- The ORT QNN package depends on `com.qualcomm.qti:qnn-runtime`. — [onnxruntime-android-qnn POM](https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android-qnn/1.29.0/onnxruntime-android-qnn-1.29.0.pom)
- F-Droid wants from-source builds; Maven prebuilts carry no OSS guarantee. — [F-Droid forum](https://forum.f-droid.org/t/policy-clarification-can-applications-integrate-pre-compiled-aar-libraries/33624)

### Inferences
**`foss` blockers (flag list)**

| # | Component | Blocker |
|---|---|---|
| 1 | Official LiteRT 2.x AAR | Closed `libLiteRtClGlAccelerator.so` GPU accelerator. Use the from-source legacy Interpreter/XNNPACK build, or don't use LiteRT. |
| 2 | Any NPU path | Qualcomm QNN/QAIRT (incl. `onnxruntime-android-qnn` → `qnn-runtime`), MediaTek NeuroPilot, Google Tensor SDK, Samsung LiteCore: all proprietary vendor binaries, Play-delivered for LiteRT. |
| 3 | ML Kit Document Scanner | Google Play services, proprietary. |
| 4 | DocTr / DocTr++ | Custom non-commercial license (also a problem for `play`). |
| 5 | BEDSR-Net (unofficial impl.) | No license. |
| 6 | PiDiNet | MIT text plus "research purpose only… contact authors" clause. Ambiguous; avoid. |
| 7 | RF-DETR XL/2XL detection | PML 1.0. Seg models are Apache-2.0 and fine. |
| 8 | Models whose weights have no explicit license | DocAligner weights; DocRes/GCDRNet OneDrive weights; DocShadow weights (MIT repo). Confirm with authors, or retrain on clearly licensed data. |
| 9 | Prebuilt binaries from Maven/GitHub | OpenCV AAR, opencv-mobile zip, ORT AAR, ncnn zip. Not blockers by license, but F-Droid prefers building them in its pipeline. Plan CMake submodule builds. |
| 10 | ORT telemetry (≥ 1.29) | Ensure it isn't compiled in, to avoid an F-Droid tracking anti-feature. |

**Not blockers**
- Ultralytics YOLO is AGPL-3.0: compatible and OSI-approved, but it binds OpenScanner to AGPL permanently.
- MakeACopy DocQuadNet weights: Apache-2.0.
- PaddleOCR/PaddleX doc_ori and UVDoc weights: Apache-2.0.
- UVDoc original: MIT code, CC BY 4.0 data.
- MI-GAN: MIT. LaMa: Apache-2.0.
- ncnn: BSD-3. MNN: Apache-2.0. ExecuTorch: BSD.
- KleidiCV: Apache-2.0. Halide: MIT.

**`play` flavor**
- The same stack is recommended. Optional additions:
  - LiteRT official GPU accelerator, only if a future heavier model (e.g., DocShadow or UVDoc at higher res) benefits;
  - NPU AOT for Tensor G5+/Snapdragon. Neither helps the reference devices (Tensor G1 unsupported).
- Keeping detection identical across flavors simplifies QA and keeps the ≥ 95 % metric comparable.

**Effect of post-MVP models on runtime choice**
- UVDoc (8 M params, grid output), DocShadow (ONNX port) and MI-GAN are all ONNX-exportable CNNs, so ORT remains adequate. Nothing in the post-MVP list requires LiteRT or ExecuTorch.

### Gaps
- End-to-end measured fps of a MobileNetV3-small heatmap detector plus LK tracking on the Pixel 6a (Tensor G1) and Galaxy A55 (Exynos 1480): needs an in-house benchmark. The closest public number is MakeACopy's ~54 ms on Pixel 7a (Tensor G2).
- F-Droid's position on bundled ML weights trained on non-redistributable datasets is unclear: no written policy found. MakeACopy's acceptance is a precedent, not a rule.
