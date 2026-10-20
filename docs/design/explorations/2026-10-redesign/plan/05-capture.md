# 05 Capture: camera and review

Board section: `sections/05-capture.html` (`#s-capture`). Options C1, C2, C3 (camera) and R1, R2 (review).

## Problem and evidence

Evidence: `today/camera.jpg`, `today/review.jpg`, `today/crop.jpg` (Roborazzi goldens), the critique of 2026-10-19
(heuristic 3 "User Control and Freedom", issue 5 "Camera chrome", personas Casey and Jordan), and the code.

Camera (`feature/camera/impl/.../CameraScreen.kt`, `CameraChrome.kt`):

- `ModeRow` shows all 15 modes in one carousel: Document, ID card, Receipt, Whiteboard, Book, Book (RTL), Business
  card, QR and barcode, Text grab, Passport, Photo, ID photo, Long, Table, Evidence. The golden cuts the fourth at "Wh".
- `SecondaryControls` is one `horizontalScroll` row of about ten `OsChip`s: Lens, Grid, Level, Continuous, Several,
  Hands-free, Two sides, Backs (stack turned over / sheet by sheet), Now the backs, Discard, Shutter sound. Settings,
  a flow step (Now the backs) and a destructive action (Discard) are mixed in one row.
- `CameraAction.Discard` deletes the whole session with no confirm and no undo.
- `CameraTopBar` buttons (Close, Auto-capture/Manual pill, More camera controls, Torch) are 44dp and at the top.
- Naming: the orb's long-press (`core/designsystem/.../OrbModes.kt`, `app` strings) says "QR code"; the camera says
  "QR and barcode".

Review (`feature/editor/impl/.../ReviewScreen.kt`, `EnhancePanel.kt`, `CropEditorSurface.kt`):

- `ReviewHeader` holds Back, "Review" + "Page 1 of 3 · Auto", and trailing Done / Reset / Share. `ReviewBar` holds
  Rotate, Crop, Retake, More (11sp labels) and a saffron "Save page". Three ways to finish; Share leaves the editor
  before the page is saved.
- `EnhancePanel`: filters, three sliders (Brightness, Contrast, Detail), switches (Remove shadow, Whiten paper,
  Find the curve), clean-up chips (Straighten lines, Remove fingers, Restore faded, Erase, Blur) in one long panel.
- `MorePanel`: Paper, Apply this look to every page, Move earlier/later, Delete page. Reset is in the header.
- `CropToolbar`: Auto is disabled with no reason when no edges were detected.

Keep: light-trace edge (`QuadOverlay`), orb becomes the shutter, page lift (`PageLift.kt`), calm guidance words
("Got it" in saffron, `GuidanceWords`), darkroom reveal (`ResultImage`), glass loupe (`CropEditorSurface`).

## Camera options

### C1 Refine: five modes on the carousel, the rest in one place (Effort M)

Screen by screen:

- Viewfinder: top bar Close, Auto-capture pill, Camera settings (adjust icon, replaces "More camera controls"),
  Torch, all 48dp. The carousel holds five modes in this order: Receipt, ID card, Document (default, centred), Book,
  QR and barcode, then a sixth stop "More modes". Tray, shutter orb, Done 48dp.
- More modes sheet: the other ten, grouped. Paper: Whiteboard, Book (right to left), Long page, Table. Cards and IDs:
  Passport, Business card, ID photo. Text and codes: Text grab. Special: Evidence, Photo print. Each tile has a short
  line. Holding a tile pins it to the carousel in place of the least used everyday mode.
- Camera settings sheet, three sections. Taking pages: Continuous, Hands-free (book modes only), Shutter sound.
  Stacks of paper: Two sides (One side / Turn the stack / Sheet by sheet, merging the Two sides and Backs chips) and
  Several documents. Framing: Grid, Level, Lens. Then "Discard N pages".
- Flow steps leave the settings: "Now the backs" appears as a chip above the shutter once fronts are taken; the book
  page counter (pp. 12–13) stays on the viewfinder.
- Discard: closes the camera; the library shows "2 pages discarded" with Undo (10 s, the pages are kept in the
  session store until the snackbar ends). Close with pages taken asks: "Save 2 pages" / "Discard".

Compose and routes:

- `CameraChrome.kt`: `CameraTopBar` (48dp `CamCircleButton`, new icon), `ModeRow` takes a `pinnedModes` list plus a
  trailing "More modes" item, `SecondaryControls` replaced by `CameraSettingsSheet` (new file) using `OsBottomSheet`,
  new `MoreModesSheet` (new file). `ShutterButton`, `DoneButton` 48dp.
- `CameraViewModel.kt`: `pinnedModes` (DataStore, default five), `CameraAction.PinMode`, Discard becomes
  `DiscardWithUndo` (soft delete, purge after the snackbar). Close-with-pages confirm.
- `CameraScreen.kt`: contextual "Now the backs" chip and book counter on the viewfinder.
- Library snackbar: the shell's snackbar host (area 01/02 owns the library) receives the discard result.

Strings: rename `mode_book_rtl` "Book, right to left", `mode_long` "Long page", `mode_photo` "Photo print",
`several` "Several documents", `more_controls` "Camera settings". Add: `more_modes` "More modes", `more_modes_hint`
"Hold a mode to put it on the carousel", group titles (Paper, Cards and IDs, Text and codes, Special), ten one-line
descriptions, `two_sides_one` "One side", `two_sides_stack` "Turn the stack", `two_sides_each` "Sheet by sheet",
`discard_count` "Discard %d pages", `discarded_undo` "%d pages discarded", `close_save` "Save %d pages". Orb string
"QR code" becomes "QR and barcode".

Risks: daily users of a moved mode lose a tap until they pin it (needs a one-time hint). Soft-delete must survive a
process death during the undo window.

### C2 Bold: the camera picks the mode (Effort L)

- Viewfinder: Close, a calm detected-mode chip (Receipt ▾), Torch. No carousel and no settings row. "Got it" in
  saffron with what was found under it ("Lidl receipt, page 1"). Swipe up from the shutter row for Camera settings
  (C1's sheet).
- Tap the chip: "Scanning as Receipt" sheet with a one-line reason, the five everyday modes, "All 15 modes", a
  "Guess the mode" switch (off = C1 carousel behaviour), and a Camera settings row.
- The guess may change only while no page is taken. QR codes are read in every mode and offered as an "Open link"
  chip without switching mode.

Compose: new `ModeGuesser` in `feature/camera/impl` fed by the existing quad detector (aspect ratio, colour),
the ID-card and barcode readers; `DetectedModeChip`, `ModeSwitchSheet`; `CameraViewModel` state `guessedMode`,
`modeLocked`. Strings: `guess_mode` "Guess the mode", `guess_mode_off` "Off: stays on the mode you pick",
`scanning_as` "Scanning as %s", `all_modes` "All %d modes", reason lines per mode.

Risks: a wrong guess changes the filter and paper defaults. Needs accuracy measured on real pages before it is on by
default; ship C1 first and C2 as the switch.

### C3 Wild: a bead dial under the thumb (Effort L)

- Everything moves to the bottom third: one row of Close, mode chip (with live context such as pp. 12–13), Torch;
  then tray, shutter, Done. The top is only the page and the guidance words.
- Hold the shutter: the modes fan round it as glass beads (the same `OrbModes` beads as the library orb). Slide,
  the bead under the thumb grows and its name shows in big wide words; let go to switch. The last bead opens More
  modes and Camera settings.

Compose: reuse `core/designsystem/.../OrbModes.kt` as a shared `BeadDial`; `ShutterButton` gains long-press with
a threshold that never delays a tap; auto-capture pauses while the dial is open; TalkBack gets a plain mode list.

Risks: gesture conflict with tap-to-capture; discoverability (first-run hint).

## Review options

### R1 Refine: one finish, tools within reach (Effort S)

- Review: header Back, "Review" + "Page 2 of 3 · Auto", Undo. Page, page strip with add. Bottom half: filter
  swatches, tools Rotate, Crop, Adjust (was Enhance), Retake, More with 13dp labels and 48dp targets, then one
  saffron "Done" that saves every page. "Save page", the header Done, Reset and Share go.
- Adjust sheet: three sliders, Remove shadow, Whiten paper, then "Clean-up" folded into one row (opens Straighten
  lines, Remove fingers, Restore faded, Erase, Blur), "Use this look on all 3 pages" (moved from More), Reset page.
- After Done: a short sheet "Invoice March is saved · 3 pages": Share PDF, Scan more, Open, Back to the library.
- More keeps Paper size, Move earlier/later, Delete page (with Undo). Crop's Auto, when off, says "No edges found.
  Drag the corners".

Compose: `ReviewScreen.kt` (`ReviewHeader`, `ReviewBar`, `ReviewTool`, `MorePanel`, `CropToolbar`),
`EnhancePanel.kt` (fold clean-up into `CleanupSheet`, add apply-to-all and reset), new `SavedSheet`. The editor
route's result navigates to the saved sheet instead of firing Share.

Strings: rename `filter_magic_color` "Colour", `enhance` title to `adjust` "Adjust", `reset` "Reset page". Add
`cleanup` "Clean-up", `apply_to_all_n` "Use this look on all %d pages", `saved_title` "%s is saved",
`share_pdf` "Share PDF", `scan_more` "Scan more", `back_to_library` "Back to the library", `crop_auto_none`
"No edges found. Drag the corners". Remove `save_page` (merge into Done).

Risks: Share now needs a save first (one more sheet). Check that the saved PDF matches what Share produced before.

### R2 Bold: the darkroom, one page at a time (Effort M)

- A stack you swipe through: the page in front fills the screen, reviewed pages lean aside with a tick, the next
  waits on the right. Dots replace "Page 2 of 3". Filters are five single-tap chips; the darkroom reveal runs on each
  change. Tools under the page: Retake, Rotate, Crop, Adjust. Done on every page.
- Adjust in three tabs: Light (sliders), Paper (Remove shadow, Whiten paper, Find the curve, paper size), Clean-up
  (the five brushes). "Use on all 3 pages" at the bottom.
- Past the last page the stack fans out: name, folder, Add a page, Done. The snackbar after saving offers Share.

Compose: `ReviewScreen.kt` page area becomes a `HorizontalPager` with a custom stack transform; the tray's
`PageLift` hands its pages to the stack (shared keys); `EnhancePanel` split by tabs; a `ReviewSummary` end page.
Reordering stays in the document's page grid or a hold-and-drag on the dots.

Risks: pager plus pinch-zoom on the page; reorder discoverability.

## Recommendation

Build **C1 + R1** now: they fix every critique finding in this area (Discard, 44dp, cut-off carousel, the QR name,
three exits, Share before save, buried clean-up) with moderate work and no new detection. Then take **R2** as the
Review's next step: it reuses R1's Adjust sheet and saved flow and makes the page-lift-to-stack motion the signature
of the scan loop. Keep **C2** as an experiment behind "Guess the mode" once the guesser is measured; C3 is the
strongest idea for one-handed use but should wait until the orb's bead gesture proves itself in the library.

## Build first

1. Discard with undo and the Close confirm (smallest change, biggest safety win).
2. Camera settings sheet replacing `SecondaryControls`; 48dp top bar.
3. Five-mode carousel + More modes sheet + pin; one "QR and barcode" name.
4. R1: one Done, Adjust with folded Clean-up, saved sheet with Share.

## Open questions for the owner

1. Which five modes are the defaults? The board proposes Receipt, ID card, Document, Book, QR and barcode.
2. Should Done in Review say "Done" or name the count ("Save 3 pages")? The board shows "Done".
3. Is a 10-second undo enough for a discarded scan, or should discarded sessions also land in the Trash?
