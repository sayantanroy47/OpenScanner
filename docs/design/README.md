# Design

**Direction: "Quiet glass"** (chosen 2026-10-06; it replaces the louder "Glass on paper"). See
[PRD §12](../PRD.md#12-experience-design-principles).

- **Glass only on things that float:** the dock, the Scan orb, the resume card and the camera controls.
  Everything else sits flat on a pre-baked paper texture (warm graphite in dark mode, warm off-white in light).
- **Documents are the hero:** real page thumbnails; multi-page documents show as small stacks.
- **Color: Saffron.** One amber accent (`#F2B13A` dark / `#955A09` light), used once per screen. Saffron-glass Scan orb.
- **Type: Mona Sans.** Wide cut for titles, normal width for UI, tabular figures for numbers. Bundled, no downloadable fonts.
- **Icons:** bare line icons, never boxed. No glowing outlines on ordinary controls.
- **Navigation:** a trimmed floating glass dock (Library, Scan orb in a round cut-out, Settings). Search sits at the
  top of the library. No Tools drawer in v1.0.
- **Review:** crop, filters and rotate share one screen with a page strip.

## Explorations

`explorations/` holds the boards used to choose the direction (sources for private artifacts):

| File | Artifact | What it shows |
|---|---|---|
| `2026-10-ui-directions.html` | https://claude.ai/artifact/RcRNsepJ9FdFbYZdzffFdn | Four directions (Quiet glass, Darkroom, Archive, Liquid lens), signature moments, navigation options |
| `2026-10-quiet-glass-studio.html` | https://claude.ai/artifact/Cnqf3bbvPm6dBTaLseM5ut | Live palette, typeface and theme mixer for Quiet glass |

## Prototype

The clickable prototype and the design-system board are a private Claude artifact (rebuilt in Quiet glass on 2026-10-06):
https://claude.ai/artifact/G5K4Hdh5ApfE2qzNUT9SdU (only the owner can open it unless it's shared).

`prototype/` holds the artboard sources (`*.dc.html`) and the canvas layout (`canvas.json`). They render inside the
artifact's design canvas runtime, not as standalone pages. `prototype/generator/` holds the scripts that produce them:
run `node gen.js` then `node ds.js` from that folder to regenerate the artboards in `prototype/`; `check.js` renders them
to plain HTML for a quick look. Every screen has `theme` (dark, light) and `glass` (full, reduced, frosted) tweaks.

The screens are animated with the motion vocabulary from the design system board: staggered rise on entry, the dock
and Scan orb settling in, page stacks that fan on hover or press, edge search and lock in the camera with a 3.2 s
auto-capture ring, a white flash and the page flying into the tray, the "develop" light sweep on Review, the share
sheet rising, the size estimate rolling, highlighter sweeps on search matches, and spring switches. Every animation
ends in the resting layout, so reduce motion shows complete screens.

| Artboard | Screen |
|---|---|
| `Main` / `MainLight` | Library: search, resume card, recent documents as page stacks, dock with the Scan orb |
| `Camera` | Capture with live detection, auto-capture, mode switch, page tray (always dark) |
| `Review` / `ReviewLight` | One screen for crop handles, filters, rotate and the page strip |
| `Document` / `DocumentLight` | Pages, recognized text, Share / Edit / Copy text / Delete with undo |
| `Share` / `ShareLight` | Format, "fit under" size presets with the estimated size, searchable-text switch |
| `Search` / `SearchLight` | Results in titles and in text, with highlighted matches |
| `Settings` / `SettingsLight` | Scanning, text recognition, appearance (theme and glass tiers), privacy, about |
| `DesignSystem` | Saffron palette, Mona Sans scale, glass tiers, components, motion and haptics, Android notes |

The earlier "Glass on paper" artboards (Tools, Viewer, Privacy, separate Crop and Filters) were removed from the canvas;
they remain in the artifact's version history and in git history.
