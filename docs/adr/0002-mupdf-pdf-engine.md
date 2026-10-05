# 0002. MuPDF as the PDF engine (AGPL-3.0)

- Status: Accepted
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
