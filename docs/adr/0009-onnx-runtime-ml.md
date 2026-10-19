# 0009. ONNX Runtime as the single on-device ML runtime

- Status: Accepted
- Date: 2026-10-06
- Related: ARD §8 Capture and imaging, ARD §12 OCR, ML and AI, ARD §16 Performance, ARD §20 Licensing;
  supersedes the runtime and `play`-accelerator parts of ADR-0003; ADR-0006

## Context
ADR-0003 chose LiteRT (with the GPU delegate) for detection, classification and OCR, and allowed ML Kit as
an optional accelerator in `play`. Research in October 2026 changed the picture:
- The official LiteRT 2.x Maven package bundles a closed-source GPU accelerator
  (`libLiteRtClGlAccelerator.so`, 3.11 MB). Google says it "isn't open sourced yet". That blocks LiteRT
  2.x from `foss`.
- The accelerators add no speed for our models. NNAPI is deprecated; in a shipping scanner on a Pixel 7a
  it was about 12x slower than the CPU (≈ 620 ms vs ≈ 54 ms) with identical results. ncnn's benchmark
  shows small networks running slower on a mid-range GPU than on the CPU (MobileNetV3: 12.5 ms CPU,
  32.9 ms GPU). LiteRT's NPU path needs API 31+ and vendor libraries delivered through Play, and the Pixel
  6a's Tensor G1 is not supported.
- ML Kit Text Recognition v2 covers only Latin, Chinese, Devanagari, Japanese and Korean, so it can't
  serve our script list even in `play`.
- Every model v1.0 needs (corner detector, page orientation, PaddleOCR) exports to ONNX, and so does the
  later dewarp model. MakeACopy already ships an operator-stripped ONNX Runtime, built from source, with a
  document-corner model and PP-OCRv5 on F-Droid.

## Decision
- **ONNX Runtime 1.30.0** (MIT) is the only ML runtime in v1.0, in **both flavors**. It runs the document
  detector, the page-orientation classifier and OCR (PaddleOCR detection, recognition and text-line
  orientation).
- It is **built from source** in-tree with NDK 28.2: a reduced-operator build generated from the models
  we ship, the **CPU execution provider** only, **telemetry off** (a build option since 1.29) and 16 KB
  page alignment (since 1.25). The stock AAR (33 MB arm64 library) is not used.
- One ORT native library is shared by `engine:imaging` and `engine:ocr`.
- No GPU, NPU or NNAPI delegates. The XNNPACK execution provider is measured against the default CPU EP in
  spike S4 and adopted only if it is faster.
- **LiteRT and ML Kit are not used in either flavor for v1.0.** `play` ships the same engines as `foss`,
  so both flavors produce the same detection results and the same OCR text layers.
- Models in v1.0: a corner-heatmap detector (DocQuadNet-256 baseline, Apache-2.0 weights, fine-tuned
  in-house), PP-LCNet_x1_0_doc_ori (Apache-2.0) and PP-OCRv5/v6 mobile models (Apache-2.0; Latin bundled,
  other scripts as hash-verified packs). Tesseract 5 (Tesseract4Android) stays an optional download for
  scripts PaddleOCR lacks.
- Session rules: two to four threads; the detector session lives while the camera is open; at most one
  OCR detection and one recognition session are resident; sessions are released in `onTrimMemory`.
- Later models (classifier, embedder, UVDoc dewarp) target ORT too. The LLM runtime (v1.1+) is chosen in
  spike S9 under the same rule: LiteRT-LM qualifies for `foss` only if it can be built without the closed
  GPU accelerator.
- **Fallback** if ORT fails a spike: ncnn (BSD-3), or an all-source LiteRT 1.4.1 build.
- ADR-0003's OSS-first principle, engine interfaces, signed model manifest and "`foss` ships only OSI code
  and weights" rule all stand.

## Consequences
- + `foss`-clean, and one runtime, one model format and one QA matrix for both flavors.
- + Removes the open legal question of shipping ML Kit next to AGPL MuPDF, because v1.0 doesn't need
  ML Kit at all.
- + A proven F-Droid precedent for the same runtime and similar models.
- − CPU only, so there is no accelerator headroom. The detector can't run on every frame (about 54 ms per
  pass on a Pixel 7a), so it runs at 10–15 Hz with tracking between passes (ADR-0012).
- − We own the from-source build and the operator list, which must be regenerated whenever a model
  changes. CI fails if a shipped model needs an operator the build lacks.
- − The OCR time estimate is 2–5 s per dense page on the reference CPUs, against the PRD's 1.5 s budget
  (NFR-PERF-005). Spike S3 measures it.
- Follow-up: spikes S3, S4, S8, S15 and S16.

## Alternatives considered
- **LiteRT 2.x with the GPU delegate:** the Maven package carries a closed accelerator (`foss` blocker),
  and it brings no speed gain for these model sizes.
- **ML Kit (`play` only):** proprietary, needs Play services, lacks Cyrillic, Greek and Arabic, and would
  make the two flavors produce different results.
- **Paddle Lite:** last release v2.14-rc (July 2024); its prebuilt `.so` was flagged as an F-Droid
  violation in another app.
- **ncnn:** BSD-3 and fast on CPU, but models need conversion. Kept as the fallback.
- **Stock ONNX Runtime AAR:** 33 MB arm64 library, and telemetry is not compiled out.

## Amendment, 2026-10-08 (M1 Phase 1.3)

- **The page detector is our own, trained on synthetic data.** The published corner networks are either research-only
  in their training data or have no weight licence; see `docs/models.md`. `page_corners_v1` is 412 K parameters, takes the
  camera's Y plane at 192 px, and does its soft-argmax inside the graph.
- **One runtime module.** `engine:ml:onnx` owns the environment, the per-tier thread policy (1, 2, 3 intra-op threads),
  the SHA-256 check before a session opens, and release on memory trim. A model that fails its hash degrades to the
  classic detector with the reason logged.
- **The runtime is the published Android AAR, not a minimal build from source.** ADR-0013 prefers a reduced-operator build;
  that is a release-size optimisation (NFR-SIZE-001) and is deferred to Phase 1.26 with the other size work. The model uses
  only Conv, Relu, Add, Resize, Softmax, ReduceSum and Gemm, so the reduced build is a configuration, not a redesign.
- **Tracking is pure Kotlin.** A pyramidal Lucas-Kanade tracker over four 15-pixel windows costs less than the pyramid copy
  a native library would also need, so OpenCV is not a dependency of this phase (it returns in 1.18, which needs
  `findHomography` for stitching).
