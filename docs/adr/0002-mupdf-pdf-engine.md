# 0002. MuPDF as the PDF engine (AGPL-3.0)

- Status: Accepted; amended 2026-10-06 (writes scan PDFs from v1.0; build and slimming details)
- Date: 2026-10-05
- Related: ARD §10 PDF engine, ARD §11 Digital signatures, ARD §20 Licensing; ADR-0006

## Context
The PDF engine is the heart of the product. It needs fast rendering, text extraction and search,
annotations, AcroForms (with JS calculations), true redaction, page manipulation, merging/splitting,
image recompression, encryption, digital signatures and structured text for conversions. The project is
open source under AGPL-3.0, so copyleft engines are acceptable.

## Decision
Use **MuPDF** (Artifex, AGPL-3.0) as the single PDF engine:
- Built **from source** as a pinned git submodule with the NDK, using the official `fitz` Java/JNI
  bindings. Bundled fonts are slimmed, and CJK fonts are downloaded on demand or taken from system
  fonts.
- Concurrency model: mutations are serialized per open document. Rendering runs in parallel from
  thread-safe display lists (see ARD §10).
- Digital signatures go through MuPDF's pluggable `PKCS7Signer`/`PKCS7Verifier`. Our implementations
  use BouncyCastle for PAdES (CAdES-detached CMS, RFC 3161 timestamps). The DSS dictionary for LTV is
  written via the object API in incremental saves.
- If needed we patch MuPDF in-tree (e.g. to set `/SubFilter /ETSI.CAdES.detached`) and offer the patches
  upstream.

## Consequences
- + One fast native engine covers almost every PDF feature. Mature rendering and good standards
  conformance. Also handles XPS/EPUB/CBZ (useful later).
- + Built-in mujs supports Acrobat-style form calculations.
- − The whole app must be AGPL-3.0 (already decided). Mixing it with proprietary SDKs is legally
  sensitive (see ADR-0006 and ARD §20).
- − JNI and native memory management add risk. We mitigate with an engine-actor design, store limits,
  `onTrimMemory` handling, fuzzing and pinned upgrades.
- − PAdES-baseline details (SubFilter, DSS) need a Phase-0 spike (ARD §22, S2).
- Follow-up: track MuPDF security releases and upgrade within one release cycle of a CVE fix.

## Alternatives considered
- **PDFium (BSD) + PdfBox-Android (Apache-2.0):** permissive, but two engines, more glue code, slower
  Java manipulation and weaker redaction. Better suited to a closed-source app.
- **Android `PdfRenderer` / `androidx.pdf`:** viewing and basic forms only on recent API levels; not a full toolkit.
- **iText (AGPL) for manipulation and signing:** excellent signing, but heavy on Android and duplicates MuPDF.
- **Commercial SDKs (Nutrient/PSPDFKit, Apryse, MuPDF commercial):** best-in-class but costly and incompatible with an open-source distribution.

## Amendment (2026-10-06): MuPDF from day one
v1.0 is a scanner-only MVP (PRD §13). It writes scan PDFs but has no viewer or editor. The tech-stack
research recommended a small in-house C++ writer for v1.0 and MuPDF only with the PDF suite. The owner
chose **MuPDF from day one** instead.

**Decision**
- In v1.0, MuPDF **writes the scan PDFs**. Reading, viewing, annotation, forms, signatures and PDF tools
  follow in v1.1+ on the same engine.
- **Pin MuPDF 1.28.5** (25 Sep 2026). Re-check before v1.1, and upgrade within one release cycle of a CVE
  fix.
- **Build from source** as a pinned submodule with NDK 28.2, through `mupdf-android-fitz` (Java bindings)
  or the C API behind our own thin JNI. Spike S1 picks one.
- **Slim the build** by leaving out bundled fonts with the `TOFU` and `TOFU_CJK` build flags (Base-14
  fonts stay). Other optional parts that v1.0 doesn't need are measured in spike S8 and switched off where
  safe.
- What v1.0 writes:
  - **JPEG passthrough (DCTDecode):** color and gray pages carry the encoder's JPEG bytes unchanged, with
    no recompression.
  - **CCITT G4** for black-and-white pages, using MuPDF's own fax encoder.
  - An **invisible OCR text layer** (text render mode 3) positioned from OCR word boxes. It uses an
    embedded glyphless CID font with a ToUnicode map, so every script works without script fonts, and
    per-word horizontal scaling (`Tz`) to fit each word box. We build this content stream ourselves;
    MuPDF's Tesseract-oriented `pdfocr` writer is not used.
  - The **size-predicting export** for "Fit under X" (FR-PDF-005). Because JPEG bytes pass through
    unchanged, the predicted size is the size the user gets (ARD §10).
  - MuPDF's reproducible-PDF option (since 1.28.1), so the same inputs produce the same bytes.
- The **`PdfExporter` interface stays as the seam** between the export pipeline and MuPDF, so the writer
  can change without touching callers.

**Consequences**
- + One PDF engine for the whole roadmap. No throwaway writer, and the PDF suite starts from a build that
  already ships.
- + MuPDF already has CCITT encoding, object streams and the reproducible option. v1.0 output is
  checked with qpdf, pdf.js, Acrobat and MuPDF round-trips (spike S11).
- − Several MB of native code per ABI in v1.0 that a minimal writer would avoid. Spike S8 checks the APK
  budget (`foss` per-ABI < 45 MB).
- − MuPDF has no PDF/A writer. PDF/A-2b (v1.1+) still needs our post-processing (ARD §10).

**Alternatives considered for v1.0 writing**
- **In-house C++ writer** (the research recommendation): smallest binary and full control, but a second
  PDF code base to maintain until MuPDF arrives anyway.
- **Android `PdfDocument`:** stores images deflated unless given a JPEG encoder, and exposes no text
  render mode.
- **`androidx.pdf`:** can't create PDFs.
- **PDFium:** can place JPEGs and set render mode 3, but can't choose CCITT for bitmaps.
- **PdfBox-Android:** no release since January 2025.
