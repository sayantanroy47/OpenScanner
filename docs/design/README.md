# Design

**Direction: "Quiet glass"** (chosen 2026-10-06; it replaces the louder "Glass on paper"). See
[PRD §12](../PRD.md#12-experience-design-principles).

- **Glass only on things that float:** the dock, the Scan orb, the resume card and the camera controls.
  Everything else sits flat on a pre-baked paper texture (warm graphite in dark mode, warm off-white in light).
- **Documents are the hero:** real page thumbnails; multi-page documents show as small stacks.
- **Color: Saffron.** One amber accent (`#F2B13A` dark / `#955A09` light), used once per screen. Saffron-glass Scan orb.
- **Type: Mona Sans.** Wide cut for titles, normal width for UI, tabular figures for numbers. Bundled, no downloadable fonts.
- **Icons:** the Fold family: bare line icons, never boxed, with one saffron detail when active. No glowing outlines on
  ordinary controls.
- **Navigation:** a trimmed floating glass dock (Library, Scan orb in a round cut-out, Settings). Search sits at the
  top of the library. No Tools drawer in v1.0.
- **Review:** crop, filters and rotate share one screen with a page strip.

## Explorations

The boards used to choose the direction were removed after 1.0.2; their sources stay in
[`explorations/` at that tag](https://github.com/sayantanroy47/OpenScanner/tree/v1.0.2/docs/design/explorations) (each was published as a private artifact):

| File | Artifact | What it shows |
|---|---|---|
| `2026-10-ui-directions.html` | https://claude.ai/artifact/RcRNsepJ9FdFbYZdzffFdn | Four directions (Quiet glass, Darkroom, Archive, Liquid lens), signature moments, navigation options |
| `2026-10-quiet-glass-studio.html` | https://claude.ai/artifact/Cnqf3bbvPm6dBTaLseM5ut | Live palette, typeface and theme mixer for Quiet glass |
| `2026-10-ui-idea-board.html` | https://claude.ai/artifact/8aDeyWhPKeyk5FmsmugPy8 | 30 live UI ideas with Yes/Maybe picks; the 20 picked are listed below |
| `2026-10-redesign-board.html` | https://claude.ai/artifact/Ae2ewGvd6ShjK3F9z5kyrU | Whole-app redesign after the 2026-10-20 critique: 36 options in 8 areas, picks saved in `redesign/picks`. Plan: [2026-10-redesign-plan.md](2026-10-redesign-plan.md); sources in `explorations/2026-10-redesign/` |

## Signature details (idea board, picked 2026-10-15)

Quiet glass stays the direction; these are the details layered on it. Numbers are the board's.

| # | Idea | Where it lives |
|---|---|---|
| 01 | **Fold icon family**: own line icons, dog-eared pages, one saffron detail when active | `core:designsystem` `icon/OsIcons.kt` |
| 02 | **Icons that move**: each icon's own tap moment (lid lifts, plane flies, check draws) | `icon/OsIcon.kt`, used by every icon button, chip and dock slot |
| 04 | **Paper-cut spot icons** for onboarding, empty states and settings headings | `component/PaperCut.kt` |
| 06 | **Empty states as small scenes** (library, search, trash) | `component/EmptyScene.kt` |
| 07 | **Light that follows tilt** on the dock, the orb and every glass sheet | `glass/TiltLight.kt`, `GlassSurface`, `ScanOrb` |
| 10 | **Hold the orb for modes**: Document, Receipt, ID card, Book, QR code fan out as glass beads | `component/OrbModes.kt`, the shell |
| 11 | **Dock tucks into the orb** while a list scrolls down | the shell's nested-scroll watcher |
| 12 | **Living stacks**: each document leans its own way, fans when held, wears its page count | `PaperStack` |
| 13 | **Continue card** for the newest scan of the day | the library |
| 15 | **Wide titles that collapse** into a glass bar; month headings with counts | `core:ui` `LargeTitle.kt`, the library |
| 17 | **Light-trace edge**: light runs round the page, closes with a tick and corner brackets | the camera's `QuadOverlay` |
| 18 | **The orb becomes the shutter**, as a shared element, while the library dissolves into the viewfinder | `motion/Shared.kt`, `core:navigation` `NavScoped.kt` |
| 19 | **Page lift**: the new page rises flat, then drops onto the tray | the camera's `PageLift.kt` |
| 20 | **Calm guidance**: big wide words, "Got it" in saffron | the camera's `GuidanceWords` |
| 21 | **Darkroom reveal** when the filter changes | the review's `ResultImage` |
| 22 | **Glass loupe** on crop, with a snap pulse | the editor's `CropEditorSurface` |
| 23 | **Pages with weight**: a held page lifts, the others step aside before the drop | the document grid |
| 25 | **The cover opens**: the library card's page becomes page 1, the rest deal out | `SharedKeys.cover`, the document grid |
| 27 | **Desk lamp**: a faint warm light in the paper's top-left corner, never animated | `PaperTokens.lampAlpha`, `PaperSurface` |
| 29 | **More theme families**: Lamplight, Ink, Linen beside Quiet glass, chosen in Settings, Appearance | `theme/ThemeFamilies.kt` |

Every one of them is still under reduce motion and battery saver: each draws its resting state directly.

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
