# Training data for the page detector (2026-10-14)

Goal: real photographs and no-page photos for retraining `page_corners_v1` (task 1.3-13), with a licence that
allows shipping the trained weights in the `foss` and `play` builds. Licences below were read from each
publisher's own page or licence file unless marked otherwise. See [`docs/models.md`](../../models.md) for why
DocQuadNet256 was measured and excluded instead.

## `DocCornerDataset` (mapo80, Hugging Face): a bundle, so it is decided part by part

The card's licence field is `other`. It compiles MIDV, SmartDoc, COCO negatives and about 40 Roboflow Universe
projects. Each part carries its own terms:

| Part | Licence (as found) | Use for training a shipped model |
|---|---|---|
| MIDV-500, MIDV-2019 | "Research use" (card); no licence file found | **No** |
| SmartDoc 2015 Challenge 1 | **CC BY 4.0** ([Zenodo](https://doi.org/10.5281/zenodo.1230217), [dataset repo](https://github.com/jchazalon/smartdoc15-ch1-dataset)); the card's "research use" is wrong | Yes, cite Burie et al. 2015 |
| COCO negatives | Annotations CC BY 4.0; **images are Flickr, licensed per image**, some non-commercial | Only images whose licence id is not NC |
| Roboflow parts | Per project, below | Per project |
| The card's cleaned corner labels | No licence stated | Take labels from the original projects instead |

Roboflow projects matched by slug on 2026-10-14 (read from each project page; test-split image counts):

| Prefix | Project | Licence | Test images |
|---|---|---|---|
| `filtered_document_segmentation` | freddiews/filtered-document-segmentation | CC BY 4.0 | 285 |
| `idcard_g2wbl` | jj-ks6fe/idcard-g2wbl | CC BY 4.0 | 259 |
| `card_corner` | khanh-tran/card-corner | CC BY 4.0 | 256 |
| `card_4_class` | khanh-tran/card-4-class | CC BY 4.0 | 253 |
| `document_segmentation_tzzh7` | freddiews/document-segmentation-tzzh7 (5,091 images) | CC BY 4.0 | 227 |
| `ktp_sim_passport_segmentation` | visual-intelligence-studio-2/ktp-sim-passport-segmentation | CC BY 4.0 | 203 |
| `segrec` | myworkspace-cvgyw/segrec | CC0 1.0 | 155 |
| `more2` | more-doc/more2 | CC BY 4.0 | 142 |
| `doc_scanner` | doc-scan/doc-scanner | CC BY 4.0 | 136 |
| `cs_invoice` | public-workspace-8btg0/cs-invoice-100 | CC BY 4.0 | 104 |
| `receipt_detection` | jaymendoza/receipt-detection-ywndl (name match only) | CC BY 4.0 | 100 |
| `document_segmentation_v2_gt86h` | lung-x8el1/document-segmentation-v2-gt86h | CC BY 4.0 | 88 |
| `document_segmentation_v2` | greendata/document-segmentation-v2 | CC BY 4.0 | 85 |
| `documents_segmentation` | greendata/documents-segmentation | MIT | 80 |
| `idcard_hghx0` | text-message/idcard-hghx0 | CC BY 4.0 | 75 |
| `receipt_segmentation_z4vqo` | occam/receipt-segmentation-z4vqo | MIT | 75 |
| `test1_2kpgu` | indra-dt1vq/is-test1-w504r-2kpgu | CC0 1.0 | 72 |
| `sdf_n0tlb`, `business_cards_n3hbf`, `bill_segmentation_image_project` | sc-8qaqk/…, labeling-e7pmr/… | No licence on the page | 279 |

Not matched before Roboflow rate-limited the search (HTTP 429): `id_detections` (512), `idcard_final_polygon`
(309), `idcard_jj` (308), `book_page_segmentation_tecgp` (149), `dccc_vn_instseg` (119),
`receipt_detection_9exb2` (115) and about 20 smaller ones. Of the 5,866 test-split pages, **2,595 (44 %) are
from projects confirmed CC BY 4.0, CC0 or MIT**; 75 more are SmartDoc.

Caveats: many card projects hold photographs of real identity documents, which is a privacy question that a CC
licence does not answer. CC BY 4.0 needs attribution per project, so the attributions belong on the Licences screen.

## Other sources

| Dataset | What it is | Licence | Notes |
|---|---|---|---|
| [Document Corner Localization](https://data.mendeley.com/datasets/x3nm4cxr83/3) (Mendeley, 2020) | 1,111 smartphone photos of documents, corners labelled | CC BY 4.0 | Small, real, varied; cite the MVIP 2020 paper |
| [UVDoc](https://github.com/tanguymagne/UVDoc-Dataset) | 20 K pseudo-photorealistic warped pages, with masks | Repo MIT | Backgrounds come from DTD and textures from "various sources", so check their terms; the raw set plus its code can be rebuilt with our own backgrounds |
| [CORD](https://github.com/clovaai/cord) | 1,000 Indonesian receipt photos | CC BY 4.0 | Receipt-region labels to be verified |
| [Doc3D](https://huggingface.co/datasets/StonyBrook-CVLab/doc3D-dataset) | 100 K rendered warped documents | MIT (HF card) | Synthetic; textures from CC sources |
| Open Images V7 | No-page photos | Images CC BY 2.0 per image (verify the per-image metadata), annotations CC BY 4.0 | Filter out classes that look like paper (book, poster, whiteboard…) |
| Inv3D | 3D invoices | Test split CC BY-NC-SA 4.0 | **No** |
| DocUNet, DIR300, WarpDoc | Dewarping benchmarks | No licence found | **No** |
| MIDV-2020 | ID-card video | No licence found | **No** |

## Fetched (2026-10-14)

Scripts in [`tools/train/detector/data/`](../../../tools/train/detector/data/); data under `D:/OpenScannerData/detector`
(or `$OPENSCANNER_DETECTOR_DATA`), never in git. Each `sets/<source>/labels.jsonl` row carries the image's SHA-256,
its corners in `synth.py`'s order, its licence and its attribution. Every set was checked by eye with `contact_sheet.py`.

| Set | Rows | Kept | Notes |
|---|---|---|---|
| `smartdoc15_ch1` | 6,276 pages | every 4th frame, page fully in view | 30 pages on 5 desks: accurate but repetitive |
| `mendeley_corners` | 1,078 pages | 16 dropped (no label file or corner outside) | The most varied: posters, cards, receipts, whiteboards, many surfaces |
| `cord` | 279 receipts | 721 dropped: the receipt runs off the photo | |
| `openimages_negatives` | 12,000 no-page photos | CC BY 2.0 only; 8,883 page-like images excluded by label | General photos, not "phone over an empty desk"; a drawing on a sheet can slip through |

**UVDoc was not fetched.** The repository is MIT, but its finished images put DTD backgrounds (released "for research
purposes") behind page textures that include images generated with DeepFloyd IF (released non-commercial, research
only). Only UVDoc's own captured paper geometry, re-textured and re-backgrounded here, would be clean, and that means
the 24.5 GB raw download.

## Roboflow Universe (fetched 2026-10-15)

The Roboflow connector's export links pointed at files that never appeared (four formats, three projects, ten
minutes of polling), so the zips were taken through the Universe page in the owner's signed-in Chrome (COCO
Segmentation, or COCO for the keypoint sets). Each project's licence was read on its page right before the download
and only CC BY 4.0, Public Domain and MIT were taken. ID-card and passport projects were skipped on purpose
(photographs of real people's identity documents); the two `greendata` projects were downloaded and then excluded
for the same reason (their versions are named after SNILS, passports and INN certificates). Not fetched: `more-doc/more2`
(its export never finished zipping), `trial01/receipt-seg` (no downloadable version), `scribble-page-segmentation` (the
download dialog never loaded).

`data/convert_roboflow.py` turned 31 zips (about 43,000 images) into 29 sets with **3,429 photos**:

| Dropped | Images | Why |
|---|---|---|
| Augmented copies | 21,653 | One copy per original file; Roboflow augments only the train split |
| Page on the photo's edge | 2,616 | A page cut by the frame has no visible corner there (mostly long receipts) |
| Copy of another project's photo | 2,828 | dHash within 10 bits **and** 32x32 thumbnail correlation >= 0.97 |
| Copy of a DocCornerDataset test photo | 2,339 | Same test; the scoreboard's photos come from these projects |
| Outline not four corners | 1,840 | Four-corner fit below IoU 0.92 (curled, torn, rough masks) |
| Not exactly one page | 469 | The detector finds one page |

The copy test was calibrated before use: true copies (stretched, re-encoded, brightened) scored >= 0.995 and were
<= 7 bits apart; the hash alone matched 2.8 % of *distinct* Mendeley page photos at 6 bits, so it was not used alone.
**Caveat for the scoreboard:** the model now trains on sister photos from the same projects as DocCornerDataset's test
split (never the same photos), so that score is no longer fully out-of-distribution; Mendeley, CORD and SmartDoc
background 5 (held out) are the cross-check.

Each row carries its project URL and licence; CC BY 4.0 needs the per-project attribution on the Licences screen.

## Second sweep and label audit (2026-10-15, for v2c)

**More pages.** Three more Roboflow projects (CC BY 4.0): `dty-opi9m/blank-sheet-segmentation` (blank and printed
sheets on many desks and floors), `yihengs-workspace/a4-paper` (one board and one blue sheet, many angles) and
`askes/documents` (receipts and letters; its album covers left out). 104 askes photos were skipped: they are stored
landscape while Roboflow lists them portrait, with no EXIF orientation to say which way they were turned. Eight more
projects were found (`unochapeco/paper`, `personal-project-erdre/paper-segmentation`, `sd-ple9e/paper`,
`my-workspace-juice/documents`, `ptit-ijqe2/documents`, `computer-vision-qxtak/documents`,
`ram-sharma-jtvwo/document-detection-object`, `nexteons/invoice`) but not fetched: Chrome began blocking downloads
from universe.roboflow.com after the first three.

**Label audit.** Contact sheets of every set showed that some publishers drew a bounding box, not the page: an
upright rectangle loose around a tilted page. `convert_roboflow.py` now rejects every outline that is exactly an
upright rectangle (435 photos): all 95 of `yeni-chqwj/receipt-3-segmente`, 74 of `receipt-segmentation/receipt-detection`,
78 of the blank-sheet set and a few elsewhere. **page_corners_v2 trained on these.** Looking at all of blank-sheet and
askes found 16 more wrong outlines (a monitor screen, a fanned magazine, a photo of two people, outlines off the page,
pages the publisher pixelated); they are listed in `data/roboflow_bad_labels.txt` and skipped. Result: **3,914 photos**
in 31 sets.

**Desk-scene negatives.** `fetch_openimages.py --theme surfaces` takes Open Images test photos labelled with a surface
a page is put down on (desk, table, floor, bed, worktop) or what sits around it (mug, pen), not already in
`openimages_negatives`: 8,396. page_corners_v2 called a page in 1,131 of them (13.5 %, against 6.6 % on the
scoreboard's no-page photos), so they are the hard cases. All 1,131 were looked at: 104 do show paper their labels
do not mention (prints, notepads, menus, name cards, a sheet in a typewriter, one ID card). They are listed in
`data/openimages_paper_in_view.txt`, which the fetcher skips; **8,292** kept as `openimages_surfaces`. The 12,000
general negatives were not audited this way (no detector was free of having trained on them).

**Clutter.** SmartDoc's background 5 (objects and cables across the page, a second page-like magazine beside it) was
0 % for every model so far. `real.py` can now lay one to three real objects over a sample (`OPENSCANNER_CLUTTER`):
cut from a no-page photo, shaped like a mug, pen, phone, hand or cable, soft-edged, sometimes shadowed, placed over a
corner, across an edge or on the page, never covering more than 40 % of it; the label keeps the true corners. No-page
samples get them as often.

**Split for v2c** (`OPENSCANNER_HOLDOUT=final`): every page photo trains except background 5's `*005` documents
(133 frames, one document of each of the six types), kept as the clutter check; 3 % of the no-page photos stay out to
watch false pages. Nothing else is held out, so the run exports its last checkpoint (`train.py --export-last`).
