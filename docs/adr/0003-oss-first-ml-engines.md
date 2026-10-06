# 0003. OSS-first OCR/ML engines behind pluggable interfaces

- Status: Accepted; partly superseded by [0009](0009-onnx-runtime-ml.md) (runtime and `play`
  accelerators); amended 2026-10-06
- Date: 2026-10-05
- Related: ARD §8 Imaging pipeline, ARD §12 OCR/ML/AI; ADR-0006

## Context
OCR, document detection, classification, extraction, translation, embeddings and GenAI are core to the
product. Google ML Kit and Gemini Nano are fast and good, but they are proprietary. They cannot ship in
an F-Droid build, and linking them with AGPL code is legally grey. We also want privacy: on-device by
default.

## Decision
- Every ML capability sits behind a Kotlin interface in `engine:*` modules (`OcrEngine`, `LayoutEngine`,
  `TableEngine`, `DocDetector`, `Classifier`, `Extractor`, `Embedder`, `Translator`, `LlmGateway`).
- **Default implementations are open source:**
  - OCR: PaddleOCR PP-OCR mobile models on **LiteRT** (primary), with **Tesseract 5** for the long tail of
    languages.
  - Detection, classification, dewarp and enhancement: our own or Apache/MIT-licensed models on LiteRT,
    plus OpenCV.
  - Barcodes: ZXing-C++.
  - Translation: Bergamot / Firefox Translations models (MPL-2.0; check each model).
  - Embeddings: an MIT/Apache model (multilingual-e5-small or granite-embedding-107m-multilingual) in
    `foss`. EmbeddingGemma (Gemma Terms) is optional, in `play` only.
  - Generative: LiteRT-LM running Apache-2.0 models (Qwen3 small models; Gemma 4 E2B on flagship tiers
    once its license is confirmed). **Background jobs never depend on Gemini Nano**, which runs only in
    the foreground and has quotas.
  - **Rule of thumb:** `foss` ships only OSI-licensed code *and* model weights.
- **Proprietary accelerators** (ML Kit, Gemini Nano via ML Kit GenAI) exist only in the `play` flavor
  source set, are selected at runtime by capability, and must never be required for a P0 feature.
- An engine-selection policy picks the implementation per script, device capability and user preference,
  driven by benchmarks.
- Models are listed in a signed manifest (id, version, sha256, license, size). Large models are
  downloaded on demand and every download is recorded in the egress log.

## Consequences
- + An F-Droid-eligible app. Licensing stays clean. Users can choose the engine. Engines can be swapped as better open models appear.
- + Hash-verified, versioned models enable reproducible OCR results and re-processing.
- − More integration work than calling ML Kit, and OSS OCR quality must be benchmarked (Phase-0 spike S3).
- − We own model packaging and delivery (GitHub Releases for `foss`, Play Asset Delivery for `play`).

## Alternatives considered
- **ML Kit everywhere:** fastest path, but blocks F-Droid and conflicts with AGPL hygiene.
- **Cloud OCR (Google Vision, Azure, AWS):** best quality, but violates offline-first and privacy defaults, and costs money per page.
- **Tesseract only:** mature and broad, but slower and weaker on photos than PP-OCR mobile models.

## Amendment (2026-10-06)
[ADR-0009](0009-onnx-runtime-ml.md) replaces the runtime parts of this decision:
- **ONNX Runtime 1.30.0** (from source, reduced operators, CPU execution provider, telemetry off) runs the
  detector, page orientation and OCR in **both flavors**. LiteRT is not used in v1.0, because its 2.x
  package bundles a closed-source GPU accelerator.
- **ML Kit and Gemini Nano are not used in either flavor for v1.0.** `play` ships the same engines as
  `foss`. Any later `play`-only accelerator still needs the license review described here.
- Barcodes use the **zxing-cpp 3.1.1** Android wrapper in both flavors ([ADR-0012](0012-camera-capture-pipeline.md)).
- The generative runtime (LiteRT-LM or an alternative) is decided in spike S9, under the same `foss` rule.
- Model packs are hosted on GitHub Releases for both flavors; Play Asset Delivery is optional for `play`.

Everything else stands: the OSS-first principle, the engine interfaces, the signed model manifest, and
"`foss` ships only OSI-licensed code and model weights".
