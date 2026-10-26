# Fix B2: Do more on PDFs, the viewer's bottom bar, the tab strip

Fixer B2 of Milestone R, after R.6 (Do more) and R.8 (the pages). Plan: [MR-one-app.md](../MR-one-app.md) D12; this note only
records the three defects fixed and where the shared code now lives. The R.6 note still describes the sheet in
`feature/document/impl`; that is no longer where it lives (see below).

## What was fixed

1. **PDFs in the viewer get the ranked Do more sheet.** The viewer's "Page tools for this document" button opened the flat
   dropdown of every `DocumentAction`. It now opens the same sheet the document screen opens: the same ranking table, the same
   two tiles, rows, Advanced last, and "All tools" navigating to `AllToolsRoute(documentId)`.
2. **The viewer's bottom bar fits 360 dp at 200 % font.** The Scroll, Page and Spread chips sat beside the back, forward,
   annotate and go-to buttons in a horizontally scrolling box, so "Page" was cut mid-pill. The three chips now have a line of
   their own, wrap rather than scroll, and keep their labels.
3. **Tab titles end in an ellipsis.** A tab's title is one line that ends in "…" past 200 dp (padding included), so the start
   of "24. 19 Oct, 22:37" stays readable. The pill keeps the look of `OsChip` (the same 48 dp target and 40 dp pill, the same
   selected lift), because `OsChip` has no line limit.

## Where the shared code lives now

- **`core/navigation/.../DoMore.kt`** (new, pure Kotlin beside `DocumentAction.kt`): `DocumentTool` (action and destination),
  `DoMoreOffer` (`top`, `rest`, `advanced`, `size`, `EMPTY`, `TILE_COUNT`) and the top-level `rankedOfferFor(document, actions)`,
  moved unchanged from `DocumentToolMenu`. `DoMoreRanking` is unchanged.
- **`core/ui/.../DoMoreSheet.kt`** (new): the `DoMoreSheet` composable and the `DoMoreEntry` interface (`labelRes`, `icon`).
  The sheet is generic over `DoMoreEntry`. It cannot name `DocumentTool` directly: `core:navigation` already depends on
  `core:ui`, so `core:ui` naming `core:navigation` would be a cycle. `DocumentTool` implements `DoMoreEntry`.
- **`core/ui/src/main/res/values/strings.xml`** (Edit): `os_core_ui_do_more`, `os_core_ui_all_tools`,
  `os_core_ui_all_tools_count` (plural), moved from `feature/document/impl`.
- **`feature/document/impl`**: `DocumentToolMenu` keeps `toolsFor`, `doMoreFor` and `offerFor`, and its companion
  `rankedOfferFor` delegates to `core:navigation` (imported with an alias so the call is not recursive). `DoMoreSheet.kt` is
  deleted. `DocumentScreen` calls the core sheet with the offer's three lists. `DocumentEntries` imports `DoMoreOffer`. The
  feature's `all_tools` strings are removed; `action_do_more` stays, for the bar's button.
- **`feature/viewer/impl`**: `ViewerToolMenu.doMoreFor(id)` (the ranking, for a library document; an unknown one is `EMPTY`).
  `PdfViewerScreen` loads it for a library document and passes it to `PdfViewerContent` as `doMore` (replacing `tools`).
  `ChromeTop` shows the overflow button only when the offer has a tool, and opens `DoMoreSheet` in its box; the sheet's title is
  the document's title. A file another app shared has no document id, so it gets no button, as before.

## Design decisions

1. **One sheet, one ranking.** The viewer and the document screen call the same composable with the same offer, so a tool
   is offered in the same order and at the same place wherever the document is opened.
2. **A generic sheet, not a shared navigation type.** The sheet needs only a label and an icon from a tool. The `DoMoreEntry`
   interface gives it exactly those, which keeps `core:ui` below `core:navigation`.
3. **The viewer's button appears when the offer has a tool**, as the old dropdown did. "All tools" is a row of the sheet, so a
   document with no ranked tool shows no button (the Tools stop still lists every tool).
4. **The view modes wrap, not scroll.** A `FlowRow` keeps each chip whole: at 360 dp they sit on one line, and at 200 % font
   they wrap onto two lines, so no segment is cut. The labels are unchanged ("Scroll", "Page", "Spread"), so no icon-only
   fallback was needed.
5. **The tab pill is local to the viewer.** It copies `OsChip`'s look with a title line limit. `OsChip` takes no line limit
   and lives in `core:designsystem`, which this fix does not own.

## Tests

- **`core/navigation/src/test/.../DoMoreOfferTest.kt`** (moved from `feature/document/impl`, now on `rankedOfferFor` and
  `DocumentTool`): the empty document, the receipt tiles, Advanced last, a non-applicable action, a third TOP action going to
  the rows, and the tool carrying its action's label and icon. `DoMoreRankingTest` is unchanged and still applies.
- **`feature/document/impl/src/test/.../DocumentToolMenuTest.kt`** (two added): an unknown document through the ranked offer and
  the flat list, and `DocumentToolMenu.rankedOfferFor` equal to the `core:navigation` function.
- **`feature/viewer/impl/src/test/.../ViewerToolMenuTest.kt`** (two added): a PDF's `doMoreFor` ranks FILL_SIGN and MAKE_FILLABLE
  as tiles, the history row next, and EXPERT_COMPRESS under Advanced, with each destination for the document; and an unknown
  document, and one with a single tool, give the expected sizes.

Nothing was compiled or run: no Gradle, no emulator, per the rule.

## Wiring for the orchestrator

- No `app/**` edits. `AllToolsRoute` already exists in `RoutesR6.kt` and is registered in `EntryInstaller` (line 91).
- Roborazzi: the viewer's goldens that show the bottom bar (`PdfViewerScreenshotTest`, `PdfViewerAnnotateScreenshotTest`,
  `PdfViewerFillSignScreenshotTest`, `ViewerWorkspaceScreenshotTest`) change: the bar is one row taller and the tab pill has
  the new line limit. Re-record them; nothing was recorded here.

## Try it (device)

- Open a PDF from the library, tap the page tools button (the three dots at the top right): the sheet shows the ranked tiles,
  the rows, "All tools" with its count, and Advanced last. Tapping "All tools" opens All tools on that document.
- At 360 dp with 200 % font, the bottom bar shows Scroll, Page and Spread in full, on one or two lines.
- Open two or more PDFs: each tab title ends in "…" past about 200 dp, and its start is readable.

## Not delivered

- The tab strip's cause in the report ("24. 19 Oct, 22:37" shown as "24") was not reproduced on a device; the fix caps the pill
  and ends the title in an ellipsis, which is the behaviour asked for, but it has not been seen on a phone.
- The R.6 "not delivered" items are unchanged: nothing here adds a tool to the ranking.
