# The model register

Every model weight this app ships or downloads, with its licence, its size and what it does
(M1 plan 1.1-22, [NFR-LEGAL-002](PRD.md#11-non-functional-requirements)).

**Why this file exists.** `foss` ships only OSI-licensed code *and* model weights
([ADR-0003](adr/0003-oss-first-ml-engines.md)), and model weights are the part that is easy to get wrong:
code licences are declared in a POM that `licensee` can read, while a `.onnx` file carries no metadata at
all. A weight with the wrong licence is a legal problem that no build gate can see, so it is recorded here
and checked by hand.

**One row per artefact, not per model.** A single model can be published in several formats and sizes, and
each export is its own download with its own licence file.

## Status column

| Value | Meaning |
|---|---|
| **Bundled** | Ships in the `foss` APK. Must be OSI-licensed. |
| **Pack** | Downloaded after install, from GitHub Releases (`foss`) or Play Asset Delivery (`play`). Must be OSI-licensed. |
| **Candidate** | Evaluated in a bake-off; not yet chosen. |
| **Excluded** | Considered and rejected, with the reason. Kept so the decision is not relitigated. |

## The register

| Model | Role | Licence | Size | Status | Source |
|---|---|---|---|---|---|
| `PP-LCNet_x1_0_doc_ori` | Whole-page 0/90/180/270 orientation (FR-EDT-003) | Apache-2.0 | ~6.75 MB | **Bundled** | [HF](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori) |
| `PP-LCNet_x0_25_textline_ori` | Per-line 0/180 orientation (not shipped: the page-level turn check in `PaddlePipeline` does this job) | Apache-2.0 | ~0.99 MB | **Candidate** | [HF](https://huggingface.co/PaddlePaddle/PP-LCNet_x0_25_textline_ori) |
| `PP-OCRv5_mobile_det` | Text detection | Apache-2.0 | ~4.7 MB | **Bundled** (`a4316859...e61d`) | [HF](https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx) |
| `PP-OCRv6_tiny_det` | Text detection | Apache-2.0 | ~1.9 MB | **Candidate** | [PaddleOCR](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html) |
| `PP-OCRv6_small_det` | Text detection | Apache-2.0 | ~9.6 MB | **Candidate** | [PaddleOCR](https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv6/PP-OCRv6.html) |
| `latin_PP-OCRv5_mobile_rec` | Latin-script recognition (836-character dictionary with accents) | Apache-2.0 | ~7.7 MB | **Bundled** (`78881130...1498`) | [HF](https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx) |
| `PP-OCRv6_tiny_rec` | Recognition, 49 languages | Apache-2.0 | ~4.4 MB | **Candidate** | [HF](https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec) |
| `PP-OCRv6_small_rec` | Recognition, 50 languages | Apache-2.0 | ~20.4 MB | **Candidate** | [HF](https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec) |
| `cyrillic_PP-OCRv5_mobile_rec` | Cyrillic recognition | Apache-2.0 | ~7.7 MB | **Pack** | [PaddleOCR](https://www.paddleocr.ai/latest/en/version3.x/module_usage/text_recognition.html) |
| `el_PP-OCRv5_mobile_rec` | Greek recognition | Apache-2.0 | ~7.5 MB | **Pack** | PaddleOCR |
| `arabic_PP-OCRv5_mobile_rec` | Arabic recognition | Apache-2.0 | ~7.6 MB | **Pack** | PaddleOCR |
| `devanagari_PP-OCRv5_mobile_rec` | Devanagari recognition | Apache-2.0 | ~7.5 MB | **Pack** | PaddleOCR |
| `ta_PP-OCRv5_mobile_rec` | Tamil recognition | Apache-2.0 | ~7.5 MB | **Pack** | PaddleOCR |
| `te_PP-OCRv5_mobile_rec` | Telugu recognition | Apache-2.0 | ~7.5 MB | **Pack** | PaddleOCR |
| `th_PP-OCRv5_mobile_rec` | Thai recognition | Apache-2.0 | ~7.5 MB | **Pack** | PaddleOCR |
| `korean_PP-OCRv5_mobile_rec` | Korean recognition | Apache-2.0 | ~14 MB | **Pack** | PaddleOCR |
| `PP-OCRv5_mobile_rec` | CJK + English recognition | Apache-2.0 | ~16 MB | **Pack** | PaddleOCR |
| `PP-LCNet_x1_0_textline_ori` | Per-line orientation, higher tier | Apache-2.0 | ~6.7 MB | **Candidate** | [HF](https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_textline_ori) |
| `page_corners_v3` | Document boundary (FR-CAP-002) | AGPL-3.0-or-later (trained here); training photographs CC BY 4.0 / CC BY 2.0 / MIT / PD, credited | 1.65 MB | **Bundled** (`ec8f21ca…d87b`) | [Run v2c measured](#run-v2c-all-photographs-audited-labels-clutter-2026-10-15-shipped-as-page_corners_v3); credits in `page_corners_v3.credits.tsv` beside it |
| `face_detection_yunet_2023mar` | Face finding for ID-photo framing: one face is placed on the preset (A12c-315) | **MIT** (publisher LICENSE: Copyright (c) 2020 Shiqi Yu, checked 2026-10-29) | 232,589 bytes (227 KB) | **Bundled** (`8f2383e4…52fa4`) | [OpenCV Zoo](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet); credits in `face_detection_yunet_2023mar.credits.tsv` beside it |
| `corner_refiner_v1` | Page corner refinement, second stage: a narrow crop around each detected corner (FR-CAP-002, S1) | AGPL-3.0-or-later (trained here); training photographs CC BY 4.0 (Mendeley corners 769, SmartDoc ch1 855, CORD 279), credited on the Licences screen | 0.61 MB | **Bundled** (`17784261…8ac4f`) | Trained here (seed 0, 30 epochs, CPU). Held out: corner error at 640 px, median 3.19 to 1.21 px, p90 26.8 to 11.4 px |
| `page_mask_v2` | Page mask that judges a still's outlines, the first look and the look again on its crop (FR-CAP-002, S8 round 4); stills only, the live preview keeps `page_corners_v3` | AGPL-3.0-or-later (trained here); training photographs CC BY 4.0 / CC BY 2.0 / MIT / PD, the same sets as `page_mask_v1`, credited | 3.53 MB (3,530,303 bytes) | **Bundled** (`28bddde8…af9c9`) | [Measured below](#page_mask_v2-round-4-s8-2026-11-15); credits in `page_mask_v2.credits.tsv` beside it |
| `page_mask_v1` | Page mask that judges a still's first outline (FR-CAP-002, S4-005); stills only, the live preview keeps `page_corners_v3` | AGPL-3.0-or-later (trained here); training photographs CC BY 4.0 / CC BY 2.0 / MIT / PD, the same sets as `page_corners_v3` less S1's held-out photographs, credited | 2.32 MB (2,315,729 bytes) | **Superseded** 2026-11-15 by `page_mask_v2` (`6d7c8dfd…1c020`, in git history) | [Measured below](#page_mask_v1-the-still-judge-s4-2026-11-05); credits in `page_mask_v1.credits.tsv` beside it |
| `shadow_light_v1` | The page's lighting, for Magic Color, Lighten, Whiteboard and Receipt (R4 F1-D01): hand, phone and book-gutter shadows are lifted out before the classic lighting pass (S6-D01) | AGPL-3.0-or-later (trained here); training pages CC BY 4.0 / PD (15 detector sets, 2,887 photographs) and 2,500 Open Images photographs CC BY 2.0, credited | 2.14 MB (2,136,776 bytes) | **Bundled** (`e10935e5…095e`) | [Measured below](#shadow_light_v1-the-colour-looks-shadow-model-sh1-2026-11-05); credits in `shadow_light_v1.credits.tsv` beside it |
| DocShadow / FSENet, SD7K weights (ICCV 2023) | Document shadow removal, whole image to image | **MIT** (code and the release weights; SD7K itself states no separate licence) | 118 MB (FP32 ONNX, fabio-sim export) | **Excluded** | 7-8 s per megapixel on a desktop CPU, 15 to 50 times the budget; fails on a hard sunlit shadow (p130). [Below](#shadow_light_v1-the-colour-looks-shadow-model-sh1-2026-11-05) |
| BGShadowNet (CVPR 2023), RDD dataset | Document shadow removal | **No licence** in either repository (all rights reserved) | - | **Excluded** | [GitHub](https://github.com/hyyh1314/BGShadowNet) |
| `page_corners_v2` | Document boundary (FR-CAP-002) | AGPL-3.0-or-later (trained here) | 1.65 MB | **Superseded** 2026-10-15 (`db9b99a6…4eeb`, in git history) | [v2a and v2b measured](#retrained-on-real-photographs-v2a-and-v2b-2026-10-15-v2b-shipped-as-page_corners_v2) |
| `page_corners_v1` | Document boundary (FR-CAP-002) | AGPL-3.0-or-later (trained here) | 1.65 MB | **Superseded** 2026-10-15 (`d912cda9…bb9d`, in git history) | [Why it was trained here](#the-page-corner-detector-chosen-and-why-it-is-not-one-of-the-published-ones) |
| DocQuadNet256 (MakeACopy) | Document boundary (FR-CAP-002) | Apache-2.0 (per its README; dataset terms not checked) | 13.4 MB (`.ort`, FP32) | **Excluded** | [Measured 2026-10-14](#docquadnet256-measured-against-page_corners_v1-2026-10-14) |
| libjpeg-turbo 3.2.0 | JPEG encode/decode (`engine/imaging/codec`, 1.1-21) | **IJG + BSD-3-Clause** | ~1.1 MB source | **Bundled** | [GitHub](https://github.com/libjpeg-turbo/libjpeg-turbo) |
| fastText `lid.176.ftz` | Language ID for FR-OCR-002 | **CC-BY-SA-3.0** | 917 KB | **Excluded** | See below |

## Native libraries are a second kind of entry, and nothing checks them

`libjpeg-turbo` is the first row here that is not a model. It belongs in the same register because it raises
the same question — what ships, and under what terms — and because **the build gates cannot see it at all**:

- `licensee` reads the **Gradle dependency graph**. A vendored C library has no POM and no Gradle module.
- `checkFossClasspath` reads the **runtime classpath**. Same reason.
- Both therefore pass whether or not the attribution is present.

So it is a manual obligation with no build failure attached, which is why it is recorded in two places: this
table, and `tools/licenses/vendored.json`.

**That file is the mechanism, not a note.** `app/src/main/assets/licenses.json` — what the Licences screen
shows — is generated from `licensee`'s report, so a hand-added entry would be lost the next time somebody
refreshed the bundle. `tools/licenses/vendored.json` is the committed record of vendored dependencies, and
`tools/licenses/generate-licenses.ps1` appends it to licensee's output. **A vendored library missing from that
file does not reach the user**, and libjpeg-turbo's IJG licence requires exactly that attribution because this
app links it statically.

Adding a vendored library is therefore three steps: a row here, an entry in
`tools/licenses/vendored.json`, and the script.

## Two entries that need a decision before they ship

### The page-corner detector: chosen, and why it is not one of the published ones

The bake-off the first plan imagined (RT-DETR, D-FINE, DEIM, YOLOv10, MobileSAM) was the wrong shape: those
are general object detectors, and a page needs four ordered corners and an in-frame flag, not boxes. What
exists for exactly that job is a handful of small corner networks (DocAligner, DocCornerNet and similar), and
**none of them can be shipped under NFR-LEGAL-002 as published**:

| Candidate | Code | Weights | Why not |
|---|---|---|---|
| DocAligner (DocsaidLab) | Apache-2.0 | no separate licence stated | Weights not downloadable on their own; no ONNX spec; training data not stated |
| DocCornerNet / scanic-ml | MIT | no licence stated | Trained on `DocCornerDataset`, which compiles MIDV-500/2019 and SmartDoc, **research use only**; a model trained on them is not clean to redistribute |
| DocTr / DocTr++ | all rights reserved | non-commercial | Excluded outright (kept from the earlier register) |
| DocQuadNet256 ([MakeACopy](https://github.com/egdels/makeacopy)) | Apache-2.0 | Apache-2.0 per its README | Shippable on paper and on F-Droid already, but measured no better on real photographs; see [its measurements](#docquadnet256-measured-against-page_corners_v1-2026-10-14) |

So the weights are **trained here, from nothing but procedurally generated images**
([`synth.py`](../tools/train/detector/synth.py): backgrounds, paper, print, lighting, shadows, fingers, glare,
blur, noise, JPEG damage; the only external asset is OpenCV's built-in Hershey vector fonts, BSD-3-Clause).
There is no third-party training data to carry a licence, and the weights are AGPL-3.0-or-later like the rest
of the repository. The cost is honest and recorded in the numbers below: the model has never seen a photograph.

**Architecture.** 412 K parameters, one 192x192 grayscale input (the camera's Y plane, so there is no colour
conversion), four corner heatmaps at 48x48 with a soft-argmax *inside* the graph, and a presence logit. It uses
only Conv, Relu, Resize(nearest), Add, Softmax, ReduceSum and Gemm.

**Where the measurements stand** (§"Detector measurements" below): the held-out synthetic set is a
regression gate, **not** the 95 % acceptance number, which needs photographed pages. That corpus does not exist
yet, so the 1.3 *Done when* criterion on real photographs is **open** and is recorded as such in
`docs/implementation/STATE.md` (at tag v1.0.2). The fine-tune track (task 1.3-13) is the same scripts with real photographs
added to the generator's output once there are photographs the project has the right to use.

### fastText `lid.176.ftz` is CC-BY-SA-3.0, which this app cannot ship

`FR-OCR-002` wants a language-ID pass over recognised text, and `lid.176.ftz` (917 KB, 176 languages) is the
practical choice. **Its weights are CC-BY-SA-3.0**, which is not an OSI-permissive licence for a bundled
artefact under [NFR-LEGAL-002](PRD.md#11-non-functional-requirements) and is incompatible with this app's AGPL-3.0-or-later terms in a way
that needs a lawyer rather than a build gate.

GlotLID is Apache-2.0 but 1.69 GB — too large for a mobile app. So the options are a licence review, an
in-house script classifier, or dropping the feature. **Not decided, and it must not be decided by shipping
the file.**

## How a model gets into the register

1. Add the row **before** the weight is committed or fetched. A weight that arrives first and is documented
   later is a weight that shipped undocumented.
2. Record the licence **from the publisher's own licence file**, not from a model card summary. A model card
   is documentation; the `LICENSE` file in the repository is the licence.
3. Record the size as shipped, not as published. An ONNX export is rarely the same size as the original.
4. State the status, so a reader knows whether a row is a decision or a candidate.

## What this file cannot do

It is not enforced by a gate. `licensee` reads POMs, and `checkFossClasspath` reads the runtime classpath;
neither can see a `.onnx` file or a downloaded pack. **So a wrong row here is a legal problem with no build
failure attached**, which is precisely why the register is a document a human reviews rather than a check
that runs.

If a later phase wants it enforced, the mechanism is a hash-and-licence manifest per pack — the same shape
[`docs/eval.md`](eval.md) uses for corpora, where the corpus is ignored and the manifest is committed.

## Detector measurements (`page_corners_v1`, M1 1.3)

Measured on 4,000 held-out synthetic frames (seeds the training never reached), through the exported ONNX file with
ONNX Runtime, by `tools/train/detector/train.py --export-only` and `eval_iou.py`. **The model has never seen a photograph,
and none of these numbers says how it does on one.**

| Measure | Result |
|---|---|
| Pages found within 2 % of the long edge, all four corners | 77.9 % (1 %: 47.4 %) |
| Median of the worst corner's error | 1.05 % of the long edge |
| Polygon IoU against the label, median | 0.971 |
| IoU ≥ 0.80 / 0.85 / 0.90 / 0.95 | 95.7 % / 93.8 % / 89.0 % / 71.3 % |
| False positives on frames with no page | 0.0 % (0.9 % by the corner-test eval) |
| Parameters, file size | 412 K, 1.65 MB (`d912cda9…bb9d`) |
| ONNX Runtime desktop, one thread, per 192 px pass | ≈ 2 ms (host), 7 ms for the first pass (session warm-up) |

Training: 6,500 steps of 96 samples, AdamW with a one-cycle schedule, about 70 minutes on one consumer GPU
(`tools/train/detector/train.py`). The training loop saves its checkpoint *before* it evaluates: the first run lost
66 minutes to an evaluation worker crashing under memory pressure, and that order is the lesson.

**What would move the number.** The input is 192 px, so one pixel is 0.5 % of the frame and the 2 % criterion is four
pixels; the model's median error is two. A 256 px input, a second refinement pass on a crop around each corner, or real
photographs added to the generator's output (task 1.3-13) are the three levers, in that order of cost.

## DocQuadNet256 measured against `page_corners_v1` (2026-10-14)

The owner asked for a ready-made detector in place of the one trained here (Play-only allowed if it came to that). The
research found nothing better to drop in:

- **ML Kit Document Scanner** (Play services only) is a whole scanning screen. It returns finished pages, never corners,
  and has no custom UI, so it cannot sit behind `DocumentDetector` and would replace the camera, its modes and auto-capture.
- **Commercial SDKs** (Scanbot/Apryse, Genius Scan, Dynamsoft, Docutain) give live corners, but are closed, quoted per app
  per year, and sit badly with AGPL.
- **DocAligner** publishes no weights licence. **DocQuadNet256** from MakeACopy (Apache-2.0 app on F-Droid,
  `docquadnet256_trained_opset17.ort` at `egdels/makeacopy@cdf0e66`, `f0f2f52d…e72a`) was the one real candidate, and was
  measured.

Its pre- and post-processing were ported from MakeACopy's `DocQuadDetector` and `DocQuadPostprocessor` (RGB letterboxed
to 256 px, 5x5 quadratic peak refinement, corner/mask path choice; confidence = weakest corner peak x corner/mask IoU)
and run on the same 6,652 `DocCornerDataset` test images as `page_corners_v1` (evaluation only). SmartDoc is left out
of the totals because DocQuadNet256 was fine-tuned on it. Single pass, as in a live frame.

| IoU ≥ 0.90 (corners within 2 %) | `page_corners_v1` | DocQuadNet256, RGB | DocQuadNet256, luma x3 |
|---|---|---|---|
| All 5,791 page photos | 32.8 % (16.5 %) | 34.0 % (23.1 %) | 30.9 % (20.4 %) |
| Ordinary pages (2,585) | **44.8 %** (20.5 %) | 36.9 % (22.8 %) | 30.5 % (17.1 %) |
| ID cards (2,699) | 21.6 % (14.2 %) | 30.7 % (23.0 %) | 30.8 % (23.1 %) |
| Receipts (507) | 31.0 % (8.5 %) | 36.3 % (25.1 %) | 33.9 % (22.5 %) |
| SmartDoc (75, trained on by DocQuad) | 96.0 % | 96.0 % | 96.0 % |
| Usable pages at 5 % false pages on the 786 no-page photos | 26.4 % | 30.4 % | 27.6 % |
| Size; host CPU per pass, one thread | 1.65 MB; ≈ 2 ms | 13.4 MB; ≈ 37 ms | same |

**Excluded.** It is better on cards and receipts and places corners more tightly, but worse on ordinary pages (the main
use), 8x larger, about 18x slower, and wants colour frames the analysis lane does not produce. Neither model separates
no-page photos well by its own confidence. Requiring the two to agree (quad IoU ≥ 0.8) cut false pages to 0.4 % but kept
only 28 % of real pages; the best of the two per photo, which no detector can pick, reaches 50 %. The lever is still
real photographs and negatives in training (1.3-13); MakeACopy's sources (UVDoc, MIT; SmartDoc 2015, CC BY 4.0) are a
lead for that, with every dataset's licence checked from its own licence file first.

## Retrained on real photographs: v2a and v2b (2026-10-15; v2b shipped as `page_corners_v2`)

Same network, input and outputs as `page_corners_v1` (412 K parameters, 192 px luma, ≈ 1.6 ms per pass on the host),
so either is a drop-in file. Trained from scratch for 12,000 steps of 96 frames, half generated by `synth.py` and half
real photographs (`real.py`, data in [the research note](../tools/train/detector/DATA.md)), from a
pre-drawn pool (`pregen.py`, `train.py --pool`); the exported weights are the checkpoint best on the held-out real split.

- **v2a**: SmartDoc 2015 Ch1, Mendeley corners, CORD and Open Images negatives.
- **v2b**: the same plus 3,429 Roboflow Universe photos (29 CC BY 4.0 / PD / MIT projects).

DocCornerDataset test split (`eval_doccorner.py`, the app's preprocessing and gate; SmartDoc rows apart):

| | v1 | v2a | v2b |
|---|---|---|---|
| IoU ≥ 0.90 and found, all but SmartDoc (5,791) | 32.8 % | 50.7 % | **57.0 %** |
| Ordinary pages / ID cards / receipts | 44.8 / 21.6 / 31.0 % | 68.0 / 33.5 / 53.8 % | **73.0 / 39.7 / 67.3 %** |
| All four corners within 2 % | 16.5 % | 29.2 % | **35.2 %** |
| False page on the 786 photos with no page | 94.4 % | **6.5 %** | 6.6 % |
| IoU ≥ 0.90 and found, floor set for 5 % false pages | 26.4 % | 50.6 % | **56.7 %** |
| Generated frames, corners within 2 % | 77.9 % | 78.0 % | 77.9 % |

v2b trains on other photos from the projects the scoreboard's photos come from (copies were removed), so part of its
gain there may be familiarity. Held-out photos from unrelated sources (`eval_heldout.py`, IoU ≥ 0.90 and found):

| | v1 | v2a | v2b |
|---|---|---|---|
| Mendeley (93) | 31.2 % | 66.7 % | 66.7 % |
| CORD (28) | 53.6 % | 85.7 % | 82.1 % |
| Roboflow, held-out 8 % (289) | 53.3 % | 79.6 % | 84.1 % |
| SmartDoc background05, never trained on (655) | 0.0 % | 0.0 % | 0.0 % |
| Open Images, false page (947) | 90.2 % | 6.1 % | 7.1 % |

**Shipped:** v2b, as `page_corners_v2` (`db9b99a6…4eeb`), replacing v1 in `PageCornerModel`. Its training
photographs are credited in two places: one Licences-screen entry per set (group `training-data`, written to
`tools/licenses/vendored.json` by `tools/train/detector/data/credits.py`), and `page_corners_v2.credits.tsv` beside
the model in the APK, which names each Open Images photograph's author and link (CC BY 2.0 is per photograph).

**Open:** SmartDoc's background05 is a cluttered desk with pens, fruit, a mouse and cables lying on the page. Every
model fails it; v1 places a wrong outline, while v2a/v2b mostly answer "no page" (2-3 % found), which keeps
auto-capture from firing but finds nothing. Occluded pages in clutter are the next gap.

## Run v2c: all photographs, audited labels, clutter (2026-10-15; shipped as `page_corners_v3`)

Same network and recipe as v2b, with these changes (details in
[the research note](../tools/train/detector/DATA.md#second-sweep-and-label-audit-2026-10-15-for-v2c)):

- **Labels audited.** Outlines that are upright bounding boxes were rejected (435 photos v2b had trained on, including
  every photo of one receipt project), plus 16 wrong outlines found by eye. 3 new Roboflow projects. 3,914 Roboflow photos.
- **Desk-scene negatives.** 8,292 Open Images photos of desks, tables, floors and beds, each one v2 called a page
  looked at by eye (104 with real paper in view removed).
- **Clutter.** 35 % of real samples get one to three real-textured objects (mug, pen, phone, hand, cable) over the
  page's corners and edges; no-page samples get them as often.
- **Everything trains** except SmartDoc background05's `*005` documents (133 frames: the clutter check) and 3 % of the
  no-page photos. 18,000 steps (v2b: 12,000) from a 393 K-frame pool; with no page split left to choose by, the
  **last** checkpoint is exported (`train.py --export-last`).

| | v2b | v2c |
|---|---|---|
| Scoreboard: IoU ≥ 0.90 and found, all but SmartDoc (5,791) | 57.0 % | **59.4 %** |
| Ordinary pages / ID cards / receipts | 73.0 / 39.7 / 67.3 % | **74.2 / 43.7 / 67.5 %** |
| All four corners within 2 % | 35.2 % | **36.9 %** |
| False page on the scoreboard's 786 no-page photos | **6.6 %** | 7.1 % |
| IoU ≥ 0.90 and found, floor set for 5 % false pages | 56.7 % | **59.2 %** |
| Scoreboard SmartDoc rows (75) | **93.3 %** | 88.0 % |
| Clutter check (133 frames, never trained on): page found | 3.8 % | **100 %** |
| Clutter check: median IoU / IoU ≥ 0.80 / IoU ≥ 0.90 | — | 0.82 / 59 % / 9 % |
| Held-out no-page photos (617, incl. desk scenes): false page | 10.5 % | 10.5 % |
| Generated frames, corners within 2 % | 77.9 % | **80.1 %** |

On the cluttered desk v2b said "no page" almost every time; v2c outlines the page in every frame. Looking at the
frames, most of the IoU shortfall is the stack: each SmartDoc document there is several offset sheets and the label is
the top one, while v2c often outlines the whole stack. About a quarter of the frames fall below IoU 0.70, and a few get a
wild outline that reaches to the magazine or the desk edge (IoU 0.35-0.46). Not reached: the 95 % acceptance figure.

**Shipped:** as `page_corners_v3` (`ec8f21ca…d87b`) in `PageCornerModel`; credits regenerated (36 sets on the Licences
screen, `page_corners_v3.credits.tsv` beside the model). Host tests and the on-device `MlDocumentDetectorDeviceTest` pass.

## page_mask_v1: the still judge (S4, 2026-11-05)

**What it is.** A page-mask network (`tools/train/page_mask/segmodel.py`, `SegNet(256)`): v3's inverted-residual backbone with one
more block in each deep stage, an LR-ASPP-style global gate, an FPN, a 64 x 64 corner-heatmap head (soft-argmax, as v3) and a
128 x 128 page-mask head. Input `luma` [1,1,256,256], `(y/255-0.5)/0.5`, the picture squashed square; outputs `coords` [1,8],
`presence` [1,1] (logit), `mask` [1,1,128,128] (logits). 579 k parameters, 240 M multiply-adds (v3: 78 M), opset 17.

**How the app uses it** (`MlPageMask`, `MlStillJudge`, `MaskQuad`; `MlDocumentDetector.detectStill`). Only for the *first* outline
of a still (a camera still or an import), never in the preview and never in the re-detection or rescue looks inside the still:
the mask's own outline (biggest piece, zero crossings, hull cut to four sides, refit), the mask model's corner head and
`page_corners_v3`'s answer are each drawn on the mask, and the one with the best soft Dice is taken. Without the file, or if it
fails, the still is found by `page_corners_v3` alone. Each judged still logs one line under the `OpenScannerDetector` tag
(mask time, total time, which outline won).

**Training** (`segtrain.py`, seed 0, RTX 2080, 22,000 steps at batch 64, AdamW one-cycle 2e-3, AMP): S2's fair pool
(`pool_s2_256`, 294,912 frames; S1's held-out photographs never in it), masks drawn from the corner labels, a second pool page
slid *under* 30 % of pages (turned up to 40 degrees, scaled 0.6-1.3; the label stays the top page). Loss 8 L1 + 0.05 KL (corners),
0.5 BCE (presence), 2 BCE + 1 Dice (mask). The last checkpoint is exported; no checkpoint was chosen on the test photographs.

**Measured** through the whole still chain (re-detect, corner_refiner_v1, narrow fit, rescue) on S1's held-out photographs, paired
bootstrap CIs, a no-page counted as a failure; with the app's box shrink (the round-4 chain harness `page_mask/s4chain.py`, at tag v1.0.2; `kbox|firstonly`):

| Regressor in the judge | Set | Tilt > 4 degrees | Outline > 8 % off |
|---|---|---|---|
| S2 fair 192 (never saw these photos) | Mendeley (309) | 26.9 -> 23.0 % (CI -7.1...-0.7) | 25.6 -> 21.0 % (CI -7.4...-1.6) |
| S2 fair 192 | SmartDoc (216) | 3.7 -> 2.3 % (CI -3.7...+0.5) | 3.2 -> 2.3 % (CI -2.8...+0.9) |
| page_corners_v3 (trained on these photos) | Mendeley | 19.4 -> 20.7 % (CI -1.3...+4.2) | 18.8 -> 18.1 % (CI -2.9...+1.6) |
| page_corners_v3 | SmartDoc | 1.9 -> 2.3 % (one page) | 1.4 -> 1.9 % (one page) |

With OpenCV's area resize instead of the app's box shrink (the run the decision was taken on): fair Mendeley tilt > 4 degrees
-4.3 points (CI -7.1...-1.3), wrong -4.9 (CI -7.8...-2.3); SmartDoc unchanged. **Caveats:** the model trained on 769 of
Mendeley's 1,078 photos (v3 trained on all of them, so v3's own numbers on these photos are optimistic by about 7 points, and the
second table compares a judge that has seen them with one that partly has: there Mendeley tilt > 2 degrees goes 29.4 -> 32.4 %,
CI -0.3...+5.8, which is the one direction to watch on the device); about 1
in 8 Mendeley misses are label errors; none of this is measured on the owner's phone. Time: 13.2 ms on the desktop (one thread;
v3 2.8 ms), so roughly 100-150 ms on a mid phone, once per still. A 192-pixel version at v3's cost (`lite_a`) was trained and
measured and did not reach the same gain (`audit3/S4.md`).

## page_mask_v2 (round 4, S8, 2026-11-15)

**What changed.** The same network (`SegNet`) 1.25 times as wide, trained by `segtrain.py --width 1.25 --steps 40000 --aug 0.5` (seed 0,
RTX 2080, 2 h 15 min) on the same fair pool as v1, with light, contrast, blur and sensor noise added on the GPU to half the frames. The last
checkpoint is exported; none was chosen on the test photographs. Contract unchanged (`luma` 256 in; `coords`, `presence`, `mask` out).
3.53 MB (v1 2.32 MB: the APK grows by 1.21 MB); single-thread ONNX Runtime on the desktop about twice v1's time per run.

**How the app uses it.** As v1, and also for the look again inside the still: `StillOutline.redetect` goes through `detectStill`, so
the crop around the first outline is judged by the mask too (two mask runs per still). With page_corners_v3 alone there, the mask's
better first outline was thrown away, which is why v2 alone (first look only) measured no better than v1 through the chain.

**Measured** through the app's own Kotlin still chain on S1's held-out photographs (Mendeley 309, SmartDoc *005 216) and 617 held-out
no-page photos, `tools/train/outline/` (R4 report S8): see the round-4 report's "what ships" table. Against the chain with v1 judging
the first look only (and the same round-4 fixes): Mendeley wrong outlines 46.6 -> 44.7 %, tilted over 2 degrees 31.8 -> 28.9 %, over 4
degrees 21.0 -> 17.7 %; SmartDoc wrong 14.4 -> 13.0 %, over 4 degrees 1.9 -> 1.4 %; false pages 14.1 -> 13.3 %. A v1-sized retrain
(width 1.0, 50,000 steps, `mask_c`) was measured and did not reproduce the gain. The first look's own disagreement (the largest corner
distance between the mask's outline, its corner head and page_corners_v3, `MlStillJudge.Judged.spread`) feeds the outline check.

## OCR measurements (`PP-OCRv5` mobile detector + Latin recogniser, M1 1.8)

Both files are PaddlePaddle's own ONNX exports, bundled unmodified and hash-checked when loaded
(`PaddleRecognizer.DETECTOR_SPEC`, `RECOGNISER_SPEC`). The dictionary is the one in the recogniser's `inference.yml`,
written out one character per line by `tools/ocr/extract_dict.py`. The engine around them is our own Kotlin: DB
post-processing without OpenCV (`DbPostProcessor`), CTC greedy decoding with character positions (`CtcRecogniser`), and
the XY-cut reading order (`engine/ocr/api: ReadingOrder`).

Measured on the host through ONNX Runtime (`OcrFixtureTest`), over six A4 pages at 200 dpi that
`tools/ocr/make_fixtures.py` renders from known text in four system fonts:

| Page | Character error rate |
|---|---|
| Prose, serif (Georgia 38 px) | 0.0 % |
| Prose, sans (Arial), turned 1.2 degrees, blurred, noisy, lit from one side | 0.0 % |
| Accents and currency (Calibri): umlauts, cedilla, acute, grave, euro, Polish letters | 0.0 % |
| Two columns of prose | 0.0 %, left column read before the right |
| Small print (Arial 25 px, about 9 pt) | 0.0 % |
| Receipt (Courier, narrow, wide label/figure gaps), turned and noisy | 0.0 % |

Time on the host: 0.5 - 1.6 s per page. On the Android emulator (x86_64, one thread) a page takes several seconds; no phone
has been measured, so the plan's 1.5 s/page sign-off is **open**.

**What this does not say.** These are rendered pages, so the text is clean by construction and the fonts are the machine's;
they are not photographs of paper, handwriting, or other scripts. The plan's gate (Latin CER <= 2 % on the eval corpus)
needs a photographed corpus that does not exist yet, and until it does this number is evidence the engine works, not a
claim about what users will see. The Latin dictionary covers the accented letters of western, central and northern
Europe, Turkish, Vietnamese and others; Cyrillic, Greek, Arabic, Indic, Thai, Korean and CJK need the packs of task 1.9.

## Orientation measurements (`doc_orientation_v1`, M1 1.6)

`doc_orientation_v1.onnx` is PaddleOCR's `PP-LCNet_x1_0_doc_ori` (Apache-2.0) as published, bundled at 6.8 MB. It takes a
224 px centre crop and answers 0/90/180/270. The app feeds it luminance replicated into three channels.

| Measure | Result |
|---|---|
| Correct turn, 64 rendered test pages (16 pages x 4 turns, several type styles) | 61 / 64 (95 %) |
| Correct turn, photographed pages told in all four turns (`tools/train/corner_refiner/S3.md` at tag v1.0.2, held out) | Mendeley 73 %, SmartDoc 82 % |
| Plan target | >= 98 % on the eval corpus - **not met** |

The model finds the axis and loses the way up: 0/180 and 90/270 make up most of its errors, and it called 19 % of upright
photographed pages upside down. Its answers stop at about 0.94, so the number is no probability.

The model's confidence gates the decision (`OrientationStage.minConfidence`): a page it is unsure of is left as it is. A half
turn has its own bar (`OrientationStage.HALF_TURN_CONFIDENCE`) and needs the mean of nine closer crops to agree
(`PageOrientationClassifier.confirmsHalfTurn`). A person's rotation always wins (`RotationSource.USER`).

R4 F1 (2026-11-14), held out: DocUNet's 130 flatbed scans and 130 aligned phone photographs in all four turns (evaluation only):
the app's input (640 px luminance, box-read crop) 98.8 % and 99.0 % correct, the official one (RGB, bilinear short side 256) 97.7 % and
97.1 %; with `OrientationStage`'s rule no page was turned wrongly and 23 of 1,040 were left as they were, and no upright page was
turned. CORD receipts (195 x 4 turns): 93.6 % turned right, 6.0 % left alone, 0.4 % (3) turned wrongly. Kept as it is.

## shadow_light_v1: the colour looks' shadow model (SH1, 2026-11-05)

**Why.** The classic lighting pass (`filters.cpp removeShadows`) divides the page by a grey closing of itself, floored at 55 % of
the paper so that dark printed designs are not bleached. Any shadow deeper than that floor stayed as a grey patch (S6-D01:
paper flatness 27 with a hand or gutter shadow against 0.5 without). A lower floor (S6's option B) washed dark printed designs out.
A shadow and a dark printed area look the same to a closing; telling them apart needs to see the page.

**Published models first.** None fits. DocShadow (FSENet, SD7K weights, MIT) is 118 MB and takes 7-8 s per megapixel on a
desktop CPU (4 threads); on the real pages it removes a soft hand shadow but not a hard sunlit one (p130). BGShadowNet and its RDD
dataset carry no licence; BEDSR-Net has only an unlicensed unofficial port; ShaDocNet and ShaDocFormer have no public code;
LP-IOANet (Samsung, mobile, ICASSP 2023) released no code. The Kligler, Jung and OSR benchmark sets state no licence. So the
model is trained here.

**What it is.** `tools/train/shadow_light/net.py` `LightNet`: a 6-level U-Net (16-96 channels, a global-context gate, a cheap
full-size branch), 530 k parameters, 0.85 G multiply-adds, opset 17. Input `page` [1,3,384,384]: the page squashed square, each
cell the mean of the pixels it covers (`NativeFilters.lightingInput`), 0-1. Output `lighting` [1,3,384,384]: the light falling on
the page, 1 = the best-lit paper; the exported graph gives the three channels one value, the luminance of the network's answer.

**How the app uses it** (`MlShadowLight`, `PageLighting`, `AndroidImageOps.relight`; `FilterOp.Shadows.learned`). Magic Color
and Lighten only. At their shadow step the page is squashed and the model answers. If the darkest 2 % of the answer is at least
0.75 (`NO_SHADOW_FLOOR`) the page has no shadow and the classic pass runs alone, byte for byte as before. Otherwise
`NativeFilters.relight` lifts the page by the answer, drawn up to full size, and the classic pass then evens out what is left
without lifting anything above the paper (`removeShadows(afterRelight = true)`). The lift (round 2, after the first version
tinted shadows and made colour speckle and rims):
- luminance takes the full lift, at most 4x (deeper than that is mostly sensor and JPEG noise);
- colour is lifted at most 1.8x (what the classic pass could do) and only from a 4-pixel smoothed colour, so colour noise is not
  multiplied into speckle;
- a lifted pixel that is nearly grey (smoothed colour under 15-35 % of its luminance) takes the colour of the evenly lit paper,
  so a shadow's own tint (blue skylight, warm bounce light) does not become a patch; stamps, pen and photos keep their colour;
- lifted wiggles smaller than 1.5 levels of the original are dropped and edges over 5 levels kept (noise out, print in).
No file, a file that fails its hash, or five failed runs: the classic pass alone. Renders are made again once: `filters-6`.

SH2 (`filters-7`): the classic pass after it reads a clearly coloured area by its brightest channel (a red cover is not a shadow), and whiten leaves a page whose paper is a strong colour unstretched and stretches coloured areas without the ink gamma; a red cover no longer turns pink. Pale coloured paper (a pink form) is still made white by Magic Color's white balance, by decision (SH2-D01, option A).

**Training** (`gen.py`, `pregen.py`, `train.py`, RTX 2080). Synthetic pages: real page photographs from the detector sets (warped
by their labelled corners, light evened out, only well-lit ones; every 20th held out) or drawn pages (text, tables, stamps,
highlighter, Open Images photographs, dark printed blocks and full-bleed dark covers), lit by gradients, hand / phone / head /
arm / blob shadows (edges from hard to very soft, 15-85 % light, tinted) and book gutters, then shot (exposure, cast, blur,
noise, JPEG). Target: the lighting itself. 20,000 pages, 16 epochs (r3); then 8,000 hard negatives (dark printed cards,
coupons and covers, 60 % of them under even light) and 12 more epochs on all 28,000, with errors that darken the lighting
weighted twice (r5, shipped): r3 had washed out a dark coupon (p430) and a navy card (p031).

**Measured.** Look = Magic Color through the host build of `filters.cpp` (`audit3/SH1-work`, `eval_cast.py`, `rim.py`). Synthetic:
40 held-out pages (other content, other seeds) plus S6's four, each also shot under even light with the same camera noise; the
reference is the same look, without its shadow step, on the evenly lit shot. CIE76 delta-E to the reference; paper flatness =
std of the output's luminance on bare paper (the reference's own: 2.2); paper colour = mean |a*| and |b*| on paper; blob = the
98th percentile of the colour of 32-pixel paper blocks; glow = paper luminance 3-30 px beside a dark object minus 60-150 px away.

| Synthetic, Magic Color (44 pages) | Today | First version (round 1) | Shipped (round 2) |
|---|---|---|---|
| Delta-E, whole page | 10.0 | 6.0 | 5.6 |
| Delta-E inside the shadow | 18.2 | 6.5 | 5.8 |
| Paper flatness (std) | 25.0 | 5.3 | 4.0 |
| Paper colour, mean abs a*, b* | 0.96, 1.87 | 1.06, 1.74 | 0.83, 1.42 |
| Colour blobs (98th percentile of block colour) | 7.6 | 7.0 | 5.7 |
| Grain on paper in the shadow (std of fine detail) | 4.5 | 4.6 | 3.1 |
| Glow beside dark objects, worst page (design_shadow_02) | 13.5 | 40.4 | 3.8 (the same 3.8 as today, on a page with no shadow) |
| Delta-E on the ring along the shadow's edge (halo) | 6.5 | 6.5 | 6.5 |
| Delta-E inside dark printed areas | 8.6 | 9.3 | 8.9 |
| Delta-E on stamps, highlighter, pen and photos | 20.4 | 19.9 | 20.1 |
| Pages with no shadow (dark designs 10, text 6) | | identical | identical |

Still worse than today: on book-gutter pages, dark print and colour inside the gutter come out lighter (delta-E 10.2 to 13.7 and
23.2 to 27.0), because they are now lit like the rest of the page.

Real pages: S6's 110 labelled photographs (no ground truth), Auto's look. The model runs on 36 of them; on the others it finds no
shadow and the output is unchanged.

| Real pages where the model runs | Today | First version | Shipped |
|---|---|---|---|
| 8 shadowed (hand, person, phone, low light): paper flatness | 15.0 | 5.3 | 5.0 |
| Same 8: paper colour, mean abs a*, b*; blobs | 1.31, 2.74; 11.6 | 1.25, 3.05; 12.6 | 0.67, 1.28; 6.0 |
| p130 (person's shadow in sunlight): paper colour a*, b*; blobs | 2.7, 7.1; 19.8 | 2.4, 8.8; 25.2 | 0.2, 0.4; 2.5 |
| p518 (a hand's shadow and the hand itself): paper colour; blobs | 3.3, 8.6; 34.6 | 2.7, 9.2; 46.2 | 1.5, 4.7; 22.5 |
| 28 others without a real shadow: paper colour; blobs | 1.70, 3.25; 16.4 | 1.73, 3.32; 16.7 | 1.47, 2.64; 13.9 |
| Dark printed designs p430, p420 | | unchanged (no shadow found) | unchanged |

Pages that came out slightly worse than today on paper colour: p040 (a person's shadow over glossy paper that reflects a window:
mean a*, b* 0.6, 0.6 to 1.3, 1.7; the reflection, which is not a shadow, is lifted with the page) and p000 (blobs 50 to 55, a
finger at the edge of a colour page). Contact sheets for the owner: `audit3/SH1-work/shadow_before_after_v2.jpg` (original,
today's Auto, new Auto); round 1's is `shadow_before_after.jpg`.

**Speed** (desktop CPU, host build): the model 30 ms on one thread, 11 ms on four; the squash 10 ms; the lift 277 ms on an A4 page
at 300 dpi and 381 ms on 12 MP. Not yet measured on a phone.

**Not yet known.** No phone timing; no owner photographs (the real set is the detector sets' pages). Whiteboard, Receipt and B&W
keep the classic pass. Lighten was measured with the first version only (whole page 11.1 to 6.0 delta-E).

**Real shadows, held out (R4 F1, 2026-11-14).** Jung's 87 real shadowed document photographs with shadow-free targets (BEDSR-Net
release; no licence stated, evaluation only), through the host build of `filters.cpp`; reference = the same look on the shadow-free
photo; CIE76 delta-E inside the shadow (whole page): Magic Color 6.39 (4.84) against 7.41 (5.43) with the classic pass alone, Lighten
9.87 (7.43) against 11.17 (8.08), Whiteboard 6.62 (5.04) against 7.72 (5.67), Receipt 5.41 (4.07) against 5.72 (4.30); paper chroma
inside the shadow, Magic Color 1.65 against 3.25. No retrain: the model beats the classic pass on every measure. Whiteboard and Receipt
now take it too (F1-D01); B&W keeps the classic pass (4.48 to 4.39 is not worth the run).

## Running ONNX Runtime on the host on Windows

ONNX Runtime's desktop build needs the Microsoft C++ runtime at **14.40 or newer**. The runtime DLLs that ship inside a
JDK are older (14.36 in JDK 24.0.2), and the JVM loads *its own* `msvcp140.dll` first, so a Gradle test that loads ONNX
Runtime dies with `EXCEPTION_ACCESS_VIOLATION` in `msvcp140.dll`. The build looks for `OPENSCANNER_ORT_JAVA_HOME`: a copy
of the JDK with `msvcp140.dll`, `vcruntime140.dll` and `vcruntime140_1.dll` replaced by the ones in `System32`. The
original JDK is untouched. Linux and macOS need nothing, and neither does the Android build.
