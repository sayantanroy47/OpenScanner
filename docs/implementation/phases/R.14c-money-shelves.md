# Phase R.14c Money, shelves and ID photo on the workbench

Roadmap: [ROADMAP §10a, row R.14](../../ROADMAP.md#10a-milestone-r-one-app), pick X2. Shared rules:
`docs/design/explorations/2026-10-redesign/plan/07-identity.md` (X2 and its "Shared rules" table), board
`sections/07-identity.html` (`data-id="X2"`). Frame and states: R.1 (`OsWorkbench`, `OsWorkbenchListFrame`, the states kit)
and R.2 (Trash, the 8 s Undo). Words: R.3 (glossary, W2 Advanced table). Gaps left by R.6: "Keep for a warranty" and the
warranty document id.

## What was built

- **Expenses** (`LedgerScreen.kt`): `OsWorkbenchListFrame` with the back arrow, "Expenses" and its line, "Add an entry" as the
  + icon, and "Read a receipt" pinned as the one primary. The eight category chips are one 48 dp row ("All categories"), which
  opens a sheet of categories with a check on the chosen one. Totals are a figure (`headlineSmall`, tabular). Report, E-invoice
  and Warranties are three tiles. Delete keeps the ledger's own 8 s Undo (R.2).
- **Read a receipt / Read totals** (`FinancialReadScreen.kt`): an `OsWorkbench`. The document's page lies on the desk
  (`PageThumbnail`, `renderPath` first), and each value the read took from that page is outlined in saffron from its `ReadBox`
  (`ReadHighlights.kt`). The total heads the sheet; the values are the sheet's body; items and checks sit under Advanced; "Edit
  first", "Read again" and "Choose another document" are below the values. "Add to the ledger" is the pinned primary. Filing
  ends in a done card that names where it went and offers Undo, in place of the old snackbar. A storage failure is the failed
  card with Try again. A file read (e-invoice) has no page, so the desk shows the receipt mark.
- **Warranties** (`WarrantyScreens.kt`): the list on the frame, with "New warranty" as the + icon. The editor is on the frame too,
  with Save pinned at the foot; its Delete keeps its Undo. "Keep for a warranty" (`MoneyDocumentActions.kt`,
  `KeepForWarrantyDocumentAction`) is a row on a receipt's Do more sheet and opens `WarrantyRoute(documentId)`. The editor then
  takes the document as the receipt and its title as the product's name (`WarrantyEditorViewModel.prefillDocumentId`).
- **Report and Add an entry** (`ReportScreen.kt`, `ExpenseEditorScreen.kt`): the same frame and back pattern. The entry's Save is
  pinned.
- **People, kits, IDs and cards, notes** (`PeopleScreen`, `KitsScreen`, `ShelfScreen`, `PersonScreen`, `KitScreen`, `CardScreen`,
  `NotesScreen`): each on `OsWorkbenchListFrame`. Back is on the start side; the other icons (pin, delete) are in `actions`. The
  people screen's kind picker is one row that opens a sheet (four kinds, past the three-answer rule). Kit and person deletes go to
  Trash with Undo (R.2, `KitTrashHandler`, `PersonTrashHandler`).
- **ID photo** (`IdPhotoScreen.kt`): the frame step is an `OsWorkbench`. The picture is on the desk, cut to the preset's window with
  the head guide and dragged or pinched there; the nudge buttons sit under the page. Photo size, Background and Print sheet are
  three rows, each opening its own sheet. Make photo is the primary. The result step puts the made photo on the desk, with its
  size as the sheet heading, the rule notes, the share, print and save choices, and Share the photo as the primary. The close X is
  now a back arrow.

## Design decisions

1. **Back on the start side, always.** The shelves screens had the back button in the trailing slot; `OsWorkbenchListFrame` takes
   `onBack`, and the other icons go in `actions`.
2. **Totals and tiles, not chips.** Filters that are choices (the category, the kind, the photo size, the background, the sheet)
   are rows that open a sheet, because `OsChip` is for filters only and the rule is at most three visible answers.
3. **The desk shows what the tool will do.** The read's values are drawn where they were read; a value without a position is
   listed but not drawn (typed or file reads).
4. **No invented progress.** The ID photo maker reports no progress, so Make photo is disabled with "Making photo" while it runs,
   not a job card with a fake count. A real count needs a progress callback in `IdPhotoMaker`.
5. **Filing is undoable on the card.** The reader's done card carries the Undo, so the undo is where the result is.

## Wiring for the orchestrator

- `core/navigation/.../Routes.kt` (R4's file): `WarrantyRoute` takes the optional document id the R.6 gap asked for:
  ```kotlin
  data class WarrantyRoute(val warrantyId: String? = null, val documentId: String? = null) : NavKey
  ```
  `MoneyEntries`, `KeepForWarrantyDocumentAction` and the warranty entry use `documentId`; they do not compile until this is in.
  The route is already a `subclass(...)` in `EntryInstaller.kt`; no new serializer line.
- No new `@Provides`, worker, migration, route or database entity. `KeepForWarrantyDocumentAction` is contributed by
  `@ContributesIntoSet`; `DoMoreRanking` needs no entry (an unranked action is `NORMAL`).
- `MoneyEntries` reads pages through `DocumentRepository.pages(id)`, which already exists.

## Try it (emulator)

1. Tools › Expenses: the period, then "All categories" opens the category sheet; pick "Travel" and the totals change. Three tiles
   below the totals; "Read a receipt" at the foot.
2. Open a receipt › Do more › Read totals: the receipt is on the desk with the total, the vendor and the date outlined; Advanced
   shows the items and checks; "Add to the ledger" files it and the done card's Undo takes it back.
3. Open a receipt › Do more › Keep for a warranty: a new warranty opens with the receipt linked and the product named after it.
4. Expenses › Warranties: the list with + New warranty; a row opens the editor with Save at the foot.
5. People: "Kind" opens the four kinds sheet. Kits and notes open on the frame with their back arrow on the left.
6. ID photo (from a scanned page): the window on the desk; "Photo size" opens the presets; Make photo; the result has the photo on
   the desk and Share the photo at the foot.

## Not delivered

- **Progress for Make photo.** The maker reports none; see decision 4.
- **Padding in the content of these screens.** The shelves and money bodies still use raw `.dp` padding that predates R.14c; the
  OsSpacing lint covers them when the owning lane next touches them.
- **Screenshot goldens.** Not recorded (the orchestrator records them). The money and shelves goldens change: the chips and
  headers are gone.
- **Device sign-off** at 200 % text and in RTL on the Lite tier, including the ID photo's gestures on the desk.
- **The reader's highlight for a field read without a position**: such a field is listed, not drawn.
- **Notes' own delete Undo** stays as it was (R.2 keeps it).

## Tests

- `ReadHighlightsTest` (new): the marks a read draws, their order, the page the desk opens on, and the page clamp.
- `KeepForWarrantyDocumentActionTest` (new): offered on a receipt only; opens a warranty with the document.
- `WarrantyEditorViewModelTest`: a prefill links the receipt and names the product; a document no longer in the library is not
  linked.
- `FinancialReadViewModelTest`: the pages reach the desk; the page opens on the numbers' page; a page turn is clamped.
- `MoneyScreenshotTest`: the ledger, warranties and report now take `onBack`.
