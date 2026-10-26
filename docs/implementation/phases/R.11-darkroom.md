# Phase R.11 The darkroom: Review one page at a time

Roadmap: [ROADMAP §10a, row R.11](../../ROADMAP.md#10a-milestone-r-one-app). Pick R2. Plan:
[plan/05-capture.md](../../design/explorations/2026-10-redesign/plan/05-capture.md) option R2 (with R1's Adjust and clean-up
details). Board: `sections/05-capture.html`, article `data-id="R2"`. Decision D6 (the one finishing action reads "Save 3 pages")
in [MR-one-app](../MR-one-app.md#decisions). Built on R.1 (sheets, menus, chips, the undo host), R.2 (Trash for a page) and R.3
(the glossary).

## Files

Created:
- `feature/editor/api/src/main/kotlin/app/openscanner/feature/editor/api/ReviewPageKey.kt`: `reviewPageSharedKey(pageId)`, the
  shared-element key of a page's picture on the stack (the camera's tray uses the same key; see wiring).
- `feature/editor/impl/src/main/kotlin/app/openscanner/feature/editor/impl/AdjustSheet.kt`: the Adjust sheet, three tabs.
- `feature/editor/impl/src/main/kotlin/app/openscanner/feature/editor/impl/FilterChoices.kt`: the five chips' filters and the
  filter labels (moved out of the old panel).

Rewritten or changed:
- `ReviewScreen.kt`: the stack, the dots, the five chips, the tool bar, the summary page, the folder sheet, the saved snackbar.
- `ReviewViewModel.kt`: summary state (`summaryOpen`, `title`, `folder`, `folders`), `ShowSummary`, `SetTitle`, `ShowFolderSheet`,
  `SetFolder`; `DeleteCurrent(titleFormat)` now writes the page to Trash first (R.2); the name is written when the pages are saved;
  `edgesSearched` for the crop's "No edges found" line. The constructor takes `TrashRepository` and `FolderRepository`.
- `EditorEntries.kt`: Share after a save opens the share sheet for the document; the header no longer offers it. It also
  reads the first-save store (R.10) and opens the camera for "Scan another page".
- `feature/editor/impl/build.gradle.kts`: depends on `:feature:editor:api` and `:core:datastore`.
- `src/main/res/values/strings.xml`: the new labels, the two plurals ("Save %1$d pages" is kept; "Use on all %1$d pages" and
  "Saved %1$d pages" are new); the Trash name of a page ("%1$s, page %2$d"); "Page in Trash" for the undo message.
- Tests: `ReviewViewModelTest.kt`, `ReviewScreenshotTest.kt`.

Deleted: `EnhancePanel.kt` (its filters went to the chips, its sliders, switches and clean-up tools to Adjust).

## What the screen does

1. **The stack.** A `HorizontalPager` over the pages plus one summary page. The page in front is full size; pages already looked
   at shrink, lean aside and carry a tick; the next one waits on the right. The stack and the view model follow each other: a
   settled swipe selects the page, and a delete, a move or an undo moves the stack. While a page is pinch-zoomed the stack does
   not swipe (`userScrollEnabled` follows the zoom), so a pan stays on the page.
2. **Dots** in the header replace "Page 2 of 3". A tap goes to a page; a long press and a drag moves the page in front to where
   the finger lets go. TalkBack reads "Page 2 of 3".
3. **Five chips** under the page: Auto (with what it chose), Original, Colour, Gray, B&W. A look that implies adjustments applies
   them, as the old swatch strip did. The darkroom reveal still runs on each change.
4. **Tools** under the page: Retake, Rotate, Crop, Adjust. Each is 48 dp or more with a 13 sp label.
5. **Adjust** (`OsBottomSheet`): Light (brightness, contrast, detail), Paper (remove shadow, whiten paper, white balance, the
   curve "Find the curve", fit page, paper size), Clean-up (straighten lines, remove fingers, restore faded, drop colour, remove
   grid, erase, blur). Reset page at the foot, and "Use on all 3 pages" when there is more than one page.
6. **Page menu** in the header: Move page earlier, Move page later, and Delete page (to Trash, with Undo).
7. **Summary** past the last page: the pages fanned out, the name (editable), the folder (a sheet: top of the library or a
   folder), Add a page, and the one finishing action, "Save 3 pages". Saving writes the name, then leaves, and the snackbar
   offers Share for the saved document (8 s, with the ring).
8. **Crop** says "No edges found. Drag the corners" once the detector has looked and found none.

## Decisions

- **One finish.** The header's Done, Reset and Share go, and "Save page" goes. The only finishing action on a page is on the
  summary. The board drew Done on every page; the brief's single finishing action and D6 win, so a one-page document takes one
  swipe to the summary before its save.
- **Delete is Trash.** A page goes to Trash first (its row, with its files kept), then leaves its document. Undo puts it back from
  Trash at its old place. A process death in the window leaves it in Trash, as R.2 requires.
- **Find the curve and Straighten lines are one operation** (the dewarp). "Find the curve" in Paper shows the curve's choice
  (Auto or Set it myself, with the sliders) and turns the operation on; "Straighten lines" in Clean-up turns it on or off. Both
  read the same state.
- **Crop and brushes keep the whole screen** while they run, as before; their Done reads "Save" (a finished edit, per the glossary).
- **The first-save note (R.10's contract).** `EditorEntries` passes the `first_save` store (`FirstSaveSettings`, from
  `SettingsStoreFactory`, the same way the camera gets it). When a save finds `promiseDue` set, the person stays on the summary
  and sees `FirstSaveNote` with the Review's words. Keep it clears the flag and leaves to the document; Scan another page clears
  it, leaves the document and opens `CameraRoute()`. A save without the promise leaves at once, as before. Leaving by the back
  button keeps the flag set, so the note is shown on the next save.
- **Shared element.** The stack's current page carries `osSharedElement(reviewPageSharedKey(id))`. The camera tray must draw the
  same page under the same key for the lift to land on the stack (wiring below).
- **Name and folder.** The summary edits the document's own title and folder; the name is written when the pages are saved or
  the screen is left, never on each keystroke. An empty name keeps the old one.
- **Swatches.** The view model still makes filter swatches (the tests and the document's cache depend on it), but no screen draws
  them now. A later phase can drop the work.

## Try it

Open a document, tap a page's Edit (Review). The page fills the screen; the dots show where you are. Tap Auto, B&W; the page
develops. Tap Adjust: three tabs; Use on all 3 pages applies this look to every page. Swipe left past the last page: the summary
shows the name, the folder, Add a page, and "Save 3 pages". Change the name, tap Save: back on the document, a snackbar says
"Saved 3 pages" with Share. Hold a dot and drag it to move the page. Pinch a page to zoom; a swipe then pans, not turns.
Tap the header menu, Delete page: the page is in Trash and the snackbar offers Undo.

## Tests

- `ReviewViewModelTest`: the delete now asserts the Trash row ("Doc, page 2") and that Undo clears it; the summary comes after
  the last page and saves the typed name; a blank name keeps the old one; choosing a folder moves the document and shows it; a
  look chosen on one page stays on that page; Use on all pages gives every page the look behind one undo; the crop's "no edges"
  state is set only after the detector has looked.
- `ReviewScreenshotTest`: builds the view model with the two new repositories; its golden images must be re-recorded (the
  screen is redrawn).

## Not delivered

- The camera tray's side of the page lift (the key and the `osSharedElement`), R.10's file. See wiring.
- Goldens are not re-recorded (no build was run). The brush and crop screens are unchanged.
- The tap-count UI test in `app/src/androidTest` taps the old header Share; it needs the new flow (see wiring).
- Haptics, a double-tap zoom, and the reorder's TalkBack custom actions beyond the page menu's Move items.
