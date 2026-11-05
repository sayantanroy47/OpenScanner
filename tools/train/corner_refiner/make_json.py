import json, os
A = "S1 Straight scans"
items = [
    dict(id="S1-001", area=A, title="Second-stage corner CNN + narrow QuadRefiner put still corners on the page", severity="P1",
         kind="accuracy", status="fixed",
         files=["engine/imaging/ml/src/main/kotlin/app/openscanner/engine/imaging/ml/MlCornerRefiner.kt:1",
                "engine/imaging/ml/src/main/assets/models/detector/corner_refiner_v1.onnx",
                "engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/DocumentDetector.kt:117",
                "engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/FrameTracker.kt:68",
                "engine/imaging/ml/src/main/kotlin/app/openscanner/engine/imaging/ml/MlDocumentDetector.kt:50",
                "core/domain/src/main/kotlin/app/openscanner/core/domain/imaging/StillDetector.kt:96",
                "feature/camera/impl/src/main/kotlin/app/openscanner/feature/camera/impl/CameraViewModel.kt:1455"],
         detail="A2-D02. 150k-param heatmap CNN (610 KB) on 128-px mirrored patches of the 640-px still; held-out corner error "
                "median 3.19->1.21 px, p90 26.8->11.4 px. Then QuadRefiner at band 0.03. Held-out SmartDoc: tilt>2deg 19.0->7.9 %, "
                ">4deg 14.4->6.5 %, corner p50 2.26->0.72 % of diag, keystone p90 11.2->3.2 %. Held-out Mendeley: corner p50 "
                "2.41->1.64 %, >2deg 36.3->34.0 %, >4deg unchanged 23.8 % (gross detector misses dominate). ~60 ms/still on a "
                "phone (estimate). Needs CROSS S1-C01 to be called in the app.",
         bestInClass="Dropbox: learned edge map + line fitting; second-stage refinement on the still.",
         sources=["https://dropbox.tech/machine-learning/fast-and-accurate-document-detection-for-scanning"]),
    dict(id="S1-002", area=A, title="Aspect bound widened from +-8 % to +-25 %: steep A4 pages keep their shape", severity="P1",
         kind="accuracy", status="fixed",
         files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/PerspectiveGeometry.kt:70"],
         detail="SmartDoc A4 aspect error p50 8.85->4.55 % (whole set, shipped corners), 9.56->2.78 % held out with S1 corners; "
                "Mendeley 3.67->3.53 %. +-15 % worse on SmartDoc, +-50 % no better. Optional focalPx parameter added (S1-D01)."),
    dict(id="S1-003", area=A, title="Automatic deskew switched off (A2-D01); quarter-turn model and manual slider kept",
         severity="P1", kind="accuracy", status="fixed",
         files=["core/domain/src/main/kotlin/app/openscanner/core/domain/pipeline/OrientationStage.kt:36",
                "core/domain/src/main/kotlin/app/openscanner/core/domain/pipeline/DocumentPipeline.kt:206"],
         detail="OrientationStage.decide never returns a straighten angle; a person's angle in the recipe is kept; with no "
                "classifier the orientation render is skipped. Test OrientationStageTest."),
    dict(id="S1-004", area=A, title="Renders at the page's native resolution, never upscaled, short edge <= 2480 (A2-D04)",
         severity="P2", kind="accuracy", status="fixed",
         files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/RenderSize.kt:1",
                "engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/ImageOps.kt:28",
                "engine/imaging/native/src/main/kotlin/app/openscanner/engine/imaging/native/AndroidImageOps.kt:81",
                "core/domain/src/main/kotlin/app/openscanner/core/domain/imaging/Steps.kt:24"],
         detail="WarpStep's fixed 2480 width removed. Size = the page's best-resolved direction in the 3508 decode; short edge "
                "capped at 2480 so A4 is <= 2480x3508 either way (landscape A4 300 dpi instead of 212); long receipts keep their "
                "width under the pixel budget (a literal 3508 long cap would make a 1:6 receipt 585 px wide). Preview = 0.4x "
                "native. Test RenderSizeTest."),
    dict(id="S1-005", area=A, title="QuadRefiner takes a band parameter (NARROW_BAND 0.03)", severity="P3", kind="code",
         status="fixed", files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/QuadRefiner.kt:72"],
         detail="The full band after the CNN locked onto text blocks parallel to the edge (SmartDoc corner p50 2.02 % vs 0.72 %). "
                "Test added."),
    dict(id="S1-C01", area=A, title="Wire MlCornerRefiner into the detector registry", severity="P1", kind="accuracy",
         status="cross", files=["app/src/main/kotlin/app/openscanner/app/AppContainer.kt:1393"],
         detail="Add to MlDocumentDetector(...): corners = MlCornerRefiner(runtime = ortRuntime, modelBytes = "
                "{ application.assets.open(CornerRefinerModel.ASSET_PATH).use { it.readBytes() } }), with imports "
                "app.openscanner.engine.imaging.ml.MlCornerRefiner and app.openscanner.engine.imaging.ml.CornerRefinerModel. "
                "Without it the model is bundled but not called."),
    dict(id="S1-C02", area=A, title="Register corner_refiner_v1 in docs/models.md and its credits on the Licences screen",
         severity="P2", kind="code", status="cross",
         files=["docs/models.md:46", "engine/imaging/ml/src/main/assets/models/detector/corner_refiner_v1.credits.tsv"],
         detail="AGPL-3.0-or-later (trained here), 0.61 MB, sha 177842619f5c96efeef162e97f6e0645eafd8bff89f42b05f9bca098bbb8ac4f; "
                "CC BY 4.0 data: Mendeley 769, SmartDoc 855, CORD 279."),
    dict(id="S1-C03", area=A, title="Bump EngineVersions.WARP so old fixed-width renders are redone", severity="P2", kind="code",
         status="cross", files=["core/model EngineVersions.WARP"],
         detail="The native-size warp and the new aspect bound change render output; renders cached under the old version stay "
                "2480 wide until re-rendered."),
    dict(id="S1-C04", area=A, title="Copy the corner-model training scripts into tools/train/corner_refiner", severity="P3",
         kind="code", status="cross", files=["tools/train/"],
         detail="From audit/S1-work: s1lib.py, cnn_data.py, cnn_train.py, cnnref.py, evalq.py, base.py, calib.py. Split = "
                "s1lib.holdout (SmartDoc *005 documents + SHA-1 30 % of Mendeley)."),
    dict(id="S1-D01", area=A, title="Give the warp the camera's focal length for the page shape", severity="P1",
         kind="accuracy", status="decision",
         files=["engine/imaging/api/src/main/kotlin/app/openscanner/engine/imaging/PerspectiveGeometry.kt:31"],
         detail="SmartDoc good corners: aspect p50 1.7 % -> 0.4 %, p90 8.5 -> 1.5 % with the true focal; +3 % paper snap "
                "0.33/0.43 %. The focal must be within ~5 % (at +-10 % it is worse than unknown).",
         options=[dict(key="A", label="CameraCharacteristics focal in px, stored in the recipe at capture",
                       detail="LENS_FOCAL_LENGTH x pixel array / SENSOR_INFO_PHYSICAL_SIZE scaled to the still crop; new recipe "
                              "field (core/model, core/data); imports null"),
                  dict(key="B", label="EXIF FocalLengthIn35mmFilm",
                       detail="Conventions differ ~10 % (J500F: 3339 px by diagonal vs 3653 px from labels): risky"),
                  dict(key="C", label="Keep the +-25 % bound", detail="Shipped now")], recommend="A"),
    dict(id="S1-D02", area=A, title="Detector gross misses are now most of the remaining tilt", severity="P1",
         kind="accuracy", status="decision",
         files=["engine/imaging/ml/src/main/assets/models/detector/page_corners_v3.onnx"],
         detail="22 % of Mendeley outlines are >8 % of the page off (wrong object, hand, page leaving the frame); they hold 49 % "
                "of pages tilted >2 deg. No local refiner can fix them.",
         options=[dict(key="A", label="Retrain the detector at 256-320 px with harder clutter",
                       detail="Keep corner_refiner_v1 as stage two"),
                  dict(key="B", label="Keep a second outline hypothesis for a one-tap swap in the crop check", detail="UX change"),
                  dict(key="C", label="Rely on the crop check", detail="Current")], recommend="A"),
    dict(id="S1-R01", area=A, title="Rejected: rectified-space iterative refinement (approach 1)", severity="P3",
         kind="accuracy", status="deferred", files=["audit/S1-work/rectref.py"],
         detail="Measured, not shipped: after QuadRefiner Mendeley >2deg 34.8->32.9 %, SmartDoc 17.1->12.6 %, but no gain after "
                "the CNN; full-resolution passes no gain (Mendeley 34.4->35.4 %)."),
    dict(id="S1-R02", area=A, title="Rejected: paper-size snapping without a known focal; text-line correction (approach 4)",
         severity="P3", kind="accuracy", status="deferred", files=["audit/S1-work/aspect_eval.py"],
         detail="Snapping on the shipped estimate: Mendeley 1.16->1.05-1.10 %, SmartDoc unchanged or worse; useful only with "
                "S1-D01. Text-line deskew: A2 correlation 0.17, stays off."),
    dict(id="S1-X01", area=A, title="Time the corner model on the release APK on a 4 GB phone", severity="P2", kind="perf",
         status="deferred", files=[], detail="Estimate ~60-70 ms per still (desktop 6 ms x 10)."),
    dict(id="S1-X02", area=A, title="Confirm on ~50 labelled full-resolution owner-phone captures", severity="P2",
         kind="accuracy", status="deferred", files=[], detail="The public sets are older phones and video frames."),
]
out = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "S1.json")
json.dump(items, open(out, "w"), indent=1)
print(len(items), out)
