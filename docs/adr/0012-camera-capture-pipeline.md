# 0012. CameraX capture with decoupled detection and latency-first capture

- Status: Accepted
- Date: 2026-10-06
- Related: ARD §8 Capture and imaging pipeline, ARD §16 Performance; PRD FR-CAP-002, FR-CAP-006,
  FR-CAP-019, NFR-PERF-002/003/004; ADR-0009

## Context
The capture budgets are: Scan orb → preview < 700 ms (warm), detection overlay ≥ 24 fps (the detector
itself may run at 10–15 Hz with tracking, FR-CAP-002), and shutter → cropped preview < 400 ms. Research
showed that the hardware won't meet them on its own:
- At 24 fps the frame budget is 41.7 ms. The nearest measured detector takes about 54 ms per pass on a
  Pixel 7a with two CPU threads. CameraX's own output rotation costs 10–15 ms per 640x480 frame.
- The CDD allows 1080p JPEG capture latency up to 900–1000 ms, and 500–600 ms from camera open to first
  frame. Background camera access has been forbidden since Android 9, so the camera can't be pre-opened.
- Zero-shutter-lag is experimental, off when flash is ON or AUTO, and forced off by quirk on many Samsung
  and Redmi models.
- Targeting physical camera IDs crashes the HAL on Samsung Galaxy S/Z, OPPO Find, Xiaomi 14/15 and Sony
  Xperia (`ExcludePhysicalCameraIdQuirk`). `LENS_INFO_MINIMUM_FOCUS_DISTANCE` is guaranteed only on
  LIMITED hardware and above. Media Performance Class 13 phones expose the ultra-wide through a zoom
  ratio below 1.0.
- CameraX 1.6.2 is stable and runs on CameraPipe. The 1.7 line (alpha) deprecates today's
  `Camera2Interop` classes. The camera-camera2 quirk directory holds more than 60 OEM workarounds.

## Decision
- **CameraX 1.6.2** behind one internal **Camera2 facade**; all Camera2 interop lives there. Re-evaluate
  1.7 at beta.
- Bind exactly three use cases in a `UseCaseGroup` with a shared `ViewPort`: Preview (PRIV, up to
  1080p), ImageAnalysis (YUV_420_888, 640x480–960x720, `KEEP_ONLY_LATEST`) and ImageCapture (JPEG,
  maximum size). No VideoCapture, no Extensions.
- `CameraXViewfinder`, with a `PreviewView` fallback behind a flag; spike S12 decides. Tap-to-focus and
  pinch-to-zoom are hand-written until 1.7 is stable.
- **Detection is decoupled from display.** The detector (ONNX Runtime on the CPU, ADR-0009) runs at
  **10–15 Hz**. Between passes, KleidiCV-accelerated **Lucas-Kanade optical flow** tracks the quad, a
  **One-Euro filter** smooths it, and the overlay is drawn in a Compose `Canvas` at display rate. A
  classic Hough-lines plus perimeter-scoring detector is the fallback and verifier.
- Detect in sensor orientation on the Y plane: pass the direct `ByteBuffer` and row stride to C++, and
  rotate the eight output floats instead of the pixels.
- **Lens selection:** bind the **default logical back camera first**. After the first frame, read focus
  distances in the background, prefer a zoom ratio below 1.0 over physical camera IDs, respect
  `ExcludePhysicalCameraIdQuirk`, and cache the choice per device model.
- **Capture:** `CAPTURE_MODE_MINIMIZE_LATENCY` by default; ZSL only when `isZslSupported()` is true and
  flash is off. On shutter, the **cropped preview is warped from the last analysis frame** with the last
  stable quad. It is replaced by the full-resolution result (quad re-fitted through the shared
  `ViewPort`) when `OnImageCapturedCallback` returns.
- **Entry path:** the Scan orb and the launcher shortcut start the Activity with a Navigation 3 back stack
  of `[Camera]`. `ProcessCameraProvider.getInstance()` runs on a background thread in
  `Application.onCreate` with `setAvailableCamerasLimiter(DEFAULT_BACK_CAMERA)`. The 700 ms target is
  judged on warm starts; cold starts are reported separately.
- **Codes:** the QR/barcode mode uses the **zxing-cpp 3.1.1** Android wrapper on the analysis stream, in
  both flavors. Only in that mode, analysis is rebound at 1280x720, formats are restricted, and
  `tryRotate`, `tryDownscale` and `tryInvert` are off on live frames.

## Consequences
- + The overlay runs at display rate even with a 50 ms model.
- + Shutter → cropped preview no longer depends on the HAL's JPEG latency.
- + No HAL crashes from physical camera IDs, and no camera enumeration on the startup path.
- + One facade to migrate when CameraX 1.7 lands.
- − More moving parts: tracker, smoother and the swap from the analysis-frame preview to the
  full-resolution result. The first preview is lower resolution until the swap.
- − A better lens found after the first frame means a second bind. Do it only when the gain is clear, and
  hide it behind a short crossfade.
- − The 700 ms entry budget still depends on each HAL's open time. Spike S12 measures it.

## Alternatives considered
- **Raw Camera2:** we would have to re-implement more than 60 OEM quirks.
- **Per-frame inference with a smaller model** (an LC050-class model at 192 px): kept as an S4 option if
  the tracked overlay misses its budget.
- **Enumerate and score physical cameras at open:** crashes on several HALs and costs startup time.
- **ZSL by default:** unavailable or disabled on many target devices.
- **ML Kit Document Scanner (`play`):** needs Play services, downloads its models and UI at first use,
  needs 1.7 GB of RAM, and offers no custom modes or hints.
- **ML Kit barcode scanning:** proprietary, and supports fewer formats than zxing-cpp (no Micro QR, rMQR,
  DataBar or MicroPDF417).
