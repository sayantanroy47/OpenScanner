# Camera Capture Stack for OpenScanner (Android, as of 2026-10-06)

Scope: the capture layer (camera library, frame-analysis path, start-up, lens selection, barcode, ML Kit Document Scanner, camera accessibility) for a Kotlin + Jetpack Compose scanner with `foss` (no Google Play Services) and `play` flavors, minSdk 26, Pixel 6a / Galaxy A55 class reference devices.

Version facts were checked against Google Maven and Maven Central metadata on 2026-10-06, not only against docs pages. Where a page summary disagreed with the registry, the registry wins. Example: one fetched summary dated zxing-cpp 3.1.x to 2024, but the GitHub API shows 2026.

---

## 1. CameraX latest versions, and which features matter for a scanner

### Takeaway
**CameraX 1.6.2** is the latest stable release (August 26, 2026). The newest preview is **1.7.0-alpha03** (August 12, 2026). No beta or RC exists. In 1.6.0, CameraX moved onto CameraPipe, the camera stack the Pixel camera uses. The `camera-compose` composable `CameraXViewfinder` has been stable since 1.5.0, but gestures and a public `FocusState` exist only in the 1.7 alphas. The scanner-relevant base is the Preview + ImageAnalysis (YUV) + ImageCapture combination. The hardware guarantees it at every level when analysis is at or below PREVIEW size. Use KEEP_ONLY_LATEST. The zero-copy `OUTPUT_IMAGE_FORMAT_PRIVATE` + `HardwareBuffer` analysis path is alpha-only.

### Cited Findings

**Versions and dates**
- Latest per the release page: stable **1.6.2 (Aug 26, 2026)**, alpha **1.7.0-alpha03 (Aug 12, 2026)**, no RC or beta. The page says "This library was last updated on: August 26, 2026". — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Google Maven `camera-core` versions, in order: 1.5.0, 1.5.1, 1.5.2, 1.5.3, 1.6.0-alpha01, -alpha02, -beta01, -beta02, -rc01, 1.6.0, 1.6.1, 1.6.2, 1.7.0-alpha01, -alpha02, -alpha03. Nothing newer than 1.7.0-alpha03 had been published as of 2026-10-06. — [Google Maven metadata, camera-core](https://dl.google.com/android/maven2/androidx/camera/camera-core/maven-metadata.xml)
- Release dates:
  - 1.5.0: Sep 10, 2025
  - 1.5.1: Oct 8, 2025
  - 1.5.2: Dec 4, 2025
  - 1.5.3: Jan 28, 2026
  - 1.6.0-alpha01: Oct 22, 2025
  - 1.6.0: Mar 25, 2026
  - 1.6.1: May 6, 2026
  - 1.7.0-alpha01: Mar 11, 2026
  - 1.7.0-alpha02: Jul 1, 2026

  — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- 1.6.1 fixed only a compile error ("Cannot access class ListenableFuture"). 1.6.2 fixed only a compile crash on newer JDKs (JSpecify annotations). — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- In 1.5.0-rc01 (Aug 13, 2025), CameraX moved its default minSdk from API 21 to API 23. The `camera-core-1.6.2.aar` and `camera-compose-1.6.2.aar` manifests both declare `minSdkVersion="23"` (checked directly), so OpenScanner's minSdk 26 is fine. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera); [camera-core 1.6.2 AAR](https://dl.google.com/android/maven2/androidx/camera/camera-core/1.6.2/camera-core-1.6.2.aar)
- 1.7.0-alpha01 raised Compose compileSdk to API 37, which required AGP 9.2.0. 1.7.0-alpha02 removed the compileSdk 37 requirement. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)

**1.6.0 headline changes**
- "CameraX now uses CameraPipe — the same modern, high-performance stack powering the Pixel camera." 1.6.0-alpha01 calls it "a collaboration between the CameraX and Pixel Camera teams". — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- `SessionConfig` and `HighSpeedVideoSessionConfig` are now stable, with a new `ExtensionSessionConfig`. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- The Feature Group API now accepts `CameraEffect` and `ImageAnalysis`, and adds `isSessionConfigSupported()`. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Device fixes in the 1.6 line include:
  - problematic YUV output sizes excluded on Samsung Z Fold 4
  - image capture with torch failing on Samsung A53 when VideoCapture is bound
  - flash under-exposure on ultra-wide cameras
  - JPEG 0xFF-padding parse failures, fixed through ExifInterface 1.4.2

  — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- I found no quantified start-up or latency figures for the CameraPipe migration in the release notes. They only describe it qualitatively ("streamlines architectural efficiency"). — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)

**camera-compose / CameraXViewfinder maturity**
- `camera-compose` first shipped as 1.5.0-alpha01 on Sep 4, 2024, with a new `CameraXViewfinder` composable "which acts as an idiomatic composable that adapts CameraX SurfaceRequests". Maven shows stable 1.5.0, 1.5.1–1.5.3 and 1.6.0–1.6.2. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera); [Google Maven metadata, camera-compose](https://dl.google.com/android/maven2/androidx/camera/camera-compose/maven-metadata.xml)
- The 1.5.x fixes include:
  - "Improved CameraXViewfinder stability on older API levels and devices with SurfaceView issues by defaulting to TextureView in such scenarios" (b/437496463)
  - works with Compose `Pager`
  - handles surface replacement when an EXTERNAL viewfinder on API ≤28 moves off screen
  - fixes stretched EXTERNAL viewfinders on Android 10/11

  — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- **1.7.0-alpha02** (alpha only) adds:
  - "built-in gestures for pinch-to-zoom and tap-to-focus"
  - screen flash and stream state
  - a public `FocusState`
  - a fix for transformation issues in EMBEDDED mode when CameraX enables its OpenGL pipeline (b/487826941)

  — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- `camera-compose` 1.6.2 depends on `androidx.camera.viewfinder:viewfinder-compose:1.6.2`, `viewfinder-core:1.6.2` and `androidx.compose.ui:ui:1.7.8` (from the POM). — [camera-compose 1.6.2 POM](https://dl.google.com/android/maven2/androidx/camera/camera-compose/1.6.2/camera-compose-1.6.2.pom)
- Two current open-source scanners on CameraX 1.6.1 both still use `camera-view` (PreviewView) rather than `camera-compose`. FairScan uses `camera-core/camera2/lifecycle/view`, and MakeACopy uses the same four artifacts. — [FairScan libs.versions.toml](https://github.com/pynicolas/FairScan/blob/HEAD/gradle/libs.versions.toml); [MakeACopy libs.versions.toml](https://github.com/egdels/makeacopy/blob/HEAD/gradle/libs.versions.toml)
- A secondary source, a search summary of the camera-viewfinder release notes that I did not verify directly, says `ViewfinderSurfaceSession` is kept alive across configuration changes on API 29+ to reduce dropped frames. It also says the default ImplementationMode prefers SurfaceView (EXTERNAL) and falls back to TextureView (EMBEDDED). — [camera-viewfinder release notes](https://developer.android.com/jetpack/androidx/releases/camera-viewfinder)

**ImageAnalysis: throughput, backpressure, formats**
- **Default backpressure is `STRATEGY_KEEP_ONLY_LATEST`.** It works "similar to a queue with a depth of one", and `setImageQueueDepth()` has no effect in this mode. — [CameraX Image analysis guide](https://developer.android.com/media/camera/camerax/analyze)
- With `STRATEGY_BLOCK_PRODUCER`, "the blocking occurs across the entire camera device scope: if the camera device has multiple bound use cases, those use cases will all be blocked". — [CameraX Image analysis guide](https://developer.android.com/media/camera/camerax/analyze)
- Guidance: "Analyze a given frame as quickly as possible, preferably within the given frame rate time limit (for example, less than 32ms for 30 fps case)". — [CameraX Image analysis guide](https://developer.android.com/media/camera/camerax/analyze)
- Output formats:
  - `YUV_420_888` is the default.
  - With `RGBA_8888`, "CameraX internally converts images from YUV to RGBA" into plane 0.
  - `OUTPUT_IMAGE_FORMAT_NV21` was added in **1.5.0**.

  — [CameraX Image analysis guide](https://developer.android.com/media/camera/camerax/analyze); [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- `ImageAnalysis.OUTPUT_IMAGE_FORMAT_PRIVATE` became public, and `ImageProxy.getHardwareBuffer()` was added "for GPU-based analysis", in **1.7.0-alpha02 (alpha only)**. `getHardwareBuffer()` otherwise needs API 28+ and an Image that provides a HardwareBuffer. Each call returns a new HardwareBuffer, which the app must close. `toBitmap()` does not support PRIVATE. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera); [ImageProxy reference](https://developer.android.com/reference/androidx/camera/core/ImageProxy)
- **Measured cost of in-pipeline rotation:** `setOutputImageRotationEnabled(true)` "will add more processing overhead to every image analysis frame. The average processing time is about 10-15ms for 640x480 image on a mid-range device." It cannot be enabled with the PRIVATE format. — [ImageAnalysis.Builder reference](https://developer.android.com/reference/androidx/camera/core/ImageAnalysis.Builder)
- `setTargetResolution` and `setTargetAspectRatio` were deprecated in 1.3.0 in favor of `ResolutionSelector`. — [ImageAnalysis.Builder reference](https://developer.android.com/reference/androidx/camera/core/ImageAnalysis.Builder)
- 1.7.0-alpha03 changes `ImagePlane.buffer` to a non-nullable `ByteBuffer` and adds Kotlin DSL builders (`imageAnalysis { }` and others). — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)

**Concurrency limits (Preview + ImageAnalysis + ImageCapture)**
- CameraX "allows simultaneous use of one instance each of Preview, VideoCapture, ImageAnalysis, and ImageCapture". With extensions enabled, "only the ImageCapture and Preview combination is guaranteed", and adding ImageAnalysis may not be possible. On FULL-or-lower devices, Preview + VideoCapture + (ImageCapture or ImageAnalysis) forces stream sharing, a duplicated PRIV stream with "slightly higher latency and reduced battery life". — [CameraX architecture](https://developer.android.com/media/camera/camerax/architecture)
- The Camera2 guaranteed tables cover even **LEGACY** devices for "PRIV PREVIEW + YUV PREVIEW + JPEG MAXIMUM — Still capture plus in-app processing". "PREVIEW refers to the best size match to the device's screen resolution, or to 1080p (1920x1080), whichever is smaller", and MAXIMUM is the maximum output size. FULL devices add "YUV 640x480 + PRIV PREVIEW + YUV MAXIMUM". — [CameraDevice reference (createCaptureSession tables)](https://developer.android.com/reference/android/hardware/camera2/CameraDevice)
- Grouping Preview, ImageAnalysis and ImageCapture in a `UseCaseGroup` with a `ViewPort` means "CameraX guarantees that the crop rects of all the use cases in the group point to the same area in the camera sensor". Scanners need this to map a quad from the analysis frame to the full-res capture. — [CameraX configuration](https://developer.android.com/media/camera/camerax/configuration)

**ZSL and capture modes**
- ZSL has been available since CameraX 1.2 and "is an experimental feature".
  - It uses "a ring buffer that stores the three most recent capture frames".
  - It needs API 23+ and PRIVATE reprocessing. Check support with `isZslSupported()`.
  - It is "only available for Image capture"; it can't be used with video capture or camera extensions. It "does not work when flash is ON or in AUTO mode".
  - Unsupported devices fall back to `CAPTURE_MODE_MINIMIZE_LATENCY`.

  — [CameraX ZSL guide](https://developer.android.com/media/camera/camerax/take-photo/zsl)
- `ZslDisablerQuirk` forces ZSL off because of "color or zoom freezing issue for reprocessing" on Samsung Fold4, Samsung S6/S22/A05 series, Xiaomi Mi 8, Redmi Note 11, Redmi Note 12, Motorola Razr+ 2024 and Honor 90. — [AndroidX source, ZslDisablerQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/ZslDisablerQuirk.kt)
- 1.7.0-alpha03 fixed "HAL crashes when using Zero-Shutter Lag (ZSL) while zooming across physical camera boundaries on multi-camera devices" (b/527782712). — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- On Pixel, `ImageCapturePixelHDRPlusQuirk` ties HDR+ to the ZSL flag: in `CAPTURE_MODE_MINIMIZE_LATENCY`, HDR+ is turned off. — [AndroidX source, ImageCapturePixelHDRPlusQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/ImageCapturePixelHDRPlusQuirk.kt)
- Capture modes are MINIMIZE_LATENCY (the default), MAXIMIZE_QUALITY and ZERO_SHUTTER_LAG. The docs give no latency numbers. — [CameraX capture options](https://developer.android.com/media/camera/camerax/take-photo/options)
- In-memory capture with `takePicture(Executor, OnImageCapturedCallback)` "is useful for real-time image processing". — [CameraX take photo](https://developer.android.com/media/camera/camerax/take-photo)

**Other 1.5 features (Feature Groups, Ultra HDR, low-light boost, torch, DNG)**
- 1.5.0 added:
  - Feature Groups (HDR, UltraHDR, 60 FPS, Preview Stabilization) through `setPreferredFeatureGroup` / `setRequiredFeatureGroup` and `isFeatureGroupSupported`
  - `CameraControl.setTorchStrengthLevel()`
  - DNG and JPEG+DNG capture
  - `takePicture()` with multiple `OutputFileOptions`
  - UltraHDR in Extensions

  — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- **Low-Light Boost (Android 15+)** uses `CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY`, with `CameraInfo#isLowLightBoostSupported()`, `getLowLightBoostState()` and `CameraControl#enableLowLightBoostAsync()`. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- `LowLightBoostStreamUseCaseQuirk`: on Samsung devices that support Low Light Boost, a single Preview stream configured as PREVIEW_VIDEO_STILL is treated as RECORD, and the HAL rejects the low-light AE mode. CameraX works around this. — [AndroidX source, LowLightBoostStreamUseCaseQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/LowLightBoostStreamUseCaseQuirk.kt)
- 1.7.0-alpha02 adds a Night Mode Indicator API, and `FocusMeteringAction.setLockingMode()` for AE/AWB locking. It also lets apps update 3A regions "without locking focus, enabling the camera to remain in continuous autofocus mode". — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)

**CameraEffect / OverlayEffect**
- `camera-effects` ships OpenGL implementations of `CameraEffect`. "OverlayEffect: for drawing overlays with Android's Canvas API" onto camera outputs (Preview, VideoCapture and/or ImageCapture), for example to "highlight detected objects". — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Known bug fixed only in 1.7.0-alpha03: binding multiple Preview use cases with an OverlayEffect caused a Preview stream delivery failure. An older fix made high resolutions selectable when a CameraEffect is enabled (e.g., 4000x3000 on Samsung A32 5G). — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)

**Camera2Interop**
- Current stable surface: `Camera2Interop.Extender`, `Camera2CameraControl`, `Camera2CameraInfo` and `UseCaseCamera2Interop`. These set per-stream physical camera ID, stream use case, mirror mode, timestamp base, dynamic range and surface group. Interop options "override" CameraX internals and "may result in unexpected behavior". — [Camera2Interop reference](https://developer.android.com/reference/kotlin/androidx/camera/camera2/interop/Camera2Interop); [UseCaseCamera2Interop reference](https://developer.android.com/reference/kotlin/androidx/camera/camera2/interop/UseCaseCamera2Interop)
- 1.7.0-alpha03 **deprecates** `Camera2Interop.Extender`, `Camera2CameraControl`, `Camera2CameraInfo` and `CaptureRequestOptions`. The replacements are `camera2Interop { }` DSL blocks, `CameraInfo.cameraId`, `CameraInfo.cameraCharacteristics` and `String.toCameraSelector()`. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Historic caveat: "Not all Camera2 capture request options work when using the Camera2 interop. If the requested option is not supported, the session fails to start". — [CameraX release notes (1.0.0-alpha08)](https://developer.android.com/jetpack/androidx/releases/camera)

**Play Services dependencies to avoid in `foss`**
- `camera-mlkit-vision` 1.6.2 depends on `com.google.android.gms:play-services-basement:18.10.0`, `play-services-tasks:18.2.1` and `com.google.mlkit:vision-interfaces:16.0.0`, all proprietary Google artifacts. — [camera-mlkit-vision 1.6.2 POM](https://dl.google.com/android/maven2/androidx/camera/camera-mlkit-vision/1.6.2/camera-mlkit-vision-1.6.2.pom)
- `camera-feature-combination-query-play-services` (alpha 1.5.0-alpha06) is described as offering "additional data provided by Google Play Service". — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- The core `camera-camera2` 1.6.2 POM's runtime dependencies are Dagger, kotlinx-coroutines, atomicfu, androidx core/lifecycle/concurrent and Guava `listenablefuture`, with no `com.google.android.gms` entries. — [camera-camera2 1.6.2 POM](https://dl.google.com/android/maven2/androidx/camera/camera-camera2/1.6.2/camera-camera2-1.6.2.pom)

### Inferences
- **Pin CameraX 1.6.2** (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-compose`, and optionally `camera-view`) for the MVP. Do not ship on 1.7.0-alpha. Re-evaluate when 1.7.0 reaches beta, because it brings HardwareBuffer analysis, viewfinder gestures, `FocusState` and the Camera2Interop DSL.
- Write a thin internal Camera2-interop facade now. 1.7 deprecates the current interop classes, so a facade keeps that migration in one place.
- Use `CameraXViewfinder` from `camera-compose` 1.6.2 in Compose. Write tap-to-focus and pinch-to-zoom by hand (`MeteringPointFactory` + `startFocusAndMetering`, `setZoomRatio`) until 1.7 is stable. Keep a `PreviewView`-in-`AndroidView` fallback behind a flag. Current open-source scanners (FairScan, MakeACopy) still use PreviewView, which suggests camera-compose has little field exposure yet.
- Recommended binding is Preview (PRIV, up to 1080p) + ImageAnalysis (YUV_420_888 at roughly 640x480–1280x720, KEEP_ONLY_LATEST) + ImageCapture (JPEG, max resolution). The Camera2 tables guarantee this on every hardware level. Avoid VideoCapture, which triggers stream sharing on FULL-or-lower devices. Avoid Extensions, which may drop ImageAnalysis.
- At 24 fps the analysis budget is 41.7 ms per frame (1000/24); at 30 fps it is 33.3 ms. In-pipeline rotation alone costs 10–15 ms at 640x480. So do not enable `setOutputImageRotationEnabled`. Detect in sensor orientation and rotate the 4 quad points instead.
- Treat ZSL as opportunistic. Try `CAPTURE_MODE_ZERO_SHUTTER_LAG` when `isZslSupported()` returns true, but many target-class Samsung and Xiaomi devices disable it by quirk, and it is off whenever flash is ON or AUTO. Design for MINIMIZE_LATENCY.
- Ultra HDR, Extensions, high-speed video and the Feature Groups' HDR/60fps options are not useful for documents. Low-Light Boost (Android 15+) is worth an optional toggle for dim rooms, but it only works where supported.
- `OverlayEffect` burns overlays into the camera output. That is not what a scanner's live quad overlay needs. Draw the overlay in Compose `Canvas` above the viewfinder, so it never touches the camera pipeline.
- `foss` must not include `camera-mlkit-vision` or `camera-feature-combination-query-play-services`.

### Gaps
- The docs give no measured ImageAnalysis frame rates or RGBA-conversion cost (ms) per device class. I found no Google-published RGBA vs YUV benchmark.
- I could not find Pixel 6a or Galaxy A55 camera hardware levels (LIMITED / FULL / LEVEL_3) or ZSL support from an authoritative source. These need on-device checks (`INFO_SUPPORTED_HARDWARE_LEVEL`, `isZslSupported()`).
- No CameraX-specific I/O 2026 talk content was retrieved.
- Postview in ImageCapture (a fast low-res preview before the full image) was not verified in the docs fetched.

---

## 2. CameraX vs raw Camera2 vs a hybrid: latency, lens/focus control, device quirks, and what professional apps use

### Takeaway
Professional and open-source document scanners use CameraX, not raw Camera2: Microsoft Lens, Genius Scan SDK 6 (May 2026, CameraX only), FairScan and MakeACopy. Google publishes no CameraX vs Camera2 time-to-first-frame numbers. The only hard latency yardsticks are the CDD Media Performance Class limits: open-to-first-preview under 600 ms (MPC 12), under 500 ms on later classes, and 1080p JPEG capture under 1000 ms. The biggest constraint on "auto-select the best close-focus lens" is CameraX's own `ExcludePhysicalCameraIdQuirk`, which disables physical-camera targeting on Samsung Galaxy S/Z, OPPO Find, Xiaomi 14/15 and Sony Xperia. **Recommendation: a hybrid. Use CameraX 1.6.x for lifecycle and use-case binding, plus Camera2 interop for characteristics, capture-result metadata and selective request keys. Do not write a raw Camera2 pipeline.**

### Cited Findings

**What scanner apps use**
- Microsoft Lens moved from Camera1 to CameraX. "Their performance on modern Android devices increased by 2X in launch and capture, and some devices even saw performance gains of 3X". The integration took "about four months", against an estimated six for Camera2, and CameraX "works across 94 percent of Android devices". The story is dated 2022-01-31, and the gains are relative to Camera1, not Camera2. — [Android Developers case study: Microsoft Lens](https://developer.android.com/stories/apps/microsoft-camerax)
- Genius Scan SDK 6 (May 22, 2026): "On Android, ScanFragment now uses CameraX exclusively. The SDK also updates to CameraX 1.5 … The legacy Android Camera API is no longer supported." Its minimum is API 23. — [Genius Scan SDK 6 announcement](https://blog.thegrizzlylabs.com/2026/05/announcing-genius-scan-sdk-6.html)
- The Genius Scan SDK splits processing into a real-time `DocumentDetection` step on the camera preview and a `ScanProcessing` step (perspective correction, filters), with `setRealTimeDetectionEnabled`. — [Genius Scan SDK custom scanner guide](https://geniusscansdk.com/docs/v5/android/custom-scanner-guide)
- FairScan (F-Droid and Play): CameraX 1.6.1, LiteRT 1.4.1 and OpenCV 4.12.0, minSdk 26. A build comment says LiteRT crashes on earlier versions. Its detection uses "a custom segmentation model". — [FairScan build.gradle.kts](https://github.com/pynicolas/FairScan/blob/HEAD/app/build.gradle.kts); [FairScan repo](https://github.com/pynicolas/FairScan)
- MakeACopy (F-Droid): CameraX 1.6.1, OpenCV 4.13.0 built from source, ONNX Runtime, minSdk 29. It does "automatic document boundary detection using OpenCV enhanced by a custom-trained ONNX inference model". — [MakeACopy build.gradle](https://github.com/egdels/makeacopy/blob/HEAD/app/build.gradle); [F-Droid MakeACopy](https://f-droid.org/en/packages/de.schliweb.makeacopy)

**Latency yardsticks**
- Android 12 CDD, Media Performance Class:
  - "[7.5/H-1-6] MUST have camera2 startup latency (open camera to first preview frame) < 600 ms as measured by the CTS camera PerformanceTest under ITS lighting conditions (3000K) for both primary cameras"
  - "[7.5/H-1-5] MUST have camera2 JPEG capture latency < 1000 ms for 1080p resolution"
  - back primary camera FULL or better

  — [Android 12 CDD](https://source.android.com/docs/compatibility/12/android-12-cdd)
- The Android 14 and Android 16 CDDs state startup latency "< 500 ms". The Android 14 CDD's change markup shows JPEG capture latency "< ~~1000~~ 900 ms" for its newest class. — [Android 14 CDD](https://source.android.com/docs/compatibility/14/android-14-cdd); [Android 16 CDD](https://source.android.com/docs/compatibility/16/android-16-cdd)
- On CameraX init: "During the first invocation of ProcessCameraProvider.getInstance(), CameraX enumerates and queries characteristics of the cameras … this process can take a non-trivial amount of time for each camera, particularly on low-end devices". Platform calls "can sometimes take hundreds of milliseconds to respond". `setAvailableCamerasLimiter` "can reduce startup latency". — [CameraX configuration](https://developer.android.com/media/camera/camerax/configuration)
- Known framework latency: after a multi-window focus change, there "could be some latency (1 second to 10 seconds or more)" before the camera reopens. — [CameraX release notes (1.1.0-alpha11/12)](https://developer.android.com/jetpack/androidx/releases/camera)
- I found no independent, published millisecond comparison of CameraX vs Camera2 time-to-first-frame. A search turned up only the Microsoft Lens relative numbers. — [search: Microsoft Lens case study](https://developer.android.com/stories/apps/microsoft-camerax)

**Lens selection and focus on logical multi-camera devices**
- Multi-camera APIs need API 28+. Physical streams go through the logical camera's session with `OutputConfiguration.setPhysicalCameraId()`. "Since it's not a hard guarantee from the framework, [opening physical cameras independently] requires performing per-device testing and tuning using trial and error." Pixel 3's logical camera "chooses one of its physical cameras based on the requested focal length and crop region". — [Android multi-camera API guide](https://developer.android.com/media/camera/camera2/multi-camera)
- CameraX exposes `CameraSelector.Builder.setPhysicalCameraId()` ("you can use this to open one physical camera like an ultra-wide camera") and per-use-case `setPhysicalCameraId()` through `UseCaseCamera2Interop` / `ImageCaptureCamera2Interop`. The release notes record "Add PhysicalCameraInfo in CameraInfo to query physical camera information and add physical camera id setter/getter in CameraSelector". — [CameraSelector reference](https://developer.android.com/reference/kotlin/androidx/camera/core/CameraSelector.html); [ImageCaptureCamera2Interop reference](https://developer.android.com/reference/androidx/camera/camera2/interop/ImageCaptureCamera2Interop); [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- **`ExcludePhysicalCameraIdQuirk`.** On certain devices, targeting a physical camera ID makes the vendor HAL fail to return physical metadata. That triggers a fatal `ERROR_CAMERA_DEVICE`, so CameraX "excludes physical camera IDs from being used as physical stream targets or exposed via CameraInfo.getPhysicalCameraInfos". Affected devices: "Samsung Galaxy S and Z series (S25, S24, S23, S22, Z Fold, Z Flip), OPPO Find series, Xiaomi 14/15 series, Sony Xperia devices." — [AndroidX source, ExcludePhysicalCameraIdQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/ExcludePhysicalCameraIdQuirk.kt)
- `LENS_INFO_MINIMUM_FOCUS_DISTANCE`: "Shortest distance from frontmost surface of the lens that can be brought into sharp focus. If the lens is fixed-focus, this will be 0." Units depend on `LENS_INFO_FOCUS_DISTANCE_CALIBRATION`. The value "may be null on some devices" and is guaranteed only on LIMITED and above. — [CameraCharacteristics reference](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics)
- Media Performance Class 33 requires "Minimum zoom ratio for ultrawide cameras", "Logical multi-camera" and "Stream use case". That means MPC-13+ phones expose ultra-wide through the logical camera's zoom ratio (<1.0). — [Media Performance Class](https://developer.android.com/topic/performance/performance-class)

**Device quirks CameraX already absorbs (CameraX 1.6/main, camera-camera2 `compat/quirk`, 62 files)**
- `AfRegionFlipHorizontallyQuirk`: AF regions flipped horizontally on front cameras on "All Samsung devices". — [AfRegionFlipHorizontallyQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/AfRegionFlipHorizontallyQuirk.kt)
- `TorchIsClosedAfterImageCapturingQuirk`: "The Torch is unexpectedly turned off after taking a picture" on Redmi 4X, Redmi 5A, Redmi Note 5 (Pro), Mi A1, Mi A2, Mi A2 lite and Redmi 6 Pro. A separate fix covers Redmi Note 6 Pro. — [TorchIsClosedAfterImageCapturingQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/TorchIsClosedAfterImageCapturingQuirk.kt); [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- `YuvImageOnePixelShiftQuirk`: a one-pixel shift degrades the left column on YUV→RGB conversion. Devices: Motorola MotoG3, Samsung SM-G532F/SM-J700F/SM-J415F/SM-920F and Xiaomi Mi A1. — [YuvImageOnePixelShiftQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/YuvImageOnePixelShiftQuirk.kt)
- `JpegHalCorruptImageQuirk`: corrupt HAL JPEGs, all monochrome or green, on Galaxy S7. — [JpegHalCorruptImageQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/JpegHalCorruptImageQuirk.kt)
- `CameraNoResponseWhenEnablingFlashQuirk`: HAL hangs on flash capture in the dark on Galaxy Note 5 and SM-J510FN. `ImageCaptureFailWithAutoFlashQuirk` and `ImageCaptureFlashNotFireQuirk` cover Galaxy J7 front and Itel w6004. — [CameraNoResponseWhenEnablingFlashQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/CameraNoResponseWhenEnablingFlashQuirk.kt); [ImageCaptureFlashNotFireQuirk.kt](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk/ImageCaptureFlashNotFireQuirk.kt)
- Low-end chipsets: 1.5.0-rc01 "Resolved an issue that caused devices with UniSoc chipsets to hang when capturing an image" when VideoCapture, Preview and ImageCapture ran at 1280x720. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Other quirk classes in the tree include `UltraWideFlashCaptureUnderexposureQuirk`, `FlashTooSlowQuirk`, `UseTorchAsFlashQuirk`, `ExcludedSupportedSizesQuirk`, `ExtraCroppingQuirk`, `PreviewOrientationIncorrectQuirk`, `CaptureSessionStuckQuirk`, `QuickSuccessiveImageCaptureFailsRepeatingRequestQuirk` and `TemporalNoiseQuirk`. — [AndroidX camera-camera2 quirk directory](https://github.com/androidx/androidx/tree/androidx-main/camera/camera-camera2/src/main/java/androidx/camera/camera2/compat/quirk)

### Inferences
- **Hybrid recommendation.** CameraX 1.6.2 owns lifecycle, use-case binding, rotation, ViewPort crop alignment and the quirk database. Camera2 interop covers:
  - reading `CameraCharacteristics` (min focus distance, focal lengths, hardware level, physical IDs)
  - reading `TotalCaptureResult` (`CONTROL_AF_STATE`, `LENS_STATE`, `LENS_FOCUS_DISTANCE`, `SENSOR_EXPOSURE_TIME`) for the "stable and sharp" auto-capture gate and the "too dark" hint
  - setting request keys such as `CONTROL_AF_MODE`, or `LENS_FOCUS_DISTANCE` for focus lock, and torch through `CameraControl.enableTorch`

  A raw Camera2 pipeline would mean re-implementing more than 60 OEM workarounds, including the Samsung, Xiaomi and UniSoc entries above. No scanner vendor found does this.
- **Lens selection strategy:**
  1. Bind the default back logical camera; do not iterate physical IDs at start-up.
  2. In the background, read `LENS_INFO_MINIMUM_FOCUS_DISTANCE` (diopters; the distance in metres is 1/diopters when the calibration is APPROXIMATE or CALIBRATED) for each back camera CameraX enumerates, plus `getPhysicalCameraInfos()` where it is not excluded.
  3. If the main lens cannot focus close enough, for example at a minimum distance of 0.10 m or more versus a 0.03–0.05 m ultra-wide macro, use the logical camera's zoom ratio below 1.0 on MPC-13+ devices. Use `setPhysicalCameraId` only on devices CameraX does not exclude.
  4. Cache the decision per device model.

  On Samsung S/Z and Xiaomi 14/15, physical-ID targeting is unavailable through CameraX. There, rely on the OEM logical camera's own macro switching, or on zoom ratio.
- Budget for widget/tile to preview under 700 ms: on MPC-class hardware the HAL alone is allowed 500–600 ms to first frame. Little budget remains for process start + Compose + CameraX init on cold start. The target is realistic only on a warm process (section 4) and on mid/high-end devices. Measure it with `Trace` sections and Macrobenchmark on the Pixel 6a / A55.
- Shutter to cropped preview under 400 ms: the CDD allows 1080p JPEG capture up to 900–1000 ms on MPC devices. So the UI should not wait for the full-resolution JPEG. Show a cropped preview immediately from the last analysis frame plus the last stable quad. Replace it when the full-res `OnImageCapturedCallback` result arrives and the quad has been re-fitted at full resolution.

### Gaps
- I found no published head-to-head CameraX 1.6 (CameraPipe) vs Camera2 time-to-first-frame or capture-latency measurements. OpenScanner must measure its own on reference devices.
- The ExcludePhysicalCameraIdQuirk list names flagship S/Z series. I found no evidence either way on whether Galaxy A55 exposes usable physical IDs or a macro lens to third-party apps.
- I found no authoritative per-device list of minimum focus distances for Pixel 6a or Galaxy A55 lenses.
- I found no source on how Adobe Scan or CamScanner implement capture.

---

## 3. Fast frame-processing path (YUV conversion, downscaling, zero-copy, JNI) to keep the overlay ≥ 24 fps

### Takeaway
Run detection on the **Y (luma) plane of YUV_420_888** at about 640x480–960x720, in sensor orientation, with KEEP_ONLY_LATEST. This avoids RGBA conversion and rotation, and the rotation alone costs 10–15 ms per 640x480 frame on a mid-range device. If RGB is needed, CameraX's built-in conversion is native libyuv code. RenderScript is deprecated: use C/C++ (libyuv/OpenCV), GLES/Vulkan compute, or the RenderScript Intrinsics Replacement Toolkit. A true zero-copy GPU path (PRIVATE + HardwareBuffer) exists only in CameraX 1.7 alpha.

### Cited Findings
- CameraX's `camera-core` contains native code that links libyuv (`src/main/cpp/CMakeLists.txt`, `image_processing_util_jni.cc`). This code backs the RGBA output format and rotation. — [AndroidX camera-core cpp (search via GitHub code search)](https://github.com/androidx/androidx/tree/androidx-main/camera/camera-core/src/main/cpp)
- CameraX 1.1.0 introduced "YUV to RGB conversion and rotation capability (ImageAnalysis.Builder.setOutputImageRotationEnabled and setOutputImageFormat)". — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Measured: output rotation costs "about 10-15ms for 640x480 image on a mid-range device". — [ImageAnalysis.Builder reference](https://developer.android.com/reference/androidx/camera/core/ImageAnalysis.Builder)
- RenderScript: "RenderScript APIs are deprecated starting in Android 12." Recommended replacements:
  - the "RenderScript Intrinsics Replacement Toolkit … comes with a potential 2x performance improvement", covering Resize and YUV-to-RGB
  - Vulkan or OpenGL ES for GPU compute
  - AGSL `RuntimeShader` on Android 13+
  - "Converting from planar YUV to RGB for use in image processing is supported as part of the ImageAnalysis use case within Jetpack's CameraX"

  The guide also says "C/C++ performance may be adequate for many use cases". — [RenderScript migration guide](https://developer.android.com/guide/topics/renderscript/migrate)
- Zero-copy: `OUTPUT_IMAGE_FORMAT_PRIVATE` + `ImageProxy.getHardwareBuffer()` "for GPU-based analysis" is in 1.7.0-alpha02 and later (alpha). `getHardwareBuffer` needs API 28+. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera); [ImageProxy reference](https://developer.android.com/reference/androidx/camera/core/ImageProxy)
- Stream sizing: PREVIEW-class YUV (up to 1080p) alongside PRIV preview and JPEG MAXIMUM is guaranteed on all levels. FULL devices also guarantee a "YUV 640x480" stream alongside PRIV PREVIEW + YUV MAXIMUM. — [CameraDevice reference](https://developer.android.com/reference/android/hardware/camera2/CameraDevice)
- Analysis budget: "less than 32ms for 30 fps case". KEEP_ONLY_LATEST drops frames for analysis only, "but other concurrent bound use cases can still see all frames", so preview smoothness does not depend on detector speed. — [CameraX Image analysis guide](https://developer.android.com/media/camera/camerax/analyze)
- Library versions in the wild: OpenCV on Maven Central (`org.opencv:opencv`) is at **5.0.0** (metadata lastUpdated 2026-07-21). FairScan pins 4.12.0, and MakeACopy builds 4.13.0 from source for F-Droid compliance ("builds OpenCV native libraries from source during the build process"). — [Maven Central org.opencv:opencv metadata](https://repo1.maven.org/maven2/org/opencv/opencv/maven-metadata.xml); [FairScan libs.versions.toml](https://github.com/pynicolas/FairScan/blob/HEAD/gradle/libs.versions.toml); [F-Droid MakeACopy](https://f-droid.org/en/packages/de.schliweb.makeacopy)
- ML Kit's guidance for real-time frames (useful for any detector): use YUV_420_888, keep KEEP_ONLY_LATEST, and "throttle calls to the detector". For barcodes, use "1280x720 or 1920x1080" input so codes scan from further away. — [ML Kit barcode scanning Android](https://developers.google.com/ml-kit/vision/barcode-scanning/android)

### Inferences
- **Concrete pipeline for 24 fps or better on Pixel 6a / A55 class devices:**
  - ImageAnalysis YUV_420_888 at about 640x480 (4:3) or 960x720, KEEP_ONLY_LATEST, on a dedicated single-thread executor.
  - Hand the Y-plane `ByteBuffer` (a direct buffer) to JNI, wrapping it zero-copy with its `rowStride`; do not convert to a Kotlin `ByteArray`.
  - Run edge/quad detection (OpenCV or a small LiteRT/ONNX segmentation model) on grayscale, optionally downscaled 2x with libyuv `ScalePlane` or OpenCV `pyrDown`.
  - Return 8 floats per frame.
  - Map the points to view coordinates with CameraX's ViewPort/sensor-to-buffer transform, rotating in math rather than in pixels.
  - Animate the Compose `Canvas` overlay at display rate, interpolating between detections, so the overlay looks smooth even if detection runs at 15–24 Hz.
  - Compute glare, darkness and blur hints from the same Y plane (histogram, saturated-pixel ratio, Laplacian variance) at reduced rate. Or read exposure time / ISO from `TotalCaptureResult` instead of computing them.
- JNI overhead is per call, not per byte, as long as direct ByteBuffers are passed (`GetDirectBufferAddress`). One JNI call per frame is negligible against a 33–41 ms budget. This is general knowledge; I did not find a cited measurement.
- Prefer CPU C/C++ (libyuv/OpenCV NEON) over GPU for the MVP. The GPU path needs CameraX 1.7 alpha (PRIVATE/HardwareBuffer) or a custom `SurfaceProcessor`/`CameraEffect` with GLES. That adds complexity, and on budget MediaTek or UniSoc GPUs the gain is uncertain.
- Batch 50+ pages without slowdown: never keep full-res Bitmaps in memory. A 12 MP RGBA_8888 bitmap is 4000×3000×4 ≈ 48 MB, so a handful would exhaust heap on 3 GB devices. Stream each capture: JPEG to disk, then a background crop/warp worker with bounded concurrency (1–2), keeping only thumbnails in memory.

### Gaps
- I found no published benchmark comparing libyuv vs the RenderScript Toolkit vs AGSL/GLES for YUV→RGB or resize on mid-range 2025–2026 SoCs (Tensor G1, Exynos 1480).
- I found no measured per-frame cost of CameraX's RGBA_8888 output (only the rotation number).
- I found no source quantifying JNI call overhead on current ART.

---

## 4. Pre-warming for widget / Quick Settings tile entry (< 700 ms to live preview)

### Takeaway
Android forbids background camera access (Android 9+), so the camera cannot be opened before the activity is in the foreground. Pre-warming is limited to:
- warm process and class loading (Baseline/Startup Profiles)
- CameraX provider initialization in `Application` with `setAvailableCamerasLimiter(DEFAULT_BACK_CAMERA)`
- launching straight into the capture activity, using `startActivityAndCollapse(PendingIntent)` on Android 14+

### Cited Findings
- Android 9: "If your app is running in the background … Your app cannot access the microphone or camera." — [Android 9 behavior changes](https://developer.android.com/about/versions/pie/android-9.0-changes-all)
- Android 14: for apps targeting 14+, `TileService#startActivityAndCollapse(Intent)` is deprecated and throws. Use `startActivityAndCollapse(PendingIntent)`. Open Camera made exactly this change. — [Android 14 behavior changes](https://developer.android.com/about/versions/14/behavior-changes-14); [Open Camera commit](https://git.tjdev.de/mirror/opencamera/commit/ba2b9bf1a030a430109b8ea7a99c36206e987d32)
- CameraX init: the first `ProcessCameraProvider.getInstance()` enumerates every camera, and that cost is "non-trivial … particularly on low-end devices". `setAvailableCamerasLimiter(CameraSelector.DEFAULT_BACK_CAMERA)` in a `CameraXConfig.Provider` `Application` "can reduce startup latency". Custom camera executors must not run on the main thread. — [CameraX configuration](https://developer.android.com/media/camera/camerax/configuration)
- The CameraX docs note you can "place calls to getInstance() later in the activity's lifecycle to defer initialization latency". The converse is to call it early, for example at `Application.onCreate` on a background thread, to hide the latency. Release notes record "Improved the latency of CameraX initialization and bindToLifecycle", and use cases can be created before CameraX init completes. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)
- Baseline Profiles "improve code execution speed by about 30% from the first launch". Startup Profiles with DEX layout optimization add "an additional ~15%". — [Baseline Profiles overview](https://developer.android.com/topic/performance/baselineprofiles/overview)
- Hardware floor: open camera to first preview frame is < 500–600 ms on Media Performance Class devices (CTS PerformanceTest, 3000K lighting). — [Android 12 CDD](https://source.android.com/docs/compatibility/12/android-12-cdd); [Android 16 CDD](https://source.android.com/docs/compatibility/16/android-16-cdd)

### Inferences
- **Recipe to hit under 700 ms:**
  1. `Application : CameraXConfig.Provider` with `setAvailableCamerasLimiter(DEFAULT_BACK_CAMERA)`, `setMinimumLoggingLevel(Log.ERROR)` and a dedicated camera executor.
  2. Kick off `ProcessCameraProvider.getInstance()` (or `awaitInstance`) on a background thread in `Application.onCreate`, so it overlaps with Activity and Compose inflation.
  3. Make the tile/widget target a lightweight capture-only Activity: `singleTask`, no splash, no DB or PDF init on the critical path.
  4. Show the `CameraXViewfinder` in the first frame and bind use cases in the same frame. Bind ImageCapture and ImageAnalysis together with Preview, because rebinding later restarts the session.
  5. Ship Baseline + Startup Profiles that cover the tile→capture path.
  6. Defer lens-selection probing (reading every camera's characteristics) until after first frame. The limiter also means alternative lenses are not enumerated at start-up, so lens selection must re-init or use a cached per-model decision.
- A `TileService` can listen (`onStartListening`) and the app can keep its process alive through normal caching. But a foreground service with type `camera` just to pre-open the camera would be a policy and battery risk. That is inference; I did not research Play policy here.
- Cold-start under 700 ms is unlikely on 3 GB / low-end MediaTek devices, given HAL open times of hundreds of ms plus process creation. Set the SLO for warm starts and report cold-start separately.

### Gaps
- I found no published measurements of CameraX `ProcessCameraProvider` init time per camera, or of time-to-first-frame on Pixel 6a or Galaxy A55.
- I did not find whether `setAvailableCamerasLimiter` restricted to the default back camera still lets CameraX switch physical lenses through the logical camera. Logically it should, since the logical camera is the default back camera, but this is unverified.

---

## 5. Barcode / QR decoding: zxing-cpp (foss) vs ML Kit (play)

### Takeaway
For `foss`, use **zxing-cpp 3.1.1** (Jul 29, 2026; Maven Central `io.github.zxing-cpp:android:3.1.1`, Apache-2.0). It reads a CameraX `ImageProxy` directly and supports more symbologies than ML Kit, including Micro QR, rMQR, DataBar, MicroPDF417, Telepen, DX Film Edge and MaxiCode (partial). For `play`, ML Kit barcode (bundled 17.3.0 or Play Services 18.3.1) is optional. Its proprietary model is fast but covers only 13 formats, and it is not FOSS even when bundled. The ZXing Java port (3.5.4) is in maintenance mode, and `zxing-android-embedded` has been stale since 2021.

### Cited Findings
- zxing-cpp releases (GitHub API):
  - v3.1.1: 2026-07-29
  - v3.1.0: 2026-07-07
  - v3.1.0-rc1: 2026-06-19
  - v3.0.2: 2026-02-17 ("Important API fix")
  - v3.0.1: 2026-02-12
  - v3.0.0: 2026-02-10
  - v2.3.0: 2025-01-01

  — [zxing-cpp releases](https://github.com/zxing-cpp/zxing-cpp/releases)
- Maven Central `io.github.zxing-cpp:android` latest is **3.1.1**, lastUpdated 2026-07-29. The Android wrapper README: `implementation("io.github.zxing-cpp:android:3.1.1")`, with usage `BarcodeReader().read(imageProxy)` on a CameraX `ImageProxy`. — [Maven Central metadata](https://repo1.maven.org/maven2/io/github/zxing-cpp/android/maven-metadata.xml); [zxing-cpp Android wrapper README](https://github.com/zxing-cpp/zxing-cpp/blob/master/wrappers/android/README.md)
- Release notes:
  - 3.1.0 adds Telepen and MicroPDF417 decoders, "greatly enhanced" Aztec/DataMatrix detection for large non-flat symbols, a "major QRCode improvement for detecting many small symbols", and "10-40% performance gains on ARM chips".
  - 3.1.1 fixes QR regressions and reduces Android binary size through hidden symbols.
  - 3.0.0 moved the library to C++20 and made zint the default writer.

  (The fetched summary mis-dated these to 2024; the GitHub API dates above are correct.) — [zxing-cpp releases](https://github.com/zxing-cpp/zxing-cpp/releases); [zxing-cpp README](https://github.com/zxing-cpp/zxing-cpp)
- zxing-cpp supported formats:
  - EAN-13, EAN-8, EAN-5/EAN-2 (write only), UPC-A, UPC-E, ISBN
  - DataBar: Omnidirectional, Stacked, Limited, Expanded, Expanded Stacked
  - Code39 (Standard, Extended, PZN, Code32), Code93, Code128
  - ITF (ITF-14), Telepen
  - Aztec (and Aztec Rune), Data Matrix ECC200, MaxiCode (partial read)
  - PDF417, Compact PDF417, MicroPDF417
  - QR Model 1 (read only), QR Model 2, Micro QR, rMQR
  - Codabar, DXFilmEdge

  It is "Thread safe", has "no third-party dependencies", and is Apache-2.0. — [zxing-cpp README](https://github.com/zxing-cpp/zxing-cpp)
- ML Kit barcode: "13 barcode formats: Code 128, Code 39, Code 93, Codabar, EAN-13, EAN-8, ITF, UPC-A, UPC-E, QR Code, PDF417, Aztec, and Data Matrix".
  - Bundled `com.google.mlkit:barcode-scanning:17.3.0` adds "About 2.4 MB".
  - Unbundled `com.google.android.gms:play-services-mlkit-barcode-scanning:18.3.1` adds "About 200 KB" but "may require waiting for model download" via Play Services.

  — [ML Kit barcode scanning Android](https://developers.google.com/ml-kit/vision/barcode-scanning/android)
- Maven confirms bundled `barcode-scanning` 17.3.0 is the latest (AAR Last-Modified Aug 7, 2024; manifest minSdk 21), and `play-services-mlkit-barcode-scanning` latest is 18.3.1. The Google code scanner `play-services-code-scanner` is at 16.1.0. It is a permission-less, Google-UI scanner that ML Kit recommends "If not [complex use cases / custom UI]". — [Google Maven barcode-scanning](https://dl.google.com/android/maven2/com/google/mlkit/barcode-scanning/maven-metadata.xml); [ML Kit barcode scanning Android](https://developers.google.com/ml-kit/vision/barcode-scanning/android)
- ZXing Java `com.google.zxing:core` latest is 3.5.4 (metadata lastUpdated 2025-11-11). `com.journeyapps:zxing-android-embedded` latest is 4.3.0 (lastUpdated 2021-10-25). — [Maven Central zxing core](https://repo1.maven.org/maven2/com/google/zxing/core/maven-metadata.xml); [Maven Central zxing-android-embedded](https://repo1.maven.org/maven2/com/journeyapps/zxing-android-embedded/maven-metadata.xml)
- A vendor-written comparison says ZXing (Java) is "in maintenance mode, only accepting security patches", and that ML Kit's model "is proprietary and cannot be modified". This comes from Scanbot, a commercial competitor. — [Scanbot: ML Kit vs ZXing](https://scanbot.io/?p=8854)
- **Vendor benchmark (Dynamsoft, iOS, updated Jul 14, 2026), 83 test-sheet images:**
  - Dynamsoft: 354 barcodes, ~201 ms/image
  - ZXing-CPP: 346 barcodes (97.7%), ~3,804 ms/image
  - Apple Vision: 150, ~96 ms
  - ML Kit: 120, ~98 ms

  This is vendor-authored, run on still images through an HTTP harness on iOS, so it does not represent Android live-frame performance. The zxing-cpp time likely reflects try-harder/multi-scale settings on large images (inference). — [Dynamsoft iOS benchmark](https://www.dynamsoft.com/codepool/ios-barcode-scanner-benchmark-app-swiftui.html)
- Frame guidance for barcodes: "1280x720 or 1920x1080" resolution. Minimum module width "at least 2 pixels". — [ML Kit barcode scanning Android](https://developers.google.com/ml-kit/vision/barcode-scanning/android)

### Inferences
- `foss`: use `io.github.zxing-cpp:android:3.1.1` in the QR/Barcode mode on the same ImageAnalysis stream.
  - Raise analysis resolution to about 1280x720 in that mode only.
  - Restrict `formats` to the ones the mode needs. That is the main speed lever, along with turning off `tryRotate`/`tryDownscale`/`tryInvert` for live frames, which the README API exposes.
  - Run decode on every frame, or every 2nd frame, under KEEP_ONLY_LATEST.
- `play`: for most users zxing-cpp is likely sufficient, and using it in both flavors keeps behavior identical and avoids a proprietary binary. ML Kit could be an optional A/B backend in `play` if field data shows better reliability on damaged codes. In the Dynamsoft dataset, zxing-cpp found 2.9 times as many codes as ML Kit, which suggests ML Kit is not strictly better at detection.
- Bundled ML Kit (`com.google.mlkit:barcode-scanning`) does not require Play Services at runtime, but it is a closed-source binary. It must be excluded from `foss`, since F-Droid requires buildable-from-source dependencies (inference from F-Droid policy; not separately fetched).
- An ID card mode could read PDF417 (US driver's-licence AAMVA) and an MRZ via OCR. zxing-cpp covers PDF417 and Compact PDF417.

### Gaps
- I found no independent Android live-frame benchmark of zxing-cpp 3.x vs ML Kit (fps, ms/frame, detection rate) on mid-range phones.
- I did not verify the zxing-cpp Android wrapper's minSdk (it is defined in a version catalog) or its AAR size per ABI.

---

## 6. ML Kit Document Scanner API (Play Services): capabilities, limits, and fit as an optional `play`-only path

### Takeaway
The ML Kit Document Scanner (`play-services-mlkit-document-scanner:16.0.0`, GA artifact published Sep 29, 2025) is a complete Google-owned scanning UI. It includes:
- edge detection, crop, rotate, filters
- ML "cleaning" of shadows, stains and fingers
- multi-page output as JPEG and/or PDF
- no camera permission needed

It requires Google Play services, downloads its models and UI at runtime, needs at least 1.7 GB RAM, and allows only minor configuration. It cannot meet OpenScanner's custom modes, auto-capture tuning, live hints, its own widget entry under 700 ms, or `foss`. At most it suits an optional "Quick scan (Google)" entry or a fallback in `play`.

### Cited Findings
- Features:
  - "Accurate edge detection for optimal crop results"
  - automatic rotation detection
  - filters (grayscale, auto enhancement)
  - ML-enabled cleaning "to remove shadows, stains, and fingers"
  - customizable page limit
  - optional gallery import
  - on-device processing
  - "No camera permission is required from your app"

  — [ML Kit Document Scanner overview](https://developers.google.com/ml-kit/vision/doc-scanner)
- Modes: Base (crop, rotate, reorder), Base with Filter, and Full (the default; ML cleaning plus "future automatic updates"). — [ML Kit Document Scanner overview](https://developers.google.com/ml-kit/vision/doc-scanner)
- Android integration:
  - artifact `com.google.android.gms:play-services-mlkit-document-scanner:16.0.0`
  - "Android API level 21 or above"
  - "minimal device total RAM of 1.7GB. If lower, it returns an MlKitException"
  - "~300KB download size increase"
  - `RESULT_FORMAT_JPEG` / `RESULT_FORMAT_PDF`
  - `setPageLimit()`, `setGalleryImportAllowed()`, `setScannerMode()`
  - launched through `GmsDocumentScanning.getClient(options).getStartScanIntent(activity)` with `StartIntentSenderForResult`
  - "The models, scanning logic and UI flow are dynamically downloaded by Google Play services", and "Users might have to wait for the models, logic and UI flow to download before first use"

  — [ML Kit Document Scanner Android guide](https://developers.google.com/ml-kit/vision/doc-scanner/android)
- Version and date check: Google Maven lists `16.0.0-beta1` and `16.0.0`. The 16.0.0 AAR is Last-Modified 2025-09-29, and its manifest declares **minSdkVersion 23**, which conflicts with the docs' "API level 21". — [Google Maven metadata](https://dl.google.com/android/maven2/com/google/android/gms/play-services-mlkit-document-scanner/maven-metadata.xml)
- The UI "is provided by the SDK" ("a dedicated viewfinder screen and preview screen"). The only documented customization is the options above. — [ML Kit Document Scanner Android guide](https://developers.google.com/ml-kit/vision/doc-scanner/android)

### Inferences
- **Not suitable as the primary pipeline**:
  - It cannot implement ID-card, book (two-page split), whiteboard, receipt (long) or QR modes.
  - It does not expose OpenScanner's live hints or a custom auto-capture policy.
  - Its first-use model download breaks the widget-to-preview under 700 ms goal.
  - Its UI and branding are Google's.
  - Results come back as files, so OpenScanner's own enhancement and OCR pipeline would re-process them.
- **Reasonable as an optional `play`-only fallback:**
  - Offer it for devices where the custom pipeline under-performs (very low-end or untested OEMs), as a benchmark baseline in internal testing, or as a user-selectable "Google scanner" option.
  - Guard it with RAM ≥ 1.7 GB and Play Services availability checks.
  - Keep it in a `play` source set only, so `foss` never references `com.google.android.gms`.
- Its "Full" mode ML cleaning (shadow and finger removal) is a useful quality bar for OpenScanner's own enhancement filters to compare against.

### Gaps
- The docs give no maximum page limit, output resolution or JPEG quality, and no latency figures.
- I found no 2026 release beyond 16.0.0 and no changelog for it.
- I found no data on behavior on devices with Play services disabled or microG.

---

## 7. Accessibility in camera UIs (TalkBack during capture)

### Takeaway
I found no CameraX-provided accessibility support. Announcements are the app's job. On Android 16 (API 36), `View.announceForAccessibility` is deprecated. Use Compose semantics instead: `liveRegion = Polite` on a single hint/status element, content descriptions and state descriptions. Throttle the hints, because live regions "shouldn't be used on content that updates frequently".

### Cited Findings
- `View.announceForAccessibility(CharSequence)`: "This method was deprecated in API level 36. Use one of the methods described in the documentation above to semantically describe UI instead of using an announcement, as accessibility services may choose to ignore events dispatched with this method." — [View reference](https://developer.android.com/reference/android/view/View)
- Compose: "Alert-like components can be marked with the liveRegion semantics property", using `LiveRegionMode.Polite` "in most cases" and `Assertive` "sparingly". "Live regions shouldn't be used on content that updates frequently, such as countdown timers, to avoid overwhelming users with constant feedback." — [Compose semantics](https://developer.android.com/develop/ui/compose/accessibility/semantics)
- 1.7.0-alpha02 makes `FocusState` public in viewfinder-core "to allow monitoring tap-to-focus results". A focus-success or focus-failure announcement could be built on it once 1.7 is stable. — [CameraX release notes](https://developer.android.com/jetpack/androidx/releases/camera)

### Inferences
- Pattern for the capture screen:
  - one off-screen-safe hint `Text` with `liveRegion = Polite`, updated only on state transitions (e.g., "No document" → "Document found, hold still" → "Captured, page 3"), debounced to roughly one announcement per 1.5–2 s
  - `Assertive` only for capture success or failure
  - haptic ticks for "document locked" and "captured"
  - content descriptions on shutter, torch and mode chips, plus a `stateDescription` such as "Torch on" or "Auto-capture on"
  - a TalkBack-friendly auto-capture default, since aiming without sight benefits from audio cues for edge proximity (e.g., "move closer", "tilt")
- The viewfinder itself should be a single focusable node, so TalkBack does not get stuck on it.

### Gaps
- I found no library or guideline from Google specifically for accessible camera or scanner capture flows (for example, audio guidance for document framing). I found no published accessibility review of Android scanner apps.
