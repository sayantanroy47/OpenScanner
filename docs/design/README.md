# Design

**Direction: "Glass on paper"** (approved 2026-10-06). See [PRD §12](../PRD.md#12-experience-design-principles).

- **Background:** frosted glass surfaces over a photo-like paper texture, in dark (charcoal card stock) and
  light (warm off-white) themes.
- **Color:** one teal accent. Teal-glass primary actions.
- **Icons:** bare line icons, never boxed.
- **Navigation:**
  - a floating glass dock with an 80 dp Scan orb sitting in a round cut-out
  - a Tools drawer that opens with a circular reveal from the Tools tab.

## Prototype

The clickable prototype and the design-system board are a private Claude artifact:
https://claude.ai/artifact/G5K4Hdh5ApfE2qzNUT9SdU (only the owner can open it unless it's shared).

`prototype/` holds the artboard sources (`*.dc.html`) and the canvas layout (`canvas.json`) for reference
and version history. They render inside the artifact's design canvas runtime, not as standalone pages.

| Artboard | Screen |
|---|---|
| `Main` / `MainLight` | Home: library, dock, Scan orb, Tools drawer |
| `Camera` | Capture with live detection, auto-capture, page tray (always dark) |
| `Crop` / `CropLight` | Edge adjustment with loupe |
| `Filters` / `FiltersLight` | Enhance filters, shadow removal |
| `Document` / `DocumentLight` | Document view, OCR status, undo snackbar |
| `Share` / `ShareLight` | Share sheet with format, "Fit under X" size presets |
| `Search` / `SearchLight` | Files tab: search results grouped by match |
| `Tools` / `ToolsLight` | Home with the Tools drawer open |
| `Viewer` / `ViewerLight` | PDF viewer with annotation and signature tools |
| `Privacy` / `PrivacyLight` | You tab: privacy settings and "What left this device" log |
| `DesignSystem` | Tokens, recipes (paper, glass, orb and dock, drawer), type, motion, Android notes |
