# Phase R.4 Four stops and Find

Roadmap: [ROADMAP §10a, row R.4](../../ROADMAP.md#10a-milestone-r-one-app). Picks N2 (four stops) and P2 (one work chip).
Plan: [01-navigation.md](../../design/explorations/2026-10-redesign/plan/01-navigation.md) option N2,
[08-systems.md](../../design/explorations/2026-10-redesign/plan/08-systems.md) option P2, [MR-one-app.md](../MR-one-app.md) D7.

## Files

Navigation (`core:navigation`)
- `Routes.kt` (changed): `DockDestination` is Library, Find, orb (SCAN), Tools, Settings; `barStops` lists the four bar stops.
  New `NavKey.dockSubStop()` (Find's results, timeline and shelf to Find; the tool screens to Tools) and `NavKey.isToolRoute()`.
- `ListDetail.kt` (changed): `dockDestination(wide)` keeps a sub-screen's stop highlighted on a wide window.
- `src/test/.../DockDestinationTest.kt` (new).

Designsystem (`core:designsystem`)
- `component/ScanOrb.kt` (changed): `OsDockSlot` takes its width from the caller (`weight`), gains `labelAlpha` (the slim fade)
  and `showLabel` (labels drop; the slot keeps its name as its content description).

Shell (`app`)
- `shell/OpenScannerShell.kt` (rewritten): four stops, slim on scroll (no tuck), `DockFade` under the dock, the work chip on the
  dock tabs, Find shortcut (`OsShortcut.SEARCH`) switches to the Find stop, orb modes in carousel order (Receipt, ID card,
  Document, Book, QR and barcode).
- `shell/Dock.kt` (new): `Dock` and `DockRail` with four stops around the orb; `dockLabelsShown` (labels drop below 360 dp or at
  1.5x text); bar height 56 dp at rest, 44 dp slimmed.
- `shell/WorkChip.kt` (new): `WorkChip` (ring, "3 working", or "1 failed" with nothing running), `WorkSheet` (one `OsBottomSheet`
  listing every ledger item: kind, document, a real number, Stop / Send now / Try again through `WorkLedger.perform`).
- `res/values/strings.xml` (changed, Edit only): `nav_find`, `nav_tools`, the `os_app_work_*` strings.
- `src/test/.../shell/DockAndWorkChipRulesTest.kt` (new).

Find (`feature/search/impl`)
- `SearchScreen.kt` (changed): `topLevel` (title, no back arrow); with an empty field, Recent searches, Show a card, By month tiles
  and the smart folders; with a query, action matches above the documents (`FindMatcher`).
- `SearchEntries.kt` (changed): Find is `SearchRoute` with `topLevel = true`; injects `RecentSearches`, the tool set and the
  settings sections; records a recent search when a result is opened.
- `FindMatcher.kt` (new, pure), `FindCandidates.kt` (new: tool and settings candidates, tool synonyms), `RecentSearches.kt`
  (new, process-held store).
- `res/values/strings.xml` (changed).
- `src/test/.../FindMatcherTest.kt` (new): matching, ranking, the cap, recent-search rules.

Inbox (`feature/inbox/impl`)
- `InboxScreen.kt` (changed): `onBack` passed to `OsScreen`, so Suggestions has a back arrow.

Transfer (`feature/transfer/impl`)
- `TransferWork.kt` (new): `TransferWorkState` (the session's phase, published by its view model; Stop reaches the controller),
  `TransferWorkReporter` (a `WorkReporter` with source `transfer`), pure `transferWorkItems(phase)`.
- `TransferViewModel.kt` (changed): publishes each phase; clears on `onCleared`.
- `src/test/.../TransferWorkTest.kt` (new).

Workers (tags and progress only; no behaviour change)
- `core/domain/.../ocr/OcrBackfill.kt`: `READING_TEXT` tag; the count also under `os.done`/`os.total`.
- `core/domain/.../pipeline/PipelineWorker.kt`: `PREPARING_PAGES` tag with `os.doc.<id>`.
- `core/domain/.../pack/PackDownloadWorker.kt`: `LANGUAGE_PACK` tag; percent as `os.done`/`os.total` out of 100.
- `core/domain/.../importing/ImportWorker.kt`: `IMPORT` tag (with the target document); count under the ledger keys.
- `feature/backup/impl/.../BackupWork.kt`: `BACKUP` tag, periodic; percent under the ledger keys.
- `feature/migration/impl/.../MigrationWork.kt`: `IMPORT` tag on the migration import, `EXPORT` on the library export; counts
  under the ledger keys.

## Design decisions

- **Four stops, one orb.** The bar is Library · Find · orb · Tools · Settings, with an 84 dp gap for the orb between the second and
  third stop. Stops are `weight(1f)` so they share any width; the labels drop below 360 dp or at 1.5x text, and each stop keeps its
  name for TalkBack.
- **Slim, not tuck.** On scroll the bar goes from 56 to 44 dp and its labels fade; it never hides. Under reduce motion the change
  is immediate. Scrolling back up restores it. This replaces idea 11's tuck (the owner picked N2 knowing it).
- **The dock belongs to the four top-level keys.** A sub-screen (a timeline, a tool workbench) takes the whole window on a phone, as
  before. On a wide window its stop stays highlighted, as a document's list does.
- **Find is `SearchRoute`.** The same screen as the old search, with the title and no back arrow. Opening a result from Find still
  goes to the page viewer. Smart folders keep their own entry.
- **Action matches are words, not a second index.** A candidate matches when every typed word starts a word of its title, its
  subtitle or its answers-to words. The answers-to words come from a small table in `FindCandidates.kt` keyed by tool id, and from
  `SettingsSection.searchKeywords`. A tool that needs a document opens the Tools stop, which asks which document.
- **Recent searches live for the process.** A search is recorded when the person opens one of its results. It is not persisted yet
  (see Not delivered).
- **One work chip.** It shows only while something runs or has failed, on the dock tabs (never in the camera or a full-screen
  viewer), at the top centre so it never covers the orb. Its ring is the mean progress of the jobs that can count. Failures
  show in the error colour and sort to the top of the sheet (the ledger's order).
- **Transfer is a source of its own.** The session's controller is created per view model, so the session publishes its phase to a
  singleton state; the screen's leaving (`onCleared`) publishes Idle, so no stale job stays in the chip.

## Try it

1. Open the app. The dock shows Library, Find, the orb, Tools and Settings. Tap Find: the title Find, no back arrow, the search
   field, Show a card, By month tiles. Tap a month: the timeline opens; Back returns to Find.
2. Type `compress` in Find: "Make a PDF smaller" appears above the documents. Tap it: the Tools stop opens (it asks which document).
3. Open a result from a search, then return to Find: its words appear under Recent searches. Remove clears them.
4. Scroll a list down: the dock slims to 44 dp and its labels fade; scroll up and it returns. Tap each stop: one tap reaches it.
5. Start a backup from Settings or an import: a chip at the top of the Library reads "1 working". Tap it: the sheet lists the job
   with its number and Stop. Stop removes it.
6. Suggestions (Settings or the Library strip): the top bar has a back arrow.
7. Hold the orb: the modes fan out in the order Receipt, ID card, Document, Book, QR and barcode.

## Not delivered

- Recent searches are held for the process only. Persisting them needs a settings file in `core:datastore` and a dependency on it
  from `feature/search/impl`, both outside this lane.
- The Find sections' loading state is the search's own progress indicator; no skeleton.
- The Library's own header (the strip, the More menu, the removed chips) is R.5's, not this lane's.
- The chip's sheet shows no "Show details" for failures; the reason sentence is the detail.
- Backup failures do not reach the chip: WorkManager reports a periodic job as enqueued after each run, so a failed backup has no
  FAILED state for the ledger to read. The backup notification still says why.
- `PipelineWorker` writes no `os.reason`: `DocumentPipeline.process` returns success for a document with no pages, so the worker
  cannot tell "gone" from "done". The ledger shows its failures as unknown.
- `PackDownloadWorker` writes no `os.title` (the pack name is not in its input data).
- Settings sections open their own page (`SettingsSectionRoute`) from Find, not a scroll to a row on the settings list.
