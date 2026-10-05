# 0004. Non-destructive scan document model

- Status: Accepted
- Date: 2026-10-05
- Related: ARD §7 Domain model & data; PRD FR-EDT-007

## Context
Users often notice a bad crop or a wrong filter long after scanning. Competitors usually bake the edits into a
JPEG, so every re-edit loses quality and the original is gone. We also want better future algorithms
(dewarp, enhance, OCR) to improve old scans automatically.

## Decision
There are two document kinds:
1. **Scan document:** an ordered list of pages. Each page stores:
   - the **original** capture (never modified)
   - an **edit recipe** (JSON): crop quad, rotation, filter and parameters, adjustments, cleanup ops,
     annotation vector layer, plus `recipeVersion` and the `engineVersion` that produced the cached render
   - derived, disposable caches: the rendered page, a thumbnail, and the OCR result with word boxes.

   The PDF (and other exports) are **composed at export time** from pages, the text layer and
   annotations, then cached by export-spec hash.
2. **PDF document:** an imported or created PDF file edited in place through MuPDF with incremental
   saves, plus version snapshots for history and restore.

Converting between the two kinds is explicit: "Edit pages as scan" rasterizes a PDF into a scan
document; "Export" composes a scan document into a PDF.

## Consequences
- + Every page can be re-edited forever with no generational loss. "Reset to original" always works.
- + New algorithms or OCR models can re-render or re-OCR old documents; caches are keyed by recipe and engine versions.
- + Exports are reproducible and cacheable, which makes sharing fast.
- − More storage: originals plus renders. Mitigated by efficient cache formats (WebP or AVIF, chosen in
  Phase 0), cache eviction, and an optional "compact originals" setting in the storage manager.
- − Export has to compose PDFs (with the invisible text layer); we own that code.
- − Rendering must be deterministic across preview and export; enforced by golden-image tests.

## Alternatives considered
- **Bake edits into JPEGs (most competitors):** simpler, but lossy and irreversible.
- **Store everything as PDFs:** loses the originals and makes per-page filter re-edits destructive or awkward.
