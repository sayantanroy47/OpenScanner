# On-device OCR engines for OpenScanner (Android, foss + play flavors), state as of October 2026

Research date: 2026-10-06. Release dates below come from the GitHub Releases API (published_at) unless stated otherwise. "Inference" bullets are the researcher's reasoning, not sourced facts.

## 1. PaddleOCR: latest PP-OCR version, mobile models, languages, accuracy, size, and Android runtimes/ports

### Takeaway
The newest PaddleOCR is **v3.7.0 (2026-06-11)**, which introduced **PP-OCRv6** (tiny 1.5M / small / medium 34.5M parameters). PP-OCRv6 covers only Chinese, Japanese, English and 46 Latin-script languages, so Cyrillic, Greek, Arabic, Devanagari, Tamil, Telugu, Thai and Korean still rely on the **PP-OCRv5 multilingual mobile recognizers** (7.5 to 14 MB each). All of these are Apache-2.0, code and weights. Paddle Lite is effectively stalled: its last release is v2.14-rc from July 2024, and it ships prebuilt `.so` files that F-Droid rejects. The proven F-Droid path is to export the models to ONNX and run them on **ONNX Runtime built from source**. MakeACopy on F-Droid does exactly this.

### Cited Findings
**Releases and versions**
- PaddleOCR release timeline: v3.7.0 2026-06-11 (PP-OCRv6), v3.6.0 2026-05-28 (PaddleOCR-VL-1.6, 96.33% on OmniDocBench v1.6), v3.5.0 2026-04-21 (PaddleOCR.js browser SDK running PP-OCRv5, Transformers backend), v3.4.1 2026-04-14 (llama-cpp-server backend for PaddleOCR-VL), v3.4.0 2026-01-29 (PaddleOCR-VL-1.5, 94.5% on OmniDocBench v1.5), v3.3.0 2025-10-16 (PaddleOCR-VL 0.9B, 109 languages, plus PP-OCRv5 multilingual models for Cyrillic, Arabic, Devanagari, Telugu and Tamil), v3.2.0 2025-08-21 (PP-OCRv5 English +11%, Thai 82.68%, Greek 89.28%), v3.1.0 2025-06-29 (PP-OCRv5 multilingual recognition across 37 languages) — [PaddleOCR Releases](https://github.com/PaddlePaddle/PaddleOCR/releases); [PaddleOCR update log](https://paddlepaddle.github.io/PaddleOCR/main/en/update/update.html)
- PP-OCRv6 paper ("PP-OCRv6: From 1.5M to 34.5M Parameters, Surpassing Billion-Scale VLMs on OCR Tasks"), submitted 2026-06-11. It reports recognition accuracy of 83.2% and detection Hmean of 86.2%, which is +5.1 and +4.6 points over PP-OCRv5_server. It also reports 3.9x faster inference than PP-OCRv5_mobile on an Intel Xeon CPU, and that PP-OCRv6 beats Qwen3-VL-235B, GPT-5.5 and Gemini-3.1-Pro, **on in-house benchmarks** — [arXiv 2606.13108](https://arxiv.org/abs/2606.13108)
- The PP-OCRv6 architecture uses an LCNetV4 MetaFormer-style backbone with structural reparameterization, a RepLKFPN detection neck and an EncoderWithLightSVTR recognition neck. Tiers are tiny (edge/IoT), small (mobile/desktop) and medium (server) — [PP-OCRv6 docs](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html)
- **Conflict on the small tier's parameter count.** Search snippets (Zenodo/aiweekly) say "tiny 1.5M, small 7.7M, medium 34.5M", while the official docs page as fetched said only "~10M (exact count not specified)" — [PP-OCRv6 docs](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html); [aiweekly summary](https://aiweekly.co/alerts/paddlepaddles-pp-ocrv6-beats-billion-scale-vlms-at-ocr)

**PP-OCRv6 languages, accuracy, size and latency**
- PP-OCRv6 language coverage: "medium/small tiers support 50 languages with a single unified model, including Simplified Chinese, Traditional Chinese, English, Japanese, and 46 Latin-script languages (tiny supports 49, excluding Japanese)". The dictionary was extended with about 200 diacritical characters. The docs list no non-Latin, non-CJK PP-OCRv6 recognizers — [PP-OCRv6 docs](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html)
- PP-OCRv6 detection Hmean and size: tiny 80.6% (1.9 MB), small 84.1% (9.6 MB), medium 86.2% (59.4 MB). These figures are marked "*" as measured on an *internal multilingual dataset*, while the PP-OCRv5/v4 numbers come from a different "general evaluation set" — [Text detection module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_detection.html)
- PP-OCRv6 recognition accuracy and size: tiny 73.5% (4.4 MB), small 81.3% (20.4 MB), medium 83.2% (73.3 MB), all on the internal set — [Text recognition module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_recognition.html)
- Hugging Face file sizes match: PP-OCRv6_small_det params file is 9.8 MB, PP-OCRv6_small_rec is 21.1 MB and PP-OCRv6_tiny_det is 1.7 MB. The weights are licensed apache-2.0 (repos created 2026-06-10/11) — [HF PP-OCRv6_small_rec](https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec); [HF PP-OCRv6_tiny_rec](https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec)
- PP-OCRv6 end-to-end latency, in seconds per image:

  | Hardware | Medium | Small | Tiny |
  |---|---|---|---|
  | NVIDIA A100 | 0.29 | 0.25 | 0.13 |
  | Intel Xeon (OpenVINO) | 1.40 | 0.59 | 0.20 |
  | **Apple M4 (ONNX Runtime)** | 5.55 | 1.29 | 0.35 |

  The docs give no mobile-phone timings — [PP-OCRv6 docs](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html)

**PP-OCRv5 models**
- PP-OCRv5_mobile has "merely 5 million parameters". Detection is DB with a PP-LCNetV3 backbone, large-kernel PAN and RSE-FPN. Recognition is SVTR_LCNet with GTC (CTC-guided) training. It was trained on 22.6M curated samples (paper dated 2026-03-25) — [arXiv 2603.24373](https://arxiv.org/html/2603.24373v1)
- PP-OCRv5 detection: PP-OCRv5_mobile_det reaches 79.0 Hmean at 4.7 MB, with CPU time 57.77/28.15 ms (standard/high-performance mode). PP-OCRv5_server_det reaches 83.8 at 84.3 MB with CPU time 383 ms. Timings are on an Intel Xeon Gold 6271C and an NVIDIA T4 — [Text detection module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_detection.html)
- PP-OCRv5 recognizers, from the official table:

  | Model | Accuracy | Size | Coverage |
  |---|---|---|---|
  | PP-OCRv5_mobile_rec | 81.29% | 16 MB | zh-Hans, zh-Hant, en, ja (CPU 21.2/5.32 ms) |
  | PP-OCRv5_server_rec | 86.38% | 81 MB | zh-Hans, zh-Hant, en, ja |
  | korean_PP-OCRv5_mobile_rec | 88.0% | 14 MB | Korean |
  | latin_PP-OCRv5_mobile_rec | 84.7% | 14 MB | Latin alphabets |
  | eslav_PP-OCRv5_mobile_rec | 81.6% | 14 MB | East Slavic |
  | cyrillic_PP-OCRv5_mobile_rec | 80.27% | 7.7 MB | Cyrillic |
  | el_PP-OCRv5_mobile_rec | 89.28% | 7.5 MB | Greek |
  | arabic_PP-OCRv5_mobile_rec | 81.27% | 7.6 MB | Arabic |
  | devanagari_PP-OCRv5_mobile_rec | 84.96% | 7.5 MB | Devanagari: Hindi, Sanskrit |
  | ta_PP-OCRv5_mobile_rec | 94.2% | 7.5 MB | Tamil |
  | te_PP-OCRv5_mobile_rec | 87.65% | 7.5 MB | Telugu |
  | th_PP-OCRv5_mobile_rec | 82.68% | 7.5 MB | Thai |

  Kannada exists only as the older ka_PP-OCRv3_mobile_rec (96.96%, 17.4 MB). The older japanese_PP-OCRv3 (45.69%) and korean_PP-OCRv3 (60.21%) score far lower than PP-OCRv5 — [Text recognition module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_recognition.html)
- HF file sizes: PP-OCRv5_mobile_rec params file is 16.5 MB, korean_PP-OCRv5_mobile_rec is 13.3 MB and arabic_PP-OCRv5_mobile_rec is 7.9 MB. All are apache-2.0 — [HF PP-OCRv5_mobile_rec](https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec); [HF arabic_PP-OCRv5_mobile_rec](https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec)
- Orientation models, all apache-2.0: PP-LCNet_x0_25_textline_ori is about 0.99 MB, PP-LCNet_x1_0_textline_ori about 6.7 MB, and the whole-page PP-LCNet_x1_0_doc_ori about 6.75 MB — [HF PP-LCNet_x0_25_textline_ori](https://huggingface.co/PaddlePaddle/PP-LCNet_x0_25_textline_ori); [HF PP-LCNet_x1_0_doc_ori](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori)

**Layout analysis (PP-StructureV3 components)**
- Layout detection models:
  - PP-DocLayout-S: 23 classes, 70.9 mAP, 4.83 MB, CPU 18.5 ms.
  - PP-DocLayout-M: 75.2 mAP, 22.6 MB, CPU 43.4 ms.
  - PP-DocLayout-L: 90.4 mAP, 123.8 MB, CPU 503 ms.
  - PP-DocLayout_plus-L: 20 classes, 83.2 mAP, 126 MB.

  The layout module page says nothing about reading order — [Layout detection module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/layout_detection.html)

**Android runtimes**
- Paddle Lite's last release is **v2.14-rc (2024-07-19)**, with v2.13-rc in 2023-03 and v2.12 in 2022-11. The repo was last pushed 2026-04-27 and is not archived — [Paddle-Lite releases](https://github.com/PaddlePaddle/Paddle-Lite/releases)
- F-Droid blocker: the FPInk app bundles a prebuilt Paddle Lite `libpaddle_light_api_shared.so`. The issue states this violates F-Droid's requirement for "source compilation or an accepted trusted binary source". Proposed fixes were to rebuild Paddle Lite from pinned source, convert PP-OCRv5 to ONNX and use ONNX Runtime Mobile (MIT), or switch to Tesseract. The issue was opened 2026-09-22 and closed by PR #29 — [MaxDac/fpink #27](https://github.com/MaxDac/fpink/issues/27)
- Runtime release status:
  - ONNX Runtime: v1.30.0 on 2026-09-10 (patch v1.28.3 on 2026-10-02) — [onnxruntime releases](https://github.com/microsoft/onnxruntime/releases)
  - NCNN: latest prebuilt release 20260526 (2026-05-26), Android included — [ncnn releases](https://github.com/Tencent/ncnn/releases)
  - MNN: 3.6.1 on 2026-07-23 — [MNN releases](https://github.com/alibaba/MNN/releases)

**Existing Android ports**
- nihui/ncnn-android-ppocrv5:
  - Supports PP-OCRv5 mobile and server det/rec.
  - Detection input is 320x320 or 256x256; recognition input is 48x160 or 48x256 (dynamic shapes via modified models).
  - Uses Vulkan, and notes that "most small models run slower on GPU than on CPU".
  - Gives no phone timings. The GitHub API reports **no license** on the repo. Last push 2026-05-27.
  — [ncnn-android-ppocrv5](https://github.com/nihui/ncnn-android-ppocrv5)
- i30mb1/PPOCRv5-Android runs PP-OCRv5 (DBNet + SVTRv2, FP16) on LiteRT with an OpenCL GPU delegate and XNNPACK CPU fallback. It claims a "2-4x speedup over CPU" but names no device. It uses the eslav dictionary and is Apache-2.0 — [PPOCRv5-Android](https://github.com/i30mb1/PPOCRv5-Android)
- RapidOCR v3.9.2 (2026-07-21) is Apache-2.0 for code, with model weights "derive[d] from PaddleOCR" under the same license. Its engines are ONNX Runtime, OpenVINO, MNN, PaddlePaddle, TensorRT and PyTorch, and it has Android/C++/Java/C# implementations — [RapidOCR](https://github.com/RapidAI/RapidOCR)
- RapidOCR's own Android repos are stale: RapidOcrAndroidOnnx was last pushed 2025-04-17, and RapidOcrNcnn 2025-03-25 — [RapidOcrAndroidOnnx](https://github.com/RapidAI/RapidOcrAndroidOnnx); [RapidOcrNcnn](https://github.com/RapidAI/RapidOcrNcnn)
- OnnxOCR (a PaddleOCR rewrite without the Paddle framework) is Apache-2.0, last pushed 2026-06-11 — [OnnxOCR](https://github.com/jingsongliujing/OnnxOCR)

**F-Droid precedent: MakeACopy**
- MakeACopy's F-Droid build (the "paddle flavor") uses "PaddleOCR PP-OCRv5 mobile (det + 8x rec, exported to ORT)" on ONNX Runtime's CPU execution provider via Java bindings.
- It uses a custom operator-stripped ORT build ("XNNPACK and NNAPI are not built in") compiled in CI, and builds OpenCV from source.
- It supports 23 languages, including Chinese, Arabic, Thai, Hindi and Greek.
- A Tesseract4Android 4.9.0 "standard flavor" is offered only via GitHub Releases.
- The searchable PDF text layer is built with Android PdfDocument plus pdfbox-android.
— [MakeACopy README](https://github.com/egdels/makeacopy)
- MakeACopy 4.7.0 was added to F-Droid on 2026-10-04. It requires Android 10+, the per-ABI APK is about 133 MiB, and the listing is labelled "built and signed by the original developer, and guaranteed to correspond" to source (a reproducible build). The listing states "OCR: Offline text recognition using PaddleOCR in the published paddle flavor" — [F-Droid: MakeACopy](https://f-droid.org/en/packages/de.schliweb.makeacopy/)

### Inferences
- For a minSdk 26, 3 GB device, the realistic PaddleOCR stack is PP-OCRv5_mobile_det or PP-OCRv6_small/tiny_det, plus a per-script recognizer and the 1 MB textline-orientation model, all as ONNX on ONNX Runtime (or NCNN/MNN). A Latin-only bundle (det + Latin rec + orientation) would be about 20 to 35 MB of weights.
- PP-OCRv6 numbers are not comparable to PP-OCRv5 numbers because they use different, internal eval sets. Benchmark both on OpenScanner's own photographed-page set before choosing the bundled Latin recognizer: latin_PP-OCRv5_mobile_rec (14 MB) vs PP-OCRv6_small_rec (20.4 MB, also covers CJK/ja) vs PP-OCRv6_tiny_rec (4.4 MB).
- Scaling the Apple M4 + ONNX Runtime figures (small 1.29 s/image, tiny 0.35 s/image) to a Tensor G1 / Exynos 1480-class phone CPU, which is assumed 2 to 4x slower, suggests roughly 2.5 to 5 s per dense A4 page for v6 small and about 1 s for tiny. This is **not measured** and must be validated.
- Paddle Lite should be avoided: release cadence stopped in 2024, it raises the prebuilt-binary F-Droid issue, and there is no PP-OCRv6 mobile guidance. MakeACopy proves that ORT built from source passes F-Droid with PP-OCRv5.

### Gaps
- No official PaddleOCR 3.x Android demo or on-device deployment page was found (the expected docs URL returned 404). No measured PP-OCRv5/v6 latency on a named Android phone (Pixel 6a, Galaxy A55 or similar) was found in any source.
- PP-OCRv5/v6 recognizers for Bengali, Gujarati, Gurmukhi, Hebrew, Georgian, Armenian, Sinhala and other scripts were not found. One search snippet claimed PP-OCRv6 training covered "44 languages across 10 scripts (Arabic, Armenian, Cyrillic, Ethiopic, Georgian, Greek, Hebrew, Latin, Malayalam, Syriac)". This could not be confirmed on the official page, which lists only CJK + Latin for v6.
- No exact parameter count was confirmed for PP-OCRv6 small (7.7M vs "~10M").

## 2. Tesseract: latest 5.x, LSTM models, Android wrappers, mobile speed, photographed-document accuracy, non-Latin scripts

### Takeaway
Tesseract's latest release is **5.5.3 (2026-07-24)**. The standard Android wrapper is **Tesseract4Android 4.9.0 (2025-06-11)**, which bundles Tesseract 5.5.1 and is Apache-2.0. Tesseract is the most F-Droid-proven option, emits native word boxes and hOCR/TSV, and has a built-in searchable-PDF renderer. However, it scores clearly worse on photographed pages than the neural detector+recognizer engines, and public mobile speed data is old and anecdotal.

### Cited Findings
- Tesseract releases:
  - 5.5.3 on 2026-07-24: memory-safety fixes in `.traineddata` deserialization, integer-overflow fixes in LSTM Convolve/Reconfig, and a PAGE XML fix.
  - 5.5.2 on 2025-12-26.
  - 5.5.1 on 2025-05-25.
  - 5.5.0 on 2024-11-10.

  Note: the release-page scrape mislabelled the years; the API dates above are authoritative — [Tesseract releases](https://github.com/tesseract-ocr/tesseract/releases)
- Tesseract4Android: latest 4.9.0 (2025-06-11; 4.8.0 2024-12-01). It bundles Tesseract 5.5.1, Leptonica 1.85.0, libjpeg v9f and libpng 1.6.48, is Apache-2.0 with minSdk 21, and is available via JitPack as `cz.adaptech.tesseract4android:tesseract4android(-openmp):4.9.0`. The OpenMP variant "provides better performance on multi-core processors when using only single instance", while the standard variant is best "when using multiple Tesseract instances in parallel". The repo was last pushed 2026-02-05 — [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android); [releases](https://github.com/adaptech-cz/Tesseract4Android/releases)
- tessdata_fast is an "8-bit integer" speed/accuracy compromise and cannot be fine-tuned. It includes script models: Latin (all Latin languages except Vietnamese), Devanagari (Hindi, Sanskrit, Marathi, Nepali, English), plus Vietnamese and Fraktur. It is Apache-2.0 and was last pushed 2024-08-01; tessdata_best was last pushed 2024-03-09 — [tessdata_fast](https://github.com/tesseract-ocr/tessdata_fast); [tessdata_best](https://github.com/tesseract-ocr/tessdata_best)
- Output formats: Tesseract creates "a pdf with the image and a separate searchable text layer". It also produces hOCR with word `bbox` and TSV with page/block/paragraph/line/word levels plus left/top/width/height/conf. `osd.traineddata` provides orientation and script detection — [tessdoc Command-Line Usage](https://tesseract-ocr.github.io/tessdoc/Command-Line-Usage.html)
- Mobile speed, old data only:
  - A 2019 Tesseract4Android discussion (Tesseract 4, no OpenMP, device unspecified) measured about 2 min for a 3.1 MB photo and 1 min 40 s for a 0.9 MB photo, at 16% CPU use.
  - The maintainer advised that dot products are "not HW accelerated on Android", that Tesseract 5's NEON support makes it about 30% faster with tessdata_fast and 40% faster with standard tessdata, to reuse TessBaseAPI instances, and to enable OpenMP.

  — [Tesseract4Android discussion #20](https://github.com/adaptech-cz/Tesseract4Android/discussions/20)
- Accuracy on photographed receipts (vendor benchmark on SROIE 2019, 361 receipts, steady-state latency):

  | Engine | CER | WER | p50 latency |
  |---|---|---|---|
  | Tesseract 5.3.4 (CPU) | 0.335 | 0.559 | 671 ms |
  | PaddleOCR 3.7.0 | 0.204 | 0.326 | 297 ms |
  | docTR v1.0.1 | 0.197 | 0.320 | 109 ms |

  PaddleOCR and docTR ran on an RTX 4090 — [ImageToTable benchmark (2026-08-18)](https://imagetotable.ai/references/traditional-ocr-vs-document-parsing-vlm)
- F-Droid OCR category apps based on Tesseract include "OCR" ("based on Tesseract 5") and "OCR (Tesseract)" (via Intents). Others in the category are MakeACopy, FairScan, Glyfen, Offline Translator, Image Toolbox, Seeneva and Kaku — [F-Droid OCR category](https://f-droid.org/en/categories/ocr/)
- SubhamTyagi/android-ocr (Tesseract-based, Apache-2.0) was last pushed 2026-08-06 — [android-ocr](https://github.com/SubhamTyagi/android-ocr)

### Inferences
- Tesseract is the best fallback for scripts PaddleOCR lacks, such as Bengali, Hebrew, Georgian, Armenian, Gujarati and Sinhala. It has also been on F-Droid for years, and its result iterator gives exact word boxes and confidences.
- Tesseract's weaker performance on camera photos (CER roughly 1.6x PaddleOCR's on SROIE) and its need for good binarization and deskew make it a poor primary engine for a camera-first scanner. Since OpenScanner already dewarps and enhances pages, its scans will look more like flatbed output, which narrows the gap.

### Gaps
- No 2025–2026 measurement of Tesseract 5.5 per-page time on a named Android phone was found.
- No public CER for Tesseract on non-Latin photographed documents (Arabic, Devanagari, CJK) was found. Tesseract is absent from the OmniDocBench component-level OCR table.
- No Tesseract4Android release bundling Tesseract 5.5.2 or 5.5.3 exists as of the API check (latest is 4.9.0, which bundles 5.5.1).

## 3. Google ML Kit Text Recognition v2 (play flavor) and newer Google on-device OCR

### Takeaway
ML Kit Text Recognition v2 is stable but unchanged. The latest artifacts are **16.0.1 (bundled) and 19.0.1 (play-services)**, with no new text-recognition release in 2025–2026. It covers **only Latin, Chinese, Devanagari, Japanese and Korean**: no Cyrillic, Greek, Arabic, Hebrew, Thai, Bengali or Tamil. That alone means ML Kit cannot satisfy OpenScanner's script list even in the play flavor. Gemini Nano / ML Kit GenAI is not an option: it is unsupported on Pixel 6a and Galaxy A55 class devices, and inference is allowed only when the app is the top foreground app, which rules out background OCR.

### Cited Findings
- Artifacts:

  | Script | Bundled | Unbundled (play-services) |
  |---|---|---|
  | Latin | `com.google.mlkit:text-recognition` | `com.google.android.gms:play-services-mlkit-text-recognition` |
  | Chinese | `-chinese` | `-chinese` |
  | Devanagari | `-devanagari` | `-devanagari` |
  | Japanese | `-japanese` | `-japanese` |
  | Korean | `-korean` | `-korean` |

  Versions are 16.0.1 bundled and 19.0.1 unbundled, with minSdk 23. Bundled adds "about 4 MB size increase per script per architecture"; unbundled adds about 260 KB per script per architecture, with the model downloaded dynamically.

  Output hierarchy is Text, then TextBlocks, then Lines, then Elements (words), then Symbols, each with bounding box, corner points, rotation and confidence. Characters should be at least 16x16 px, with no accuracy benefit above 24x24 px — [ML Kit TR v2 Android](https://developers.google.com/ml-kit/vision/text-recognition/v2/android)
- Supported scripts are Latin, Chinese (Hans/Hant), Devanagari (Hindi, Marathi, Nepali, Sanskrit), Japanese and Korean. Cyrillic, Greek, Arabic, Hebrew, Thai, Bengali and Tamil are absent, and no automatic language-detection output is documented — [ML Kit TR v2 languages](https://developers.google.com/ml-kit/vision/text-recognition/v2/languages)
- Release notes show no new Text Recognition v2 release in 2025–2026. Other entries:
  - Document Scanner 16.0.0 went GA on 2025-09-29.
  - GenAI APIs (Image Description, Proofreading, Rewriting, Summarization) 1.0.0-beta1 shipped 2025-05-14.
  - Prompt API 1.0.0-alpha1 (multimodal) shipped 2025-10-29.
  - Prompt API updates in 2026: model selection on 2026-04-02, structured output/system instructions/thinking mode on 2026-07-14, and Gemini Nano v4 fixes on 2026-07-21.

  — [ML Kit release notes](https://developers.google.com/ml-kit/release-notes)
- ML Kit GenAI device support:
  - The Prompt API (multimodal) and Image Description are Beta and run on AICore with Gemini Nano (nano-v2/v3/v4).
  - Supported devices include Pixel 9/10/11, Galaxy S25/S26, Z Fold/Flip, OnePlus 13/15, Xiaomi 15 and others. **Pixel 6a and Galaxy A55 are not listed.**
  - "Inference is permitted only when the app is the top foreground application", with per-app inference and battery quotas.
  - OCR is not a stated use case.

  — [ML Kit GenAI](https://developers.google.com/ml-kit/genai)
- Another Android project planned to use "bundled ML Kit Latin with the data-transport upload service removed". This implies ML Kit pulls in a Google data-transport (telemetry) component that privacy-focused apps strip out (issue dated 2026-10-06; no benchmark results yet) — [ovrly issue #103](https://github.com/natnael-solomon/ovrly/issues/103)
- On a food-packaging multilingual benchmark (14 languages, 50 real + 993 synthetic images), the reported F1 scores were docTR 0.193, ML Kit 0.180 and EasyOCR 0.167, and "all fail on Japanese (F1=0.000)" (submitted 2026-02-19) — [HalalBench arXiv 2604.22754](https://arxiv.org/abs/2604.22754)

### Inferences
- In the play flavor, ML Kit could at most serve as an optional fast path for Latin, CJK and Devanagari. Cyrillic, Greek and Arabic would still need the PaddleOCR packs, so a single PaddleOCR-on-ORT engine for both flavors gives consistent results, one test suite and identical PDF text layers. ML Kit is closed-source and Play-dependent in its unbundled mode.
- Gemini Nano is unusable for automatic background OCR because of the foreground-only rule and the missing reference devices.

### Gaps
- No published CER/WER or per-page latency for ML Kit TR v2 on a named device in 2025–2026 was found.
- No evidence was found of a newer dedicated Google on-device OCR model beyond TR v2 and the GenAI Prompt API.

## 4. Other open engines and small VLM OCR models: licenses and feasibility on 3–4 GB Android phones

### Takeaway
Among classic engines, **docTR (Apache-2.0, word-level detection, ONNX export)** is the only strong alternative to PaddleOCR. EasyOCR and MMOCR are slowing or stale. Surya's weights are under a field-of-use-restricted OpenRAIL license and therefore **fail the foss criterion**. Small document VLMs have permissive weights, apart from Surya/Chandra (OpenRAIL) and MinerU2.5 (AGPL):
- PaddleOCR-VL-1.6 0.96B (Apache-2.0)
- granite-docling-258M (Apache-2.0)
- SmolDocling-256M (CDLA-Permissive-2.0)
- GLM-OCR (MIT)
- Florence-2 (MIT)
- DeepSeek-OCR (MIT)
- dots.ocr (~3B, MIT)
- MinerU2.5 (AGPL-3.0)

They top OmniDocBench, but no measured Android latency was found, and desktop numbers imply they are far too slow for automatic background OCR of every page on 3 GB phones.

### Cited Findings
**Classic engines**
- docTR v1.1.0 (2026-08-21) is Apache-2.0 and actively pushed (2026-10-05). It offers mobile architectures (db_mobilenet_v3_large detection at 1024x1024; crnn_mobilenet_v3_small/large, PARSeq and VIPTR-tiny recognition), **word-level** detection and recognition, and ONNX export — [docTR models](https://mindee.github.io/doctr/latest/modules/models.html); [docTR releases](https://github.com/mindee/doctr/releases)
- EasyOCR (Apache-2.0, "80+ languages") was last pushed 2025-12-05. MMOCR (Apache-2.0) was last pushed 2024-11-27, so it is stale — [EasyOCR](https://github.com/JaidedAI/EasyOCR); [MMOCR](https://github.com/open-mmlab/mmocr)

**Surya**
- Surya v0.22.1 (2026-07-20; Surya OCR 2 arrived in v0.20.0 on 2026-05-27) is a 650M-parameter VLM supporting 90+ languages, scoring 83.3% on olmOCR-bench and 87.2% on an internal 91-language set.
- Throughput is 5 pages/s on an RTX 5090 but **0.108 pages/s on Apple Silicon via llama.cpp Metal**, at about 2,400 tokens per page.
- Code is Apache-2.0, but weights are under a "modified AI Pubs Open Rail-M" license, free only for research, personal use and startups under $5M; commercial use needs a Datalab license.
- It returns layout classes and per-block reading order.

  — [Surya](https://github.com/datalab-to/surya); HF license tag "openrail": [surya-ocr-2](https://huggingface.co/datalab-to/surya-ocr-2)

**VLM licenses and sizes (Hugging Face API)**

| Model | Weights license | Notes |
|---|---|---|
| PaddleOCR-VL-1.6 | apache-2.0 | 958.6M params |
| granite-docling-258M | apache-2.0 | |
| SmolDocling-256M-preview | cdla-permissive-2.0 | |
| dots.ocr (now dots-studio/dots.ocr) | mit | ~3.04B params |
| olmOCR-2-7B-1025 | apache-2.0 | 7B |
| GOT-OCR2_0 | apache-2.0 on HF | GitHub code repo has no license |
| Florence-2 base/large | mit | |
| DeepSeek-OCR | mit | |
| GLM-OCR | mit | |
| MinerU2.5-2509-1.2B | **agpl-3.0** | |
| chandra | openrail | |

Sources: [PaddleOCR-VL-1.6](https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.6), [granite-docling](https://huggingface.co/ibm-granite/granite-docling-258M), [SmolDocling](https://huggingface.co/docling-project/SmolDocling-256M-preview), [dots.ocr](https://huggingface.co/dots-studio/dots.ocr), [olmOCR-2](https://huggingface.co/allenai/olmOCR-2-7B-1025), [GOT-OCR2_0](https://huggingface.co/stepfun-ai/GOT-OCR2_0) and [GOT-OCR2.0 GitHub](https://github.com/Ucas-HaoranWei/GOT-OCR2.0), [Florence-2](https://huggingface.co/microsoft/Florence-2-base), [DeepSeek-OCR](https://huggingface.co/deepseek-ai/DeepSeek-OCR), [GLM-OCR](https://huggingface.co/zai-org/GLM-OCR), [MinerU2.5](https://huggingface.co/opendatalab/MinerU2.5-2509-1.2B), [chandra](https://huggingface.co/datalab-to/chandra)

**On-device runtimes for PaddleOCR-VL**
- llama.cpp support for the PaddleOCR-VL-1.5 VLM component was added on 2026-03-06 (per the model card), and an official PaddleOCR-VL-1.6-GGUF repo exists — [HF PaddleOCR-VL-1.5](https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.5); [HF PaddleOCR-VL-1.6-GGUF](https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.6-GGUF)
- A secondary blog claims PaddleOCR-VL runs "under 1GB" with the Q4_K_M language model at about 300 MB, and gives desktop-GPU timings only. This is unverified — [insiderllm guide](https://insiderllm.com/guides/paddleocr-vl-local-document-ocr/)

**OmniDocBench v1.6 (April 2026, 1,651 pages) end-to-end Overall scores**

| Model | Type | Overall | Text edit distance | Params |
|---|---|---|---|---|
| TeleOCR | Specialized VLM | 96.91 | | 1.2B |
| OvisOCR2 | Specialized VLM | 96.47 | | 0.8B |
| PaddleOCR-VL-1.6 | Specialized VLM | 96.34 | 0.0326 | 0.9B |
| MinerU2.5-Pro | Specialized VLM | 95.75 | | 1.2B |
| GLM-OCR | Specialized VLM | 95.22 | | 0.9B |
| Gemini 3 Pro | General VLM | 92.91 | | |
| GPT-5.2 | General VLM | 86.59 | | |
| MinerU-Pipeline | Pipeline | 86.47 | | |
| Marker | Pipeline | 78.44 | | |

— [OmniDocBench](https://github.com/opendatalab/OmniDocBench)

### Inferences
- Surya OCR 2 manages about 9 s/page on Apple Silicon GPU, and these models emit about 2,400 tokens per page. A 0.26 to 1B VLM on a Tensor G1 / Exynos 1480 phone, which has far lower memory bandwidth, would likely take tens of seconds to minutes per page and drain the battery. This is an estimate, not a measurement.
- A 0.9B model at Q4 plus its vision encoder and KV cache would probably fit in 1 to 1.5 GB. That is risky alongside camera, image processing and the UI on a 3 GB device, where Android low-memory-killer pressure is high.
- VLMs are therefore unsuitable as the automatic per-page engine on the reference devices. At most they could be an opt-in "deep parse" (tables, formulas, reading order) on 8 GB+ phones in a later release.
- If a VLM is ever added to foss, PaddleOCR-VL-1.6 and granite-docling (Apache-2.0) are the cleanest licenses. MinerU2.5's AGPL-3.0 is actually compatible with OpenScanner's AGPL-3.0, but it is unsuitable for a permissively licensed component.
- docTR's word-level detector is attractive for PDF text layers, but its vocabularies and multilingual coverage beyond Latin are less proven than PaddleOCR's per-script models.

### Gaps
- No measured Android-phone latency or peak RAM was found for any document VLM (PaddleOCR-VL, granite-docling, SmolDocling, Florence-2, GOT-OCR2).
- It was not verified whether docTR ships pretrained non-Latin recognizers (Arabic/Cyrillic/CJK); the docs mention vocabularies but give no accuracy tables.
- Surya's revenue/funding threshold ($5M as fetched) could not be cross-checked against the LICENSE file text.

## 5. Script/language detection: open approaches and licenses

### Takeaway
No ready-made, openly licensed, *image-based* script-ID model suited to Android was found. Practical options:
- Tesseract OSD (Apache-2.0).
- A tiny PP-LCNet-style script classifier trained in-house, using the same recipe as the 1 MB textline-orientation model.
- Running a "probe" recognizer and checking the Unicode scripts and confidence of its output.

For language ID on the recognized text, **fastText lid.176.ftz (917 KB, 176 languages)** is the practical choice, but its weights are **CC-BY-SA-3.0**. GlotLID (Apache-2.0) is 1.69 GB, too large for mobile. CLD3 and fastText are archived.

### Cited Findings
- fastText language ID: lid.176.bin is 126 MB and lid.176.ftz is 917 KB, both covering 176 languages under **CC-BY-SA 3.0**. They were trained on Wikipedia, Tatoeba and SETimes and expect UTF-8 input — [fastText language identification](https://fasttext.cc/docs/en/language-identification.html)
- The fastText repo was archived on 2024-03-22 (MIT) — [facebookresearch/fastText](https://github.com/facebookresearch/fastText)
- GlotLID v3 has 2,102 labels as ISO 639-3 + script codes (for example `eng_Latn`) and is a fastText model. Its model card says "Apache License, Version 2.0 plus notices", but the HF API license tag is "other". `model.bin` (v3) is **1,687,094,687 bytes (about 1.69 GB)** — [HF cis-lmu/glotlid](https://huggingface.co/cis-lmu/glotlid); [GlotLID GitHub](https://github.com/cisnlp/GlotLID)
- Google CLD3 is archived (last push 2023-05-24), Apache-2.0 — [google/cld3](https://github.com/google/cld3)
- Lingua (Rust, Apache-2.0) is actively maintained (pushed 2026-10-05) and describes itself as "most accurate ... suitable for short text" — [lingua-rs](https://github.com/pemistahl/lingua-rs)
- Tesseract ships `osd.traineddata` for orientation and script detection — [tessdoc Command-Line Usage](https://tesseract-ocr.github.io/tessdoc/Command-Line-Usage.html)
- ML Kit TR v2 documents no automatic language detection, and its recognizers are chosen per script by the caller — [ML Kit TR v2 languages](https://developers.google.com/ml-kit/vision/text-recognition/v2/languages)

### Inferences
- Suggested pipeline:
  1. Run detection once.
  2. Classify a sample of line crops by script (Tesseract OSD on the page, or a custom about 1 MB classifier on crops).
  3. Route each line to the matching installed recognizer pack.
  4. If no pack is installed, prompt to download, falling back to the Latin result.
  5. Then run lid.176.ftz on the recognized text to set PDF `/Lang` and search tokenization.
- CC-BY-SA-3.0 is an open license and is generally accepted by F-Droid for data assets. Its share-alike terms apply to the model file, not the AGPL app code, but this should be flagged for legal review.
- A custom script classifier would need its own training data. Synthetic text rendered with OFL fonts (Noto) keeps the weights cleanly licensed.

### Gaps
- No published accuracy figures for Tesseract OSD script detection on photographed documents were found.
- No open, mobile-sized image script-ID model with permissive weights was found in searches.

## 6. Benchmarks comparing engines on photographed documents

### Takeaway
Independent benchmarks with photographed documents and classic mobile-class engines are scarce. The best available numbers are:
- **PaddleOCR leads Tesseract** on OmniDocBench text blocks and on SROIE receipts.
- docTR is roughly tied with PaddleOCR on English receipts.
- The PaddleOCR-VL family leads end-to-end document parsing.

Most numbers come from vendor or in-house evaluations and should be re-measured on OpenScanner's own photographed-page corpus.

### Cited Findings
- PP-OCRv5 on OmniDocBench text recognition (normalized edit distance, lower is better):

  | Model | All | EN | ZH | Mixed |
  |---|---|---|---|---|
  | PP-OCRv5 | 0.067 | 0.058 | 0.076 | 0.103 |
  | GPT-4o | 0.122 | 0.020 | 0.224 | 0.125 |
  | InternVL2-76B | 0.115 | | | |
  | Qwen2-VL-72B | 0.173 | | | |

  Rotated-text results are Rotate90 0.012 and Rotate270 0.139 — [PP-OCRv5 paper](https://arxiv.org/html/2603.24373v1)
- OmniDocBench v1.6 component-level OCR (edit distance):

  | Engine | EN | ZH | Mixed |
  |---|---|---|---|
  | PaddleOCR | 0.071 | 0.055 | 0.118 |
  | OpenOCR | 0.070 | 0.068 | 0.106 |
  | Surya | 0.057 | 0.123 | 0.164 |

  — [OmniDocBench](https://github.com/opendatalab/OmniDocBench)
- SROIE 2019 (361 English receipts), vendor ImageToTable, last reviewed 2026-08-18, on an RTX 4090 with Tesseract on CPU:

  | Engine | CER | WER |
  |---|---|---|
  | Surya2 0.22.1 | 0.191 | 0.274 |
  | docTR v1.0.1 | 0.197 | 0.320 |
  | PaddleOCR 3.7.0 | 0.204 | 0.326 |
  | EasyOCR 1.7.2 | 0.283 | 0.616 |
  | Tesseract 5.3.4 | 0.335 | 0.559 |
  | PaddleOCR-VL 1.6 | 0.337 | 0.646 |
  | Docling 2.119.0 | 0.591 | 0.760 |

  CORD v2 results were deemed not rankable. The benchmark covers receipts only — [ImageToTable benchmark](https://imagetotable.ai/references/traditional-ocr-vs-document-parsing-vlm)
- PP-OCRv6 vs PP-OCRv5 comparisons (+4.6 det, +5.1 rec) use **internal** datasets — [PP-OCRv6 docs](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html)
- HalalBench (photographed and synthetic food packaging, 14 languages) reports F1 of docTR 0.193, ML Kit 0.180 and EasyOCR 0.167, with all failing on Japanese — [HalalBench](https://arxiv.org/abs/2604.22754)
- DocPTBench (end-to-end photographed-document parsing and translation) exists as a benchmark. Its numbers were not retrieved — [DocPTBench arXiv 2511.18434](https://arxiv.org/pdf/2511.18434)

### Inferences
- The relatively high CERs on SROIE (about 0.2 even for the best engines) likely reflect reading-order and line-joining mismatches in page-level text comparison, not only character errors. Engine rankings are more informative than absolute values.
- No benchmark measures FUNSD with mobile engines in 2025–2026. OpenScanner should build its own evaluation set:
  - photographed A4 pages in each target script
  - with and without dewarp
  - measuring CER/WER, word-box IoU and per-page time on Pixel 6a and Galaxy A55

### Gaps
- No 2025–2026 FUNSD or multilingual photographed-document CER numbers were found that compare Tesseract, PaddleOCR mobile, ML Kit and docTR side by side.
- DocPTBench numbers were not extracted.
- No benchmark measuring on-device speed per A4 page on named phones was found.

## 7. Word-box quality and reading-order/layout support (for the invisible PDF text layer)

### Takeaway
The engines differ in how they deliver word boxes:
- **Tesseract** and **ML Kit** give native word-level boxes. Tesseract adds a block/paragraph/line hierarchy and a built-in searchable-PDF renderer; ML Kit adds Elements with corner points and angle.
- **docTR** detects words directly.
- **PaddleOCR** detects *lines*. Word boxes must be derived from CTC character positions (PaddleOCR's Python `return_word_box`); an ORT port has to reimplement this.

For reading order, PP-DocLayout-S (4.8 MB) gives layout regions but no reading order. Only the VLMs (Surya, PaddleOCR-VL) output reading order directly, so a mobile pipeline needs a geometric reading-order heuristic.

### Cited Findings
- Tesseract hOCR has word `bbox` attributes, and TSV gives page/block/paragraph/line/word with coordinates and confidence. Tesseract can directly output a PDF with "a separate searchable text layer" — [tessdoc](https://tesseract-ocr.github.io/tessdoc/Command-Line-Usage.html)
- ML Kit output is Blocks, then Lines, then Elements (words), then Symbols, with bounding boxes, corner points, rotation and confidence — [ML Kit TR v2 Android](https://developers.google.com/ml-kit/vision/text-recognition/v2/android)
- docTR "performs word-level text detection and recognition", returning boxes and confidences — [docTR models](https://mindee.github.io/doctr/latest/modules/models.html)
- PaddleOCR defaults to line-level output. Setting `return_word_box=True` returns word-level boxes (from secondary sources, not verified against the official 3.x API page) — [CodeSOTA PaddleOCR example](https://www.codesota.com/ocr/paddleocr-text-detection-example); [RapidOCR output structures (DeepWiki)](https://deepwiki.com/RapidAI/RapidOCR/6.1-output-data-structures)
- PaddleOCR layout models (PP-DocLayout-S/M/L) detect 23 region classes, and the module docs do not mention reading order — [Layout detection module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/layout_detection.html)
- PaddleOCR-VL-1.5 supports "irregular bounding box localization for document elements" and handles scanning, skew and warping — [PaddleOCR Releases](https://github.com/PaddlePaddle/PaddleOCR/releases)
- Surya returns a reading-order position for each detected layout block — [Surya](https://github.com/datalab-to/surya)
- MakeACopy builds the searchable PDF text layer with Android PdfDocument plus pdfbox-android from PaddleOCR (ORT) output — [MakeACopy](https://github.com/egdels/makeacopy)

### Inferences
- For a PaddleOCR/ORT pipeline, word boxes can be derived from CTC output:
  1. Map each decoded character's timestep column to an x-range in the rectified line crop.
  2. Split words on spaces. For CJK, which has no spaces, use per-character boxes.
  3. Map the boxes back through the crop's perspective transform to page coordinates.

  This is well-trodden in RapidOCR-style code, but it is approximate for proportional fonts. Fitting text in the PDF with a horizontal scaling (Tz) per word or line hides most of the error for select-and-copy.
- For reading order without a VLM:
  1. Run PP-DocLayout-S (or skip it).
  2. Use XY-cut or column clustering on line boxes.
  3. Sort lines top-to-bottom within columns, reversing direction for RTL scripts (Arabic).

  This is adequate for typical letters and forms.

### Gaps
- No quantitative comparison of word-box accuracy (IoU) between engines was found.
- The official PaddleOCR 3.x API docs for `return_word_box` were not fetched.

## 8. Practical architecture, memory and background processing, and recommendation per flavor

### Takeaway
Run one engine in both flavors: **PaddleOCR detection and recognition models (PP-OCRv5/v6 mobile/small/tiny, Apache-2.0) exported to ONNX on ONNX Runtime (MIT) built from source**. MakeACopy proves this combination works on F-Droid. Supporting pieces:
- Bundle Latin.
- Ship per-script recognizer packs of 7.5 to 21 MB.
- Use the 1 MB textline-orientation model and the 6.7 MB doc-orientation model.
- Keep Tesseract4Android as an optional fallback for scripts PaddleOCR lacks.
- In play, ML Kit may be an optional extra for Latin/CJK/Devanagari only.

VLMs, Surya (OpenRAIL weights) and Paddle Lite (stalled, prebuilt binaries) should be excluded from the MVP.

### Cited Findings
- PaddleOCR's per-module pipeline consists of doc orientation, textline orientation, detection and recognition models, sized as listed in section 1 — [Text detection module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_detection.html); [Text recognition module](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_recognition.html); [HF PP-LCNet_x1_0_doc_ori](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori)
- MakeACopy (F-Droid 4.7.0, 2026-10-04) runs PP-OCRv5 mobile det plus 8 recognizers on an ORT CPU EP build without XNNPACK or NNAPI, compiled in CI — [MakeACopy](https://github.com/egdels/makeacopy); [F-Droid listing](https://f-droid.org/en/packages/de.schliweb.makeacopy/)
- NCNN author's note: "most small models run slower on GPU than on CPU" — [ncnn-android-ppocrv5](https://github.com/nihui/ncnn-android-ppocrv5)
- The LiteRT port claims a 2 to 4x GPU speedup with no device named — [PPOCRv5-Android](https://github.com/i30mb1/PPOCRv5-Android)
- Tesseract4Android threading guidance: use the OpenMP variant for a single instance on multi-core CPUs and the standard variant for multiple parallel instances; reuse TessBaseAPI — [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android); [discussion #20](https://github.com/adaptech-cz/Tesseract4Android/discussions/20)
- ML Kit GenAI works only in the foreground and is not on the reference devices — [ML Kit GenAI](https://developers.google.com/ml-kit/genai)
- The F-Droid requirement is source builds or a trusted binary source for native runtimes — [fpink #27](https://github.com/MaxDac/fpink/issues/27)

### Inferences
**Pipeline, per page, after crop and dewarp**
1. Downscale to about 960 to 1280 px on the long side for detection. PaddleOCR mobile det is commonly run with a side limit around 960; this is not verified for v6.
2. Run det once.
3. Sort and rectify line crops to height 48 (the ncnn port uses 48xW).
4. Run textline orientation on the crops.
5. Run recognition on the crops in width-sorted batches of about 8 to 16 lines, padding to the batch max width, to reduce padding waste.
6. Run CTC decode, derive word boxes, then run reading-order sort.

**Threads and runtime choice**
- Use ORT intra-op threads of 2 to 4, pinned to big/mid cores. Single-session sequential pages are better than parallel sessions on 3 GB devices.
- Benchmark XNNPACK EP vs default CPU EP. MakeACopy omits XNNPACK, but the default ORT Android builds include it.
- GPU/NNAPI is likely not worth it for these small models, per the ncnn note.

**Memory on a 3 GB device**
- Keep at most one det and one rec session resident. Total weights are about 20 to 40 MB and activations for a 1280 px det input are on the order of 100 to 200 MB; this is an estimate.
- Load language packs lazily and release sessions in `onTrimMemory`.

**Background processing**
- Use a unique WorkManager chain per document (`ExistingWorkPolicy.APPEND`) with `setRequiresBatteryNotLow`.
- For long batches, use a foreground service with `foregroundServiceType="dataSync"`, or the newer user-initiated-job and short-service types on Android 14+.
- Persist per-page OCR results (text, word boxes, engine and model versions) so re-OCR happens only when models change.
- None of this was verified in this research; it comes from general Android practice and needs confirmation.

**Expected speed (unmeasured)**
- About 2 to 5 s per dense A4 page with PP-OCRv6 small, or PP-OCRv5 mobile det plus rec, on Pixel 6a / A55 CPUs.
- About 1 s with PP-OCRv6 tiny.
- Tesseract fast: likely 5 to 20 s, from old anecdotal data, so it needs measurement.

**Recommendation, foss flavor (F-Droid)**
- Runtime: ONNX Runtime built from source (MIT). As an alternative, NCNN (BSD-3-Clause per general knowledge, not verified here) or MNN (Apache-2.0).
- Bundled models: PP-OCRv5_mobile_det or PP-OCRv6_small/tiny_det, latin_PP-OCRv5_mobile_rec or PP-OCRv6 small/tiny rec (whichever wins internal eval), and PP-LCNet_x0_25_textline_ori. All are Apache-2.0.
- Downloadable packs: cyrillic/eslav, el, arabic, devanagari, ta, te, th, korean (PP-OCRv5), CJK+ja (PP-OCRv6_small_rec or PP-OCRv5_mobile_rec), and Kannada (PP-OCRv3).
- Pack distribution: F-Droid prefers no in-app downloads from non-FOSS sources. Host packs on the project's own GitHub/Codeberg releases with pinned hashes, as MakeACopy does with language-pack APKs; this is the pattern, not a policy citation.
- Optional Tesseract4Android 4.9.0 + tessdata_fast packs for uncovered scripts.
- Language ID: lid.176.ftz (CC-BY-SA-3.0, flagged).
- Blockers to avoid: Paddle Lite prebuilt `.so`, Surya/Chandra weights (OpenRAIL), GOT-OCR2 GitHub code (no license), and the ncnn-android-ppocrv5 repo (no license, so its code cannot be reused, though NCNN itself is fine).

**Recommendation, play flavor**
- Same ORT/PaddleOCR engine for parity.
- Optionally offer ML Kit TR v2 bundled for Latin/CJK/Devanagari, which adds about 4 MB per script per ABI and pulls in Google data-transport telemetry.
- Do not depend on ML Kit for Cyrillic, Greek or Arabic; it has no support.
- Gemini Nano is not viable for background OCR.

### Gaps
- No measured end-to-end per-page latency or peak RSS on Pixel 6a or Galaxy A55 was found for any engine. This is the critical item for an internal benchmark spike.
- F-Droid's exact current policy on in-app model downloads was not fetched in this research. Another researcher or a check of the F-Droid Inclusion Policy is needed.
- NCNN's license was not verified in this session.
