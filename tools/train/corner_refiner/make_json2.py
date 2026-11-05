"""Round 2 of S1.json: licence gate, focal length, re-detection, outline check."""
import json, os
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "S1.json")
A = "S1 Straight scans"
items = {i["id"]: i for i in json.load(open(OUT))}
items["S1-001"]["detail"] = (
    "A2-D02. 150,833-param heatmap CNN (610 KB, sha 177842619f5c...8ac4f) on 128-px mirrored patches of the 640-px still; "
    "held-out corner error median 3.19->1.21 px, p90 26.8->11.4 px. Then QuadRefiner at band 0.03. Trained only on CC BY 4.0 "
    "data (Mendeley corners 769, SmartDoc ch1 855, CORD 279; licences checked on the official pages), seed 0. Held out, full "
    "S1 chain: SmartDoc tilt>2deg 19.0->3.7 %, >4deg 14.4->2.3 %; Mendeley >2deg 36.3->30.4 %, >4deg 23.8->21.1 %. Needs "
    "CROSS S1-C01 to be called in the app.")
items.pop("S1-D01", None)
new = [
    dict(id="S1-006", area=A, title="The detector looks again at the still cropped to its first outline (grown 15 %)",
         severity="P1", kind="accuracy", status="fixed",
         files=["core/domain/src/main/kotlin/app/openscanner/core/domain/imaging/StillDetector.kt:142"],
         detail="Held out, with the corner model and narrow fit after it: SmartDoc tilt>2deg 7.9->3.7 %, >4deg 6.5->2.3 %, "
                "keystone p95 10.3->3.7 %; Mendeley >2deg 34.0->30.4 %, >4deg 23.8->21.1 %, corner p95 54->44 %. Grow 25 % was "
                "worse (SmartDoc 5.1 %, Mendeley 33.0 %). One more detector run, ~20-30 ms on a phone."),
    dict(id="S1-007", area=A, title="Stills were detected through the preview's frame tracker", severity="P2", kind="bug",
         status="fixed",
         files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/DocumentDetector.kt:100",
                "engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/FrameTracker.kt:70",
                "feature/camera/impl/src/main/kotlin/app/openscanner/feature/camera/impl/CameraViewModel.kt:1494"],
         detail="TrackedDetector.detect answers two calls in three by tracking, so registry.detect on a still could return the "
                "preview's tracked quad and then reset the tracker onto the still. New detectUntracked on DocumentDetector and "
                "DetectorRegistry, used for every still (StillOutline.detect, the re-detection, CameraViewModel.outlineInStill)."),
    dict(id="S1-008", area=A, title="Warp and aspect estimate accept the camera's focal length (S1-D01 imaging side)",
         severity="P1", kind="accuracy", status="fixed",
         files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/PerspectiveGeometry.kt:31",
                "engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/CameraFocal.kt:1",
                "engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/ImageOps.kt:28",
                "engine/imaging/native/src/main/kotlin/app/openscanner/engine/imaging/native/AndroidImageOps.kt:88"],
         detail="estimateAspect(..., focalPx) replaces the recovered focal; ImageOps.warpNative(..., focalOfLongEdge) scales a "
                "share of the long edge to the decode; CameraFocal turns CameraCharacteristics values into that share. Falls back "
                "to today's estimate when absent. SmartDoc good corners: aspect p50 1.7->0.4 %, p90 8.5->1.5 %; must be within "
                "~5 %. Tests: CameraFocalTest (5), PerspectiveGeometryTest. Camera side is CROSS S1-C05."),
    dict(id="S1-009", area=A, title="Outline check flags outlines that are probably not the page", severity="P1",
         kind="accuracy", status="fixed",
         files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/OutlineCheck.kt:1",
                "core/domain/src/main/kotlin/app/openscanner/core/domain/imaging/StillDetector.kt:104"],
         detail="Mean z-score of the corner model's move, perimeter edge support and weakest-side support. Held out (519, 17 % "
                "bad = corner >8 % or tilt >4deg): AUC 0.83; flags 10 % of good and 47 % of bad (Mendeley 45 %, SmartDoc 58 %). "
                "Without the corner model, weakest side <0.3: 10 % of good, 43 % of bad. Threshold fitted on the same photos. "
                "StillOutline.refineChecked returns CheckedOutline(quad, doubtful); the camera must use it (S1-C06)."),
    dict(id="S1-C05", area=A, title="Record the camera's focal length at capture and pass it to the warp", severity="P1",
         kind="accuracy", status="cross",
         files=["feature/camera/impl CameraFacade / CameraViewModel shutter path", "core/model Recipe", "core/data migration",
                "core/domain/src/main/kotlin/app/openscanner/core/domain/imaging/Steps.kt:40"],
         detail="Read LENS_INTRINSIC_CALIBRATION[0] (API 28+, pre-correction active-array px) or CaptureResult.LENS_FOCAL_LENGTH "
                "(else LENS_INFO_AVAILABLE_FOCAL_LENGTHS[0]) with SENSOR_INFO_PHYSICAL_SIZE.width and "
                "SENSOR_INFO_PIXEL_ARRAY_SIZE.width; crop = the shot's SCALER_CROP_REGION (else SENSOR_INFO_ACTIVE_ARRAY_SIZE). "
                "CameraFocal.ofLongEdge(focalMm, sensorWidthMm, pixelArrayWidth, crop.width(), jpegWidth, jpegHeight) in sensor "
                "orientation, or CameraFocal.fromSensorPixels(fx, crop.width(), jpegWidth, jpegHeight). Use the physical "
                "camera's characteristics on a logical multi-camera, else skip. Store as Recipe.focalOfLongEdge: Float? (null "
                "for imports/old pages); WarpStep then passes it to warpNative(focalOfLongEdge = ...)."),
    dict(id="S1-C06", area=A, title="Open the crop check with the editor when the outline is doubtful", severity="P1",
         kind="ux", status="cross",
         files=["feature/camera/impl/src/main/kotlin/app/openscanner/feature/camera/impl/CameraViewModel.kt:1509"],
         detail="In outlineInStill call StillOutline.refineChecked(detectors, still, chosen) instead of refineOn; carry "
                "doubtful into CropCheck; when doubtful open the crop check even if checkCropAfterShot is off, editor active, "
                "with a new string such as 'Check the corners: the page edge was not clear here'."),
    dict(id="S1-D02", area=A, title="Retrain the page detector for the wrong-object misses", severity="P1", kind="accuracy",
         status="decision", files=["tools/train/detector/real.py:60", "tools/train/detector/model.py:1"],
         detail="Cleared data: ~11,500 page photos in 35 sets + 20,292 no-page photos, all CC BY 4.0 / CC BY 2.0 / MIT / PD, "
                "pool pre-drawn (393 K frames), v2c trained in 31 min on the RTX 2080. v3 already trained on every Mendeley "
                "photo and still misses 22 % by >8 %, so the same recipe at 192 px will not fix it; re-detection on the crop "
                "(shipped) recovers part, which points at resolution and competing objects. No candidate trained: a fair test "
                "needs the S1 hold-out excluded for a baseline and a candidate (~1 h pool + 2 x 35 min GPU; ~10 h on CPU).",
         options=[dict(key="A", label="256-320 px candidate with a 64-px heatmap, same cleared data, S1 hold-out excluded, "
                                      "against a baseline trained the same way",
                       detail="Live detector ~20->~40 ms per frame; tracking keeps the preview smooth"),
                  dict(key="B", label="Keep 192 px; train a second-best outline for a one-tap swap in the crop check",
                       detail="Needs UI"),
                  dict(key="C", label="Stop at re-detection + outline check", detail="Shipped now")], recommend="A"),
    dict(id="S1-D03", area=A, title="What the camera does with a doubtful outline", severity="P2", kind="ux",
         status="decision", files=["feature/camera/impl"],
         detail="OutlineCheck flags ~47 % of wrong outlines at 10 % false alarms.",
         options=[dict(key="A", label="Open the crop check with the editor active and a short line", detail="S1-C06"),
                  dict(key="B", label="A, and hold auto-capture while the live frame is doubtful",
                       detail="Needs the check on preview frames (~30 ms each)")], recommend="A"),
    dict(id="S1-L01", area=A, title="Licence gate: corner_refiner_v1 training data cleared", severity="P1", kind="code",
         status="fixed",
         files=["engine/imaging/ml/src/main/assets/models/detector/corner_refiner_v1.credits.tsv"],
         detail="Mendeley corners v3: CC BY 4.0 (data.mendeley.com/datasets/x3nm4cxr83/3). SmartDoc 2015 ch1: CC BY 4.0, "
                "attribution by citing the ICDAR 2015 paper, no research-only clause (github.com/jchazalon/smartdoc15-ch1-dataset). "
                "CORD: CC BY 4.0 (github.com/clovaai/cord). DocCornerDataset was never a training source (evaluation only in "
                "A2, unused in S1). No retrain needed.",
         sources=["https://data.mendeley.com/datasets/x3nm4cxr83/3", "https://github.com/jchazalon/smartdoc15-ch1-dataset",
                  "https://github.com/clovaai/cord"]),
]
for n in new:
    items[n["id"]] = n
items["S1-C02"]["detail"] += (" Row text: | `corner_refiner_v1` | Page corner refinement, second stage (FR-CAP-002, S1) | "
                              "AGPL-3.0-or-later (trained here); training photographs CC BY 4.0 (Mendeley corners 769, SmartDoc "
                              "ch1 855, CORD 279), credited | 0.61 MB | **Bundled** (`17784261...8ac4f`) | Trained by "
                              "`audit/S1-work/cnn_train.py` (seed 0, 30 epochs, CPU); held out: corner error at 640 px median "
                              "3.19 -> 1.21 px, p90 26.8 -> 11.4 px |")
items["S1-C04"]["detail"] = items["S1-C04"]["detail"].replace("calib.py.", "calib.py, gate.py, gate_fit.py.")
order = sorted(items.values(), key=lambda i: (["fixed", "cross", "decision", "deferred"].index(i["status"]), i["id"]))
json.dump(order, open(OUT, "w"), indent=1)
from collections import Counter
print(len(order), Counter(i["status"] for i in order))
