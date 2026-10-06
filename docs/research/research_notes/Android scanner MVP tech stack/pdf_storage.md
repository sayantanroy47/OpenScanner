# PDF Generation, Image Codecs and Local Storage/Search for OpenScanner (state as of 2026-10-06)

Scope: (a) the PDF writing engine for the MVP's searchable-PDF export and how well it carries forward to the later MuPDF-based PDF suite, (b) image compression inside PDFs and import/export codecs, (c) local DB + full-text search, plus size prediction and storage safety. Versions were checked against primary release pages where possible. Where a release page did not show a year or a date, that is called out.

---

## Q1. Which PDF engine should write scan PDFs with an invisible, word-aligned OCR text layer (size, speed, APK impact, PDF/A, forward-compatibility)?

### Takeaway
Use a small custom C++ PDF writer for MVP export. It passes camera/encoder JPEG bytes straight through as DCTDecode, writes bilevel pages as CCITT G4 (later JBIG2), and draws OCR words in text render mode 3 with a glyphless CID font. That gives the smallest binary, page-at-a-time streaming, and full control of the size-preset chain. PDF/A-2b is reachable by adding XMP metadata and an sRGB OutputIntent. MuPDF 1.28.x (AGPL, latest 1.28.5 from 2026-09-25) is the right engine for the later suite and can be adopted early. It adds several MB per ABI (the F-Droid MuPDF viewer APK is 16 MiB) and has no PDF/A write option. Android's framework `PdfDocument` is unsuitable: it stores images losslessly via Deflate and exposes no text render mode. `androidx.pdf` cannot create PDFs.

### Cited Findings
**MuPDF (Artifex), AGPL-3.0 or commercial**
- Latest release: **MuPDF 1.28.5, 2026-09-25** (security fixes such as OOB writes and stack overflows, MuJS 1.3.10, TTF subsetting validation). Earlier 1.28.x: 1.28.4 (2026-09-15), 1.28.3 (2026-08-26, swig-4.5 compatibility), 1.28.2 (2026-08-04), **1.28.1 (2026-07-31) added a "reproducible PDF" option** and structured-text and table-detection improvements, **1.28.0 (2026-06-26)** (Markdown input, new options-parsing API that detects unknown options, `mutool audit`). 1.27.0 shipped 2025-12-12, 1.27.1 2026-02-05, 1.27.2 2026-02-20 (added an "ImageMask operation in image rewriter"). — [MuPDF release history](https://mupdf.com/releases/history)
- Relevant features by release: 1.24.0 (2024-03-20) added **JPEG2000 image writing**, "ObjStm usage and compression effort options for PDF writing", AES-256 and ActualText. 1.25.0 (2024-11-26) added **skew detection and deskew**, redaction options and ZUGFeRD. 1.26.0 (2025-05-12) **removed PDF linearization** and added experimental Brotli compression and optional zxing-cpp barcode support. 1.26.10 (2025-09-26) fixed an "Android NDK NEON compiler flag". — [MuPDF release history](https://mupdf.com/releases/history)
- 1.27 added an experimental cross-page/regex search API, a redaction mode `PDF_TEXT_REMOVE_INVISIBLE` that strips only invisible text, and `pdf_check_document`. — [Fossies MuPDF CHANGES (via search)](https://fossies.org/linux/mupdf/CHANGES); [warp2search](https://www.warp2search.net/story/mupdf-1270-released/)
- Licensing: the downloads are "open source licensed releases" under AGPL; "contact us for a commercial license" to embed in products. — [mupdf.com/releases](https://mupdf.com/releases)
- PDF write options in 1.28.0: `compress` ("Bi-level images are compressed with CCITT Fax and generic data is compressed with flate"), `compress=brotli` (experimental), `compress-images`, `compress-fonts`, `compress-effort=0..100`, `garbage[=compact|deduplicate]`, `objstms`, `incremental`, `encrypt=...aes-256`, `linearize` ("no longer supported!"), `regenerate-id`. **No PDF/A option is documented.** — [MuPDF PDF Write Options 1.28.0](https://mupdf.readthedocs.io/en/1.28.0/reference/common/pdf-write-options.html)
- MuPDF has a dedicated `pdfocr` writer configured by `fz_pdfocr_options` (fields: compress, strip_height, language, datadir, skew_correct/skew_angle/skew_border, page_count). The docs do not say whether Tesseract must be present at build time. — [fz_pdfocr_options](https://mupdf.readthedocs.io/en/latest/_static/generated/c/html/structfz__pdfocr__options.html)
- PyMuPDF (a MuPDF wrapper) measured a test file going from **1.8 MB to 831 KB** with `use_objstms=True`, deflate and `garbage=4`. Compress effort "has little or no effect on images already stored in a compressed format (JPEG, JPEG2000, JBIG2)". For those, `Document.rewrite_images()` (MuPDF's image rewriter) should be used instead. — [PyMuPDF: Compressing Files](https://pymupdf.readthedocs.io/en/latest/compressing-files.html)
- The Android binding `mupdf-android-fitz` builds an AAR of low-level Java bindings ("a handful of simple Java classes") and is AGPL-3.0. — [ArtifexSoftware/mupdf-android-fitz](https://github.com/ArtifexSoftware/mupdf-android-fitz)
- On F-Droid, MuPDF viewer **1.28.5a (2026-09-27)** is listed at **16 MiB**, AGPL-3.0-or-later, Android 5.0+, ABIs arm64-v8a/armeabi-v7a/x86, with no anti-features. — [F-Droid: MuPDF viewer](https://f-droid.org/packages/com.artifex.mupdf.viewer.app/)
- Size levers: fonts are the "largest impact on MuPDF's size". `-DTOFU` drops the Noto fonts and `-DTOFU_CJK` drops the CJK font. Example build: `make build=small XCFLAGS='-DTOFU -DTOFU_CJK'`. With NOTO_SMALL + TOFU_CJK, PyMuPDF's binary drops from "17+ MB to around 8 MB". — [MuPDF Explored: Fonts](https://ghostscript.com/~robin/mupdf_explored/mupdf_exploredse84.html); [PyMuPDF wiki (via search)](https://github.com/pymupdf/PyMuPDF/wiki/Windows-Binaries-Generation/418f1ae2b31830267d06860b28fe3ffb33217963)

**PDFium (Google)**
- The public `fpdf_edit.h` (main branch) has creation APIs: `FPDF_CreateNewDocument`, `FPDFPage_New`, `FPDFText_LoadFont`, `FPDFText_LoadCidType2Font` (experimental; caller supplies ToUnicode and CIDToGIDMap), `FPDFText_SetText` (UTF-16LE), `FPDFText_SetCharcodes`, **`FPDFTextObj_SetTextRenderMode` (experimental)**, **`FPDFImageObj_LoadJpegFileInline` (copies JPEG bytes into the file)**, `FPDFImageObj_SetBitmap` and `FPDFPage_GenerateContent`. **No API exists to choose the image compression filter (CCITT/JBIG2/Flate)** when inserting bitmaps. — [pdfium public/fpdf_edit.h](https://raw.githubusercontent.com/chromium/pdfium/main/public/fpdf_edit.h)
- PDFium supports the invisible render mode (mode 3) and exposes `FPDFText_GetTextRenderMode`. — [PDFium commit: New FPDFText_GetTextRenderMode API](https://pdfium.googlesource.com/pdfium.git/+/c3952611b0802d4f7f4750fa0b6b7bc7a18197b4%5E%21)

**Apache PDFBox ports**
- PdfBox-Android (TomRoush) is "currently based on PDFBox v2.0.27", Apache-2.0, API 19+. JPX support is optional through JP2Android. — [TomRoush/PdfBox-Android](https://github.com/TomRoush/PdfBox-Android)
- Latest release **v2.0.27.0 on 2025-01-02** ("Upgrade PDFBox API to 2.0.27"). There is no 2026 release. — [PdfBox-Android releases](https://github.com/TomRoush/PdfBox-Android/releases)

**iText Core 9 (AGPL/commercial)**
- 9.7.0 was "the third iText Core release of 2026" and added WebP; "The WebP image support module is not currently supported on Android". — [iText KB: release 9.7.0 (via search)](https://kb.itextpdf.com/itext/release-itext-core-9-7-0)
- 9.8.0 (published days before 2026-10-06; exact date not shown) added vertical/CJK layout and "improved validation for PDF/A documents with multi-stream page contents". — [newreleases: itext-java 9.8.0](https://newreleases.io/project/github/itext/itext-java/release/9.8.0)
- iText's official Android build started with 7.2.3: `com.itextpdf.android:kernel-android:7.2.x`, minimum API 27. — [iText KB: Installing iText Core 7.2.x on Android](https://kb.itextpdf.com/itext/installing-itext-core-7-2-x-on-android)

**Android framework `PdfDocument` (Skia SkPDF backend)**
- Skia's `SkPDF::Metadata`: `fEncodingQuality` defaults to **101 = lossless**. JPEG is only used when the value is ≤100 and the image is opaque. `jpegEncoder` defaults to null: "If not supplied, images will be embedded as a deflated image, potentially making them much larger." `fPDFA` adds XMP, a UUID and an sRGB output intent "necessary … for PDF/A-2b conformance". — [Skia include/docs/SkPDFDocument.h](https://raw.githubusercontent.com/google/skia/main/include/docs/SkPDFDocument.h)
- A developer report: adding a 170 KB JPG to a blank page produced an ~800 KB PDF. — [B4X forum: PDF file size](https://www.b4x.com/android/forum/threads/pdf-file-size.122127/)

**Framework `PdfRenderer` and `androidx.pdf`**
- Android 15 PdfRenderer added password-protected files, annotations, form editing, search and selection with copy, plus linearized-PDF optimizations. It moved to a Play-system-updatable module, with `PdfRendererPreV` back to API 30. — [Android 15 features](https://developer.android.com/about/versions/15/features)
- `PdfRenderer.Page` now lists page-object editing methods: `addPageObject`, `removePageObject`, `getPageObjects` (IDs for `updatePageObject`) and `applyEdit(FormEditRecord)`. — [PdfRenderer.Page reference (via search)](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page)
- androidx.pdf: **1.0.0-beta01 (2026-08-26)**, alpha19 (2026-07-01), no stable release yet. It has `EditablePdfViewerFragment` (annotations via androidx.ink: pen, highlighter, eraser, undo/redo; form filling) and `PdfWriteHandle` to commit edits to a file. Reading/rendering is backported to minSdk 28. `OcrProvider` (alpha19) ships with a default `MlKitOcrProvider` in `pdf-ocr-play-services`. **It does not create PDFs from scratch.** — [androidx.pdf release notes](https://developer.android.com/jetpack/androidx/releases/pdf)

**Other writers**
- libharu: latest **v2.4.6 (2024-03-26)**; earlier 2.4.5 (2024-03-11), 2.4.4 (2023-09-18), 2.4.0 (2022-08-06). — [libharu releases](https://github.com/libharu/libharu/releases)
- PoDoFo: the releases page shows **1.1.2 (2024-08-19)** as latest. It is dual-licensed "LGPLv2+ or MPL-2.0" from 1.1.0. These dates come from a page summary and should be rechecked. — [PoDoFo releases](https://github.com/podofo/podofo/releases)

**Invisible text layer technique**
- Tesseract's PDFs use a glyphless font (a single glyph that takes up space) and render mode 3. It "works correctly in Acrobat, Pdfium, PDF.js, macOS Preview, … MuPDF and Ghostscript". Poppler draws white boxes over the image when such text is selected. — [Poppler issue #157](https://gitlab.freedesktop.org/poppler/poppler/-/issues/157); [Evince issue #953](https://gitlab.gnome.org/GNOME/evince/issues/953)
- Text render mode 3 is "Neither fill nor stroke": search, selection and extraction find the text, but nothing is painted. — [UniDoc: add invisible text layer](https://docs.unidoc.io/unipdf/faq/extracting/add-invisible-text-layer/)
- The Internet Archive's `recode_pdf` writes MRC PDFs with an hOCR-based hidden text layer and claims PDF/A-3b plus PDF/UA compatibility. Its `pdfrenderer.py` is Apache-2.0 "matching Tesseract licensing"; the rest is AGPL-3.0. — [archive-pdf-tools docs](https://archive-pdf-tools.readthedocs.io/)

### Inferences
- **Engine comparison for the MVP writer** (inferred from the findings above):
  - **Custom C++ writer.** About 50–150 KB of code. JPEG passthrough means no recompression or generation loss. G4 via a small CCITT encoder (or libtiff). Render mode 3 with a glyphless Type0/CIDFontType2 Identity-H font and per-word `Tz` horizontal scaling to fit OCR boxes. Streaming, one page in memory. Best fit for "smallest, fastest, lowest APK".
  - **MuPDF.** Has CCITT encoding (`compress`), JPX writing, an image rewriter, deskew, object streams and AES-256. Its Java API can build pages from content-stream buffers, and it is the suite engine anyway. Downsides: several MB per ABI (fonts can be stripped with TOFU flags), and the `pdfocr` writer appears tied to Tesseract (Artifex's own OCR stack), not to the app's OCR engine.
  - **PDFium.** Viable (BSD-style license, render mode 3 and JPEG inline exist). But bitmaps cannot be stored as G4/JBIG2, so B&W pages bloat. It also duplicates MuPDF later.
  - **PdfBox-Android.** Java heap pressure, based on old 2.0.27, no 2026 release.
  - **iText 9.** AGPL is fine here. Strongest PDF/A tooling, but large JVM footprint and Android 9.x support is unverified. pdfOCR is Tesseract-bound.
  - **`PdfDocument`.** Rejected: Deflate-only images and no render mode.
  - **`androidx.pdf`.** A viewer/annotator only. Its ML Kit OCR provider is proprietary (play flavor only).
- **Forward compatibility:** a standards-conformant custom writer does not conflict with MuPDF later. MuPDF can open, annotate, redact and re-save these PDFs. If MuPDF ships in the suite, the custom writer can stay as the "fast export" path or be swapped behind an interface (`PdfExporter`). MuPDF 1.27's `PDF_TEXT_REMOVE_INVISIBLE` redaction mode and invisible-text detection in structured text (1.25.2) show MuPDF handles OCR layers explicitly.
- **PDF/A:** none of the engines checked gives a turnkey PDF/A writer except iText (validation/conformance) and Skia's fPDFA flag, which the framework does not expose. A custom writer can target PDF/A-2b with: embedded glyphless font, XMP metadata, sRGB ICC OutputIntent, document ID, no encryption, no transparency groups. Validate with veraPDF in CI (veraPDF not researched here).
- **Reproducibility:** MuPDF 1.28.1's reproducible-PDF option (or a deterministic custom writer) makes golden-file size tests possible.
- **PDF import (MVP needs it):** the framework `PdfRenderer` (API 21+, updatable module on newer devices) can rasterize imported pages at no APK cost. PDFium or MuPDF would only be needed for robustness on old OEM builds.

### Gaps
- Exact `.so` sizes for MuPDF (with and without TOFU), PDFium prebuilts and PoDoFo on arm64-v8a were not found. The 16 MiB F-Droid figure is a full viewer APK; whether it is per-ABI or universal is unclear.
- No measured benchmarks (pages/sec, peak RAM) of MuPDF vs PDFium vs PdfBox-Android PDF writing on Android were found.
- "Added in API level" for `PdfRenderer.Page.addPageObject`/`applyEdit` and a `PdfRenderer.write()` method could not be confirmed (reference pages did not render). Whether these are Android 16 (API 36) or later is unverified.
- The fetched androidx.pdf summary claimed it "does not rely on framework PdfRenderer". That conflicts with the documented requirement for SDK extension 13 and was not independently confirmed.
- PDFium, libharu and iText licenses (BSD-3, zlib, AGPL/commercial) were not re-verified on primary pages this session. iText 9 Android artifacts were not found. qpdf was not researched.
- Whether MuPDF's `pdfocr` writer can accept external OCR results (rather than running Tesseract) was not determined.

---

## Q2. Which image compression should go inside scan PDFs (JPEG encoders, JPEG 2000, JBIG2, CCITT G4, MRC), and what sizes per A4 page are typical?

### Takeaway
Use libjpeg-turbo 3.2.0 (2026-06-30) as the fast default JPEG encoder. Treat jpegli (BSD-3, libjpeg62 API/ABI-compatible, ~35% better compression at high quality per Google) as the quality-per-byte upgrade. For B&W pages, CCITT G4 is safe and universally supported. JBIG2 is about 3–5× smaller than G4 (lossless, per the JBIG committee claim). Only lossless/generic-region JBIG2 is safe: symbol-matching JBIG2 caused Xerox-style digit substitutions. MRC (mask in JBIG2/G4 plus a downsampled JPEG/JPX background) gives 3–15× gains, but it is an advanced feature, not MVP. At 300 DPI, a measured letter-size scan gave ~590–665 KB as gray/color JPEG and ~38 KB as B&W TIFF (G4).

### Cited Findings
**JPEG encoders**
- **libjpeg-turbo 3.2.0 (2026-06-30)**: fixes (PNG writer hardening, `jpeg_crop_scanline()` overrun). The 3.1.90 beta removed the legacy GAS Arm Neon code, overhauled SIMD dispatch, added RVV, and **moved the TurboJPEG Java API to its own repo**. The page shows 3.1.90 dated 2025-03-27, the same day as 3.1.4.1, which may be a date-rendering error. 3.1.0 (2023-12-12) added lossless JPEG. — [libjpeg-turbo releases](https://github.com/libjpeg-turbo/libjpeg-turbo/releases)
- **mozjpeg**: latest is **v4.1.1** ("Updated to libjpeg-turbo 2.1.3"). The page shows "Aug 15" without a year. — [mozjpeg releases](https://github.com/mozilla/mozjpeg/releases)
- **jpegli**: BSD-3-Clause, "API and ABI compatible with libjpeg62", with adaptive quantization and 16/32-bit buffers. — [google/jpegli](https://github.com/google/jpegli)
- Google (2024-04-03): jpegli gives a **35% compression ratio improvement at high quality settings**, speed "comparable to libjpeg-turbo and MozJPEG", and 10+ bit coding that is still 8-bit-viewer compatible. — [Google Open Source Blog: Introducing Jpegli](https://opensource.googleblog.com/2024/04/introducing-jpegli-new-jpeg-coding-library.html)
- **libjxl v0.12.0 (2026-07-01)** removed the jpegli codebase; it is "now maintained as a separate project at google/jpegli". Other recent libjxl releases: v0.11.2 (2026-02-10), v0.11.1 (2024-11-26). — [libjxl releases](https://github.com/libjxl/libjxl/releases)

**JPEG 2000**
- **OpenJPEG 2.5.4** is the latest. The page shows "September 20" without a year; 2.5.3 is shown as "December 9". — [OpenJPEG releases](https://github.com/uclouvain/openjpeg/releases)
- MuPDF ≥1.24 can write JPEG2000, and 1.27.0 prefixes bundled openjpeg symbols to avoid conflicts. — [MuPDF release history](https://mupdf.com/releases/history)
- JPEG 2000 Part 1 patents: the JPEG committee "has striven" for royalty- and fee-free implementation, and many holders waived royalties. This is "not a formal guarantee". — [Library of Congress FDD: JPEG 2000](https://www.loc.gov/preservation/digital/formats/fdd/fdd000138.shtml)

**JBIG2 and CCITT G4**
- JBIG2 "typically generates files 3–5 times smaller than Fax Group 4" and is 2–4× better than JBIG. PDF supports it since 1.4. Patents are held by IBM and Mitsubishi. The Xerox WorkCentre scandal (August 2013) swapped digits such as "6" to "8" through pattern matching. Decoders: jbig2dec is AGPL. Encoder: jbig2enc is Apache-2.0. — [Wikipedia: JBIG2](https://en.wikipedia.org/wiki/JBIG2)
- jbig2enc needs Leptonica ≥1.74 and offers lossless generic region coding and lossy symbol/text-region coding. "The refinement coding causes Acrobat to crash." — [agl/jbig2enc](https://github.com/agl/jbig2enc)
- OCRmyPDF: "All known US patents related to JBIG2 have probably expired, but it remains the responsibility of the user" to supply an encoder. It warns that OCR "might still increase the overall file size" because of the embedded text. — [OCRmyPDF: PDF optimization](https://ocrmypdf.readthedocs.io/en/latest/optimizer.html)
- MuPDF's `compress` write option already encodes bi-level images as CCITT Fax. — [MuPDF PDF Write Options](https://mupdf.readthedocs.io/en/1.28.0/reference/common/pdf-write-options.html)

**MRC**
- Internet Archive's archive-pdf-tools splits pages into a background (downscalable), a foreground and a 1-bit mask. It uses JPEG2000 (Kakadu/OpenJPEG/Grok) or JPEG for the layers and JBIG2/CCITT for the mask, with "3-15x compression ratios". Examples: 7.14× on illustrated magazine pages and 249.88× on scanned documents. Output is "PDF/A 3b and PDF/UA compatible"; the tool produced over 6 million PDFs in 2021; it is AGPL-3.0. — [archive-pdf-tools docs](https://archive-pdf-tools.readthedocs.io/)

**Measured or tabulated sizes per page**
- Dynamsoft, 2550×3507 px (300 DPI):
  - Raw: B&W 1-bit 1,096 KB, gray 8,741 KB, color 26,207 KB.
  - **B&W**: TIFF 38.09 KB, PNG 77.45 KB, JPEG 705.89 KB.
  - **Gray**: JPEG 590.68 KB, PNG 1,574.74 KB.
  - **Color**: JPEG 665.43 KB, PNG 3,753.82 KB.
  - "JPEG does not work well for black & white images." — [Dynamsoft: size optimization of scanned documents](https://dynamsoft.com/codepool/size-optimization-of-scanned-document.html)
- Trimble Vista table (page size unspecified):
  - B&W CCITT G4: 4 KB at 150 DPI, 9 KB at 300 DPI.
  - 8-bit gray JPEG: 173 KB at 150 DPI, 825 KB at 300 DPI.
  - 24-bit color JPEG: 98 KB at 150 DPI, 368 KB at 300 DPI.
  - Uncompressed color: 6,203 KB at 150 DPI, 24,726 KB at 300 DPI.
  - Note: gray JPEG coming out larger than color JPEG suggests the content or settings differed. — [Trimble: File Sizes of Scanned Documents](https://help.trimble.com/en/vista/vista/system-tools/document-management/dm-workflow/document-scan/set-up-scanning-functionality/file-sizes-of-scanned-documents)
- The JBIG2 article quotes a typical color magazine page at 300 DPI compressing to 40–60 KB with DjVu/MRC-style coding, "5–10 times better than JPEG". — [Wikipedia: JBIG2 (via search)](https://en.wikipedia.org/wiki/JBIG2)

### Inferences
- A4 pixel counts (arithmetic): **150 DPI ≈ 1240×1754 (2.2 MP)**, **200 DPI ≈ 1654×2339 (3.9 MP)**, **300 DPI ≈ 2480×3508 (8.7 MP)**. At equal bits per pixel, 200 DPI is ~44% and 150 DPI ~25% of the 300 DPI size.
- Rough A4 budgets, scaled from the measured 300 DPI points. JPEG bpp usually rises at lower DPI, so these are lower bounds:

  | Mode | 300 DPI | 200 DPI | 150 DPI |
  |---|---|---|---|
  | Color JPEG (~q75–85) | 370–670 KB | 160–300 KB | 95–170 KB |
  | Gray JPEG | ~590–825 KB | ~260–360 KB | ~150–210 KB |
  | B&W G4 | ~10–40 KB | ~5–18 KB | ~3–10 KB |

  JBIG2 lossless could be roughly a third of the G4 figures if the 3–5× claim holds, but real-world gains are often smaller.
- "Fit under 200 KB" is therefore achievable for a 1-page color doc at ~150 DPI JPEG, or for any text page as B&W G4. "Fit under 1 MB" covers a few color pages at 200 DPI. The DPI → quality → grayscale → B&W chain in the brief matches these magnitudes.
- Recommended codec policy:
  - Color/gray: JPEG with 4:2:0 chroma subsampling. libjpeg-turbo for speed; jpegli if quality per byte matters, since it is a drop-in libjpeg62 ABI.
  - B&W: G4 in the MVP. Add JBIG2 **generic-region (lossless) only**, never symbol mode, as an opt-in later.
  - Skip JPEG 2000 and MRC in the MVP: they add encoder code and complexity, and their gains matter most for mixed photo/text pages.
- Licensing: all named encoders are open (BSD, IJG/zlib-style, Apache-2.0). jbig2enc needs Leptonica, which jbig2enc's README calls "Apache-ish licensed" (BSD-2 per Leptonica's own docs; not re-verified here). OK for `foss`. JBIG2 patent risk appears low (patents likely expired per OCRmyPDF). JPEG 2000 Part 1 patent risk is low but not formally guaranteed.

### Gaps
- No primary measurements were found for A4 pages at 150/200 DPI by codec, or for JBIG2 vs G4 on real phone scans. The table above is extrapolated.
- No quantified jpegli vs mozjpeg vs libjpeg-turbo comparison on document scans was found. Google's "35%" is for "high quality" photographic settings.
- Release years for mozjpeg 4.1.1 and OpenJPEG 2.5.4 were not shown on the fetched pages.
- jbig2enc's latest version and last commit date were not visible.

---

## Q3. How should imports and exports be decoded and encoded on Android (ImageDecoder, HEIF/HEIC, AVIF, libavif/dav1d, TIFF, WebP, JPEG XL)?

### Takeaway
Use the platform for everything it handles: `ImageDecoder` (API 28+) or `BitmapFactory` for JPEG/PNG/WebP/GIF/BMP, HEIF decode (Android 8.0+ per the format table), and AVIF decode (introduced in Android 12, mandatory from Android 14). Bundle libavif with dav1d only for AVIF on API 26–30. Bundle libtiff for multi-page TIFF, since the platform has no TIFF decoder. JPEG XL has no platform support and should be skipped or offered via an optional third-party decoder. WebP export works through `Bitmap.compress` (lossless encode from Android 10); bundling libwebp 1.6.0 is optional.

### Cited Findings
- Platform image formats table:
  - BMP and GIF: decode only.
  - JPEG and PNG: encode and decode.
  - WebP: encode/decode since 4.0; lossless decode since 4.2.1; lossless encode on Android 10 "using quality of 100".
  - **HEIF (.heic/.heif): decoder since Android 8.0, no encoder listed.**
  - **AVIF baseline: encoder and decoder "mandatory beginning with Android 14"**.
  - — [Android supported media formats](https://developer.android.com/media/platform/supported-formats)
- "Android 12 introduces support for images that use the AV1 Image File Format (AVIF)." Android 12 also extended the NDK `ImageDecoder` to decode all frames of animated GIF/WebP. — [Android 12 features](https://developer.android.com/about/versions/12/features)
- **libavif v1.4.2 (2026-05-26)**: `--jobs` multithreading, memory/NaN/null-deref fixes, libaom v3.14.1. v1.4.1 (2026-03-20); v1.4.0 (2026-03-04) added Sample Transform and 16-bit AVIF. — [libavif releases](https://github.com/AOMediaCodec/libavif/releases)
- libavif's Android JNI bindings produce an AAR. "dav1d is used by default for Android builds and is what is distributed in maven." — [libavif android_jni](https://aomedia.googlesource.com/libavif/+/refs/heads/main/android_jni); [commit: Use dav1d by default for Android builds](https://aomedia.googlesource.com/libavif/+/b231410e2490ae253f9e6fa541a00120e1309a47%5E%21)
- **libwebp 1.6.0 (2025-06-30)** is "a binary compatible release" with x86 optimizations and lossless compression improvements. 1.5.0 came out 2024-12-19. — [libwebp NEWS](https://github.com/webmproject/libwebp/blob/main/NEWS)
- **libtiff 4.7.2** is the latest; the release index does not show dates. — [libtiff releases](https://libtiff.gitlab.io/libtiff/releases/index.html)
- Android TIFF wrappers: Android-TiffBitmapFactory (libtiff via NDK; directory count, sample rate, strip/tile incremental decoding) and TiffRenderer (KMP, libtiff-based, multi-page, PdfRenderer-like API). — [Android-TiffBitmapFactory](https://github.com/Kernelzero/Android-TiffBitmapFactory); [TiffRenderer on klibs.io](https://klibs.io/project/lucf15/TiffRenderer)
- JPEG XL: "Android does not currently have out of the box encode/decode support". A feature request is open. The third-party `jxl-coder` supports API 21+. One search result states JPEG XL decoding was merged into Chromium in January 2026 (browser only; not verified on a primary page). — [Google issue 259900694](https://issuetracker.google.com/issues/259900694); [awxkee/jxl-coder](https://github.com/awxkee/jxl-coder)

### Inferences
- With minSdk 26: on API 26–27 there is no `ImageDecoder`, so use `BitmapFactory`. HEIF decode on 26–27 depends on the format table's "Android 8.0+" claim; its reliability there is unverified, so test it. Use `ImageDecoder` on 28+.
- **AVIF:** platform decode on 31+; bundle libavif+dav1d for 26–30 (`foss`-safe: BSD-2 for libavif and dav1d, per their projects; not re-verified here). Alternatively, ship AVIF import only on 31+ to save APK size.
- **HEIC export** is not needed. Keep HEIC import platform-only; bundling libheif + libde265 would bring LGPL code and HEVC patent exposure.
- **TIFF** must be bundled: libtiff, ideally with only the CCITT/LZW/Deflate/JPEG codecs. libtiff's G4 encoder could double as the PDF G4 encoder (the raw G4 strip can be copied into a PDF CCITTFaxDecode stream).
- **WebP export:** `Bitmap.compress(WEBP_LOSSY/WEBP_LOSSLESS)` (API 30+ enum names) avoids bundling libwebp. For API 26–29, use the legacy `WEBP` format or bundle libwebp.
- **Multi-page GIF:** the platform `ImageDecoder` decodes animated GIF via `AnimatedImageDrawable`. For a "frames as pages" import, NDK AImageDecoder (API 31) or a small GIF decoder would be needed.

### Gaps
- No measured `.so` sizes were found for libavif+dav1d, libtiff, libwebp or jpegli on arm64-v8a, and no decode-speed benchmarks on Pixel 6a / Galaxy A55-class devices.
- dav1d's latest version was not checked.
- The exact public AVIF *encode* path on Android 14 (whether `Bitmap.CompressFormat` gained AVIF) was not confirmed. The format table only says the "encoder … mandatory".
- HEIF decode reliability on API 26–27 is unverified.

---

## Q4. How can the output PDF size be predicted before encoding (for "Fit under N KB" presets)?

### Takeaway
No turnkey library was found. Published approaches fall into two families. One is model/table based: predict relative size from quality factor and scale, using tables trained on many images. The other is fast proxy encoding: map JPEG bits per pixel to other codecs. A practical design: encode a few sampled tiles (or a ¼-scale proxy) per candidate setting, extrapolate bytes per pixel, then add fixed overheads (text layer, fonts, xref). Refine the model with each finished export.

### Cited Findings
- US patent 8,224,104 describes "predicting the file size of images subject to transformation by scaling and a change of quality-controlling parameters". It uses 2-D prediction tables of relative size vs output Quality Factor and scaling factor, "based on averages from a large set of pre-computed transcodings … generated and optimized from a training set". Related family: US 8,666,183, 8,270,739, 8,295,624, 8,559,739 (quality-aware transcoding). — [Justia: US 8224104](https://patents.justia.com/patent/8224104); [USPTO PDF 8224104](https://image-ppubs.uspto.gov/dirsearch-public/print/downloadPdf/8224104)
- A 2026 Journal of Electrical Engineering paper proposes a linear mapping between the bpp of JPEG and other formats, so compression performance can be predicted "using only fast JPEG compression". — [JEE 2026-0003 (PDF)](https://reference-global.com/download/article/10.2478/jee-2026-0003.pdf)
- Container overhead is not negligible: OCR text can increase file size, and object streams, deflate and garbage collection cut a sample PDF from 1.8 MB to 831 KB. — [OCRmyPDF optimizer](https://ocrmypdf.readthedocs.io/en/latest/optimizer.html); [PyMuPDF compressing files](https://pymupdf.readthedocs.io/en/latest/compressing-files.html)

### Inferences
- **Recommended estimator:**
  1. Per page, downscale the processed image to the target DPI.
  2. Encode a stratified sample of ~8–16 tiles of 256×256 (or the whole page at ½ linear scale), at 2–3 candidate qualities, with the same encoder (libjpeg-turbo is fast enough to run in under ~50 ms; this is an inference, not measured).
  3. Fit bytes per pixel as a function of quality (log-linear interpolation) and multiply by page pixels.
  4. For B&W, run the real G4 encode: it is very fast and exact.
  5. Add overhead: ~1–3 KB per page for objects and the text layer (OCR text at ~1–4 KB compressed per dense page), plus a one-time font (glyphless font ~1 KB) and, for PDF/A, the ICC/XMP (~3–5 KB).
  6. Binary-search the chain DPI → quality → gray → B&W against the target, with a safety margin (e.g., 5–8%). After the real export, record actual vs predicted to tune the margin.
- Because the custom writer copies JPEG bytes through, the predicted image bytes equal the final image bytes when the full-page encode is cached. One option is to encode at the chosen setting during preview and reuse those bytes for export, making the shown size exact.
- **Patent caution:** the US 8,224,104 family claims table-based JPEG size prediction. Their status (some may have lapsed) was not verified. Prefer a straightforward sample-encode method and get a legal check if a trained-table approach is used.

### Gaps
- No open-source Android implementation or measured prediction-error numbers (e.g., ±% at 95th percentile) for scan documents were found.
- The legal status and expiry of the cited prediction patents was not verified.

---

## Q5. Local DB and full-text search: does BundledSQLiteDriver ship FTS5 and the trigram tokenizer? Which SQLite version? How should diacritics and CJK be handled? Room vs SQLDelight? Performance? Vector search later?

### Takeaway
Yes. androidx `sqlite-bundled` compiles SQLite with `SQLITE_ENABLE_FTS5` (and FTS3/4, RTREE, JSON1, MATH_FUNCTIONS), and androidx-main now pins **SQLite 3.53.4 (2026-07-24)**, which includes the trigram tokenizer and its `remove_diacritics` option. ICU is not compiled in. The big change since the architecture was drafted: **Room 3.0 (stable 2026-07-01, now 3.0.3) has a native `@Fts5` annotation** with unicode61/porter/ascii/trigram tokenizers. Room 2.8.5 still has only `@Fts3`/`@Fts4`. Recommended setup: one unicode61 `remove_diacritics 2` table (word and prefix search with bm25) plus one trigram table (substring search and CJK ≥3 characters). Handle 1–2 character CJK queries with a fallback LIKE scan or a custom tokenizer, registered via `BundledSQLiteDriver.addExtension`. sqlite-vec (MIT/Apache-2.0, v0.1.9 stable, pre-v1) suits later vector search.

### Cited Findings
**androidx.sqlite / bundled SQLite**
- androidx.sqlite **2.7.1 stable (2026-09-09)**; 2.8.0-alpha01 (2026-09-09). 2.6.0 added `BundledSQLiteDriver.addExtension` "to register extensions that SQLite should dynamically load". 2.6.1 (2025-09-24) enabled extended error codes. The release notes do not state the bundled SQLite version. — [androidx.sqlite releases](https://developer.android.com/jetpack/androidx/releases/sqlite)
- `sqlite-bundled/build.gradle` on androidx-main sets `sqliteVersion = "3.53.4"`. Compile flags include:
  - Full-text search and extensions: `-DSQLITE_ENABLE_FTS3`, `FTS3_PARENTHESIS`, `FTS4`, **`FTS5`**, `JSON1`, `MATH_FUNCTIONS`, `NORMALIZE`, `RTREE`, `STAT4`, `COLUMN_METADATA`.
  - Behavior defaults: `SQLITE_DEFAULT_AUTOVACUUM=1`, `DEFAULT_WAL_SYNCHRONOUS=1`, `SECURE_DELETE`, `TEMP_STORE=3`, `THREADSAFE=2`.
  - Omissions: `OMIT_SHARED_CACHE`, `OMIT_PROGRESS_CALLBACK`, `OMIT_DEPRECATED`.
  - **No ICU flag.**
  - — [androidx sqlite-bundled build.gradle (androidx-main)](https://raw.githubusercontent.com/androidx/androidx/androidx-main/sqlite/sqlite-bundled/build.gradle)
- SQLite latest: **3.53.4 (2026-07-24)**. Recent releases: 3.53.3 (2026-06-26), 3.53.2 (2026-06-03), 3.53.1 (2026-05-05), 3.53.0 (2026-04-09; self-healing index for stale expression indexes). 3.47.0 (2024-10-21) added `fts5_tokenizer_v2` and locale-aware tokenizers. 3.43.0 added contentless-delete FTS5 and 3.42.0 secure-delete. — [SQLite release history](https://www.sqlite.org/changes.html)

**FTS5 tokenizers**
- Trigram tokenizer options:
  - `case_sensitive` (0/1) and `remove_diacritics` (0/1). `remove_diacritics=1` requires `case_sensitive=0`.
  - Indexed `LIKE`/`GLOB` are supported **unless `remove_diacritics=1`**. `case_sensitive=1` supports GLOB only.
  - "Substrings consisting of fewer than 3 unicode characters do not match any rows". Patterns without 3-char literal runs fall back to a full scan.
  - — [SQLite FTS5](https://www.sqlite.org/fts5.html)
- unicode61 `remove_diacritics`: 0 = keep; 1 = default (misses codepoints carrying several diacritics, e.g., U+1ED9); **2 = correctly removes all Latin diacritics**. — [SQLite FTS5](https://www.sqlite.org/fts5.html)
- The custom tokenizer API `fts5_tokenizer_v2` (with locale) is registered via `xCreateTokenizer_v2` on the `fts5_api` pointer obtained with `SELECT fts5(?1)`. — [SQLite FTS5](https://www.sqlite.org/fts5.html)

**Room**
- **Room 3.0** (`androidx.room3`):
  - Timeline: 3.0.0-alpha01 (2026-03-11) → **3.0.0 stable (2026-07-01)** → **3.0.3 (2026-09-09)**; 3.1.0-alpha01 (2026-09-09).
  - Design: KMP, requires a `SQLiteDriver` (no SupportSQLite), coroutines/Flow-only, KSP-only, Kotlin codegen only.
  - "Added FTS5 support to Room via the `@Fts5` annotation … new constants for FTS5 tokenizers (`TOKENIZER_ASCII` and `TOKENIZER_TRIGRAM`) and an enum for the 'detail' FTS option (`FULL`, `COLUMN`, `NONE`)" (3.0.0-alpha02, b/146824830).
  - — [Room 3 release notes](https://developer.android.com/jetpack/androidx/releases/room3)
- `@Fts5` parameters: `tokenizer` (default `TOKENIZER_UNICODE61`; also PORTER, ASCII, TRIGRAM), `tokenizerArgs` (e.g., `["separators", "'.'"]`), `contentEntity`, `contentRowId`, `prefix`, `hasColumnSize`, `detail`, `notIndexed`. — [androidx.room3.Fts5 reference (via search)](https://developer.android.com/reference/kotlin/androidx/room3/Fts5)
- Room 2.x is still maintained: **2.8.5 (2026-09-09)**. 2.8.0 (Sept 2025) added the `room-sqlite-wrapper` artifact and raised minSdk to 23. — [Room release notes](https://developer.android.com/jetpack/androidx/releases/room)
- Room 2 has only `@Fts3`/`@Fts4`. The FTS5 workaround is creating virtual tables with raw SQL (`execSQL`). — [bswen: Room FTS5 support (2026-03-14)](https://docs.bswen.com/blog/2026-03-14-room-fts5-support)

**SQLDelight**
- SQLDelight 2.3.2 "added support for synthesized columns in FTS5 virtual tables", so it handles FTS5 DDL. The release feed is under a `lysine-dev/sqldelight` repo name, which may indicate a repo move or fork; not verified. — [newreleases: sqldelight 2.3.2](https://newreleases.io/project/github/lysine-dev/sqldelight/release/2.3.2)

**CJK tokenizers**
- The default FTS5 tokenizer treats a Chinese run as one term. Signal's `signal_tokenizer` (Rust, C ABI) segments by Unicode word rules, removes diacritics and lower-cases. It is **AGPL-3.0** and builds as a cdylib loadable extension. — [signalapp/Signal-FTS5-Extension](https://github.com/signalapp/Signal-FTS5-Extension)
- Alternatives: `wangfenjin/simple` (C++, Chinese + Pinyin) and `lindera-sqlite` (Rust morphological CJK tokenizer). — [wangfenjin/simple](https://gittrend.io/repo/wangfenjin/simple); [lindera-sqlite](https://docs.rs/lindera-sqlite)

**Performance**
- One data point: an FTS5 trigram index of ~17 MB for 200k patient records (names and identifiers; short fields). — [Bitfount: patients search index migration](https://docs.bitfount.com/api/bitfount/cache/migrations/indexes/create_patients_search_index)

**Vector search (later)**
- sqlite-vec:
  - **v0.1.9 (2026-03-31)** is the latest stable.
  - v0.1.10-alpha.1–4 (2026-03-31 → 2026-05-18) add ANN indexes (rescore, IVF experimental, DiskANN).
  - Android binaries for aarch64/armv7a/i686.
  - Dual **MIT/Apache-2.0**. "sqlite-vec is a pre-v1, so expect breaking changes!" It is a Mozilla Builders project.
  - — [sqlite-vec releases](https://github.com/asg017/sqlite-vec/releases); [asg017/sqlite-vec](https://github.com/asg017/sqlite-vec)

### Inferences
- **Migration decision:** move the architecture from "Room 2 + raw-SQL FTS5" to **Room 3 + BundledSQLiteDriver + `@Fts5`**. This is now stable and Google-supported. The cost is KSP-only and coroutine-only APIs, which suit a Kotlin/Compose app. If the team wants to stay on Room 2.8.x, raw `CREATE VIRTUAL TABLE … USING fts5` in a migration or callback still works because the bundled driver has FTS5.
- **Schema sketch:**
  1. `doc_fts` (external content = `page_text`), `tokenize = "unicode61 remove_diacritics 2"`, `prefix='2 3'`. Used for ranked word and prefix search with `bm25()` and `snippet()`/`highlight()`.
  2. `doc_tri` with `tokenize = "trigram remove_diacritics 1"` (requires SQLite ≥3.45; see Gaps) for partial-word and CJK matching. With `remove_diacritics=1`, LIKE/GLOB are no longer index-accelerated, so use `MATCH` with quoted strings.
  3. Queries under 3 characters (common in Chinese and Japanese two-character words): fall back to `LIKE '%xx%'` over `page_text`. At 10k docs this is a linear scan of tens of MB, likely acceptable at ~100 ms scale on a Pixel 6a (inference, unmeasured). Alternatively add a bigram tokenizer.
- **Custom tokenizers** (Signal's, AGPL so compatible with OpenScanner's AGPL; or a small C bigram/ICU-free tokenizer) can be loaded with `BundledSQLiteDriver.addExtension`. Since sqlite-bundled is a separate native library, the extension must be a loadable `.so` (dlopen'd), not linked into the app's own copy of SQLite. Using a single SQLite copy app-wide avoids a "two SQLites in one process" risk.
- **Pin and verify the SQLite version at runtime** (`select sqlite_version()`, `pragma compile_options`) in a debug screen or test. The 3.53.4 pin is androidx-main, and 2.7.1 may ship a slightly older amalgamation (still ≥3.45 is likely).
- **Vector search:** sqlite-vec loads through the same `addExtension` path. Expect schema churn before v1, so keep embeddings in a separate table that can be rebuilt.

### Gaps
- The exact SQLite version inside the *released* `sqlite-bundled:2.7.1` artifact was not confirmed (only androidx-main shows 3.53.4).
- The version that introduced the trigram tokenizer (believed 3.34.0, 2020) and trigram `remove_diacritics` (believed 3.45.0, 2024) was not confirmed on sqlite.org this session.
- No measured FTS5 query latency or index size for ~10k OCR'd documents on Android was found. The only data point (17 MB trigram index for 200k short records) is not comparable.
- Whether `BundledSQLiteDriver.addExtension` can load an extension from the APK's `nativeLibraryDir` on all OEMs, and the SQLDelight repo/maintainer status, were not verified.
- No measured comparison of Room 3 vs SQLDelight performance was found.

---

## Q6. Storage safety: atomic writes, app-specific storage, SAF export performance, MediaStore pitfalls

### Takeaway
Keep originals, edit recipes and the DB in app-specific internal storage. Write files via temp-file + fsync + rename (or `AtomicFile`). Export PDFs and documents through SAF (`ACTION_CREATE_DOCUMENT`) or `MediaStore.Downloads`, not `MediaStore.Images`. When writing to MediaStore, use `IS_PENDING=1` until the write completes. Random I/O through direct paths can be up to 2× slower than through the MediaStore API.

### Cited Findings
- `IS_PENDING` gives exclusive access during long writes. Insert with `IS_PENDING=1`, write via `openFileDescriptor(uri,"w")`, then update `IS_PENDING=0`; "Only your app can view the file until IS_PENDING is set back to 0". — [Android: Access media files from shared storage](https://developer.android.com/training/data-storage/shared/media)
- `RELATIVE_PATH` hints the location (e.g., `Pictures/…`). Under scoped storage, apps can access only the media they created unless they hold `READ_MEDIA_*`, which is restricted by Play policy. — [Android: Access media files from shared storage](https://developer.android.com/training/data-storage/shared/media)
- Performance: sequential reads via direct file paths are "comparable" to MediaStore, but random reads/writes via direct paths are "up to 2x slower" than the MediaStore API. — [Android: Access media files from shared storage](https://developer.android.com/training/data-storage/shared/media)
- For PDFs, EPUBs and other non-media documents, use SAF (`ACTION_CREATE_DOCUMENT`/`ACTION_OPEN_DOCUMENT`). Files in `Downloads` not created by the app are reachable only via SAF. "It's better to use the Storage Access Framework" for general files in `Documents/` or `Download/`. — [Android: Access media files from shared storage](https://developer.android.com/training/data-storage/shared/media)
- The bundled SQLite is compiled with `SQLITE_DEFAULT_WAL_SYNCHRONOUS=1` (NORMAL in WAL) and `SQLITE_SECURE_DELETE`, so committed WAL transactions are durable up to the last checkpoint/sync and deleted content is overwritten. — [androidx sqlite-bundled build.gradle](https://raw.githubusercontent.com/androidx/androidx/androidx-main/sqlite/sqlite-bundled/build.gradle)

### Inferences
- **Originals and edit recipes:**
  - Store under `filesDir/docs/<docId>/` (not `cacheDir`, which the OS may purge).
  - Write as `name.tmp` → `FileOutputStream.fd.sync()` → `renameTo(name)` (same directory, so the rename is atomic). Record the file's hash or size in the DB only after the rename.
  - Use a DB transaction as the commit point and run a startup sweeper that deletes orphan `.tmp` files and unreferenced blobs.
  - `androidx.core.util.AtomicFile` wraps the same backup/rename pattern for small files such as recipes and JSON.
- **Export:**
  - Stream PDF output directly into the SAF `OutputStream` (`contentResolver.openOutputStream(uri, "w")`, buffered at ~256 KB–1 MB). Alternatively, build into a temp file in `cacheDir` first and then copy, which lets you show the final size, retry on SAF provider failures (cloud providers such as Drive can be slow or fail mid-write), and avoids partially written user files.
  - Copying a few MB is cheap compared with encoding.
  - For "Save to Downloads" without a picker on API 29+, use `MediaStore.Downloads` with `IS_PENDING`. On API 26–28 this needs legacy storage, so prefer SAF there.
- **Sharing:** use `FileProvider` content URIs from `cacheDir/exports/`. Avoid putting user data in file names that end up in URLs.
- **DB durability:** keep WAL mode. Back up with `VACUUM INTO` (SQLite ≥3.27) to a temp file + rename, not by copying live DB files.

### Gaps
- No measured SAF throughput numbers (local vs cloud document providers) were found.
- The `AtomicFile` reference page did not render, so its exact semantics (e.g., whether `finishWrite` fsyncs) are from general knowledge, not a cited source.
- No primary source was found on OEM-specific MediaStore bugs (e.g., stuck `IS_PENDING` items after a crash, or auto-expiry of pending items after 7 days).
