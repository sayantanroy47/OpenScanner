# Phase R.1 Foundations: the parts every later phase uses

Roadmap: [ROADMAP §10a, row R.1](../../ROADMAP.md#10a-milestone-r-one-app). Picks X2, Y1, P2, W2. Plan:
[MR-one-app.md](../MR-one-app.md) (D3, D4, D5).

## Visual parts (R1a)

The shared look every later phase builds on: the solid title bar, quiet chips, one menu, one sheet, one confirm, the dock
fade, the states kit, the workbench and the Advanced convention. No feature screen is migrated here; later phases move
their screens onto these parts.

### Files

- `core/designsystem/.../component/Buttons.kt` (changed): quiet selected `OsChip`, 48 dp chip target, new `OsDangerButton`.
- `core/designsystem/.../component/Sheets.kt` (new): `OsBottomSheet`, `OsSheetSurface`, `OsSheetHandle`, `OsSheetTitle`.
- `core/designsystem/.../component/ConfirmSheet.kt` (new): `ConfirmSheet`, `ConfirmDeleteForeverSheet`.
- `core/designsystem/.../component/Menu.kt` (new): `OsMenu`, `OsMenuItem`, `OsMenuDivider`, `OsMenuButton`.
- `core/designsystem/.../component/DockFade.kt` (new): `DockFade`, `DockFadeHeight`.
- `core/designsystem/.../component/Skeleton.kt`, `DelayedLoading.kt`, `StateCards.kt`, `PageSheet.kt` (new): the states kit
  and the page on the desk.
- `core/designsystem/src/main/res/values/strings.xml` (new; shared with R1b).
- `core/ui/.../LargeTitle.kt` (changed): solid `OsCollapsedTitleBar` with `subtitle` and `leading`.
- `core/ui/.../OsScreen.kt` (changed): `onBack` (v2) and `OsBackButton`.
- `core/ui/.../OsWorkbench.kt`, `WorkbenchPreview.kt`, `Advanced.kt` (new).
- `core/ui/src/main/res/values/strings.xml` (strings added).
- `app/.../shell/DesignGalleryScreen.kt` (changed): "Preview as" controls and five R.1 sections.
- Tests: `core/designsystem/src/test/.../component/DelayedLoadingGateTest.kt`, `TimeLeftTest.kt`;
  `core/ui/src/test/.../AdvancedSummaryTest.kt`.

### Public API (for later phases)

`core:designsystem`, package `app.openscanner.core.designsystem.component`:

```kotlin
fun OsChip(text, onClick, modifier, selected = false, enabled = true, leading: ImageVector? = null, tone: ChipTone = ACCENT) // tone now inert
fun OsDangerButton(text: String, onClick: () -> Unit, modifier = Modifier, enabled = true, icon: ImageVector? = null)
fun OsBottomSheet(onDismiss: () -> Unit, modifier = Modifier, title: String? = null, subtitle: String? = null,
                  dismissible: Boolean = true, content: @Composable ColumnScope.() -> Unit)
fun OsSheetSurface(modifier = Modifier, shape: RoundedCornerShape = top 28 dp, content: @Composable () -> Unit)
fun OsSheetHandle(modifier = Modifier)
fun OsSheetTitle(title: String, modifier = Modifier, subtitle: String? = null)
fun ConfirmSheet(title: String, consequence: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit,
                 modifier = Modifier, keepLabel: String = "Keep it", danger: Boolean = true, extra: (@Composable () -> Unit)? = null)
fun ConfirmDeleteForeverSheet(name: String, onConfirm, onDismiss, modifier = Modifier, pageCount: Int? = null, consequence: String? = null)
fun OsMenu(expanded: Boolean, onDismiss: () -> Unit, modifier = Modifier, offset: DpOffset = 0, content: @Composable ColumnScope.() -> Unit)
fun OsMenuItem(label: String, onClick: () -> Unit, modifier = Modifier, icon: ImageVector? = null, trailing: String? = null,
               danger: Boolean = false, enabled: Boolean = true)
fun OsMenuDivider(modifier = Modifier)
fun OsMenuButton(modifier = Modifier, contentDescription: String = "More", icon: ImageVector = OsIcons.More,
                 content: @Composable ColumnScope.() -> Unit)
fun DockFade(modifier = Modifier, height: Dp = DockFadeHeight)   // val DockFadeHeight = 120.dp
fun Modifier.osSkeleton(shape: Shape = RoundedCornerShape(8.dp)): Modifier   // @Composable
fun OsSkeletonLine(modifier = Modifier, widthFraction: Float = 1f, height: Dp = 12.dp)
fun OsSkeletonText(lines: Int, modifier = Modifier)
fun OsSkeletonPageStack(modifier = Modifier, tilt: Float = 0f, caption: Boolean = true)
fun OsSkeletonRow(modifier = Modifier, leading: Boolean = true)
fun OsSkeletonChip(modifier = Modifier, width: Dp = 72.dp)
class DelayedLoadingGate(showAfterMillis: Long = 300, holdMillis: Long = 400) { fun update(loading: Boolean, nowMillis: Long): LoadingFrame }
data class LoadingFrame(val showSkeleton: Boolean, val recheckInMillis: Long?)
fun rememberDelayedLoading(loading: Boolean, showAfterMillis: Long = 300, holdMillis: Long = 400): Boolean
fun OsLoadingGate(loading: Boolean, skeleton: @Composable () -> Unit, modifier = Modifier,
                  loadingLabel: String = "Loading", content: @Composable () -> Unit)
fun osPageOf(page: Int, total: Int): String   // "Page 3 of 12"
fun OsProgressCard(title: String, fraction: Float, modifier = Modifier, count: String? = null, icon: ImageVector? = null,
                   secondsLeft: Int? = null, canLeave: Boolean = true, onStop: (() -> Unit)? = null)
fun OsProgressBar(fraction: Float, modifier = Modifier)
fun OsDoneCard(title: String, modifier = Modifier, detail: String? = null, nextStep: String? = null,
               onNextStep: (() -> Unit)? = null, onUndo: (() -> Unit)? = null, thumbnail: (@Composable () -> Unit)? = null)
fun OsFailure(title: String, reason: String, fixLabel: String, onFix: () -> Unit, modifier = Modifier,
              otherWayLabel: String? = null, onOtherWay: (() -> Unit)? = null, details: String? = null, art: (@Composable () -> Unit)? = null)
fun OsFailureCard(reason: String, onFix: () -> Unit, modifier = Modifier, fixLabel: String = "Try again",
                  otherWayLabel: String? = null, onOtherWay: (() -> Unit)? = null, details: String? = null, thumbnail: ...? = null)
sealed interface TimeLeft { Seconds(value: Int); Minutes(value: Int) }; fun timeLeftOf(seconds: Int): TimeLeft?; fun timeLeftText(t: TimeLeft): String
enum class PageRing { NONE, WORKING, FAILED }
fun OsPageSheet(modifier = Modifier, tilt: Float = 0f, ring: PageRing = NONE, content: @Composable BoxScope.() -> Unit = {})
const val A4_ASPECT = 210f / 297f
```

`core:ui`, package `app.openscanner.core.ui`:

```kotlin
fun OsCollapsedTitleBar(title, collapse: () -> Float, glassState, modifier = Modifier, subtitle: String? = null,
                        solid: Boolean = true, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null)
fun OsScreen(..., padNavigationBar = true, onBack: (() -> Unit)? = null, content)   // onBack = back arrow on the start side
fun OsBackButton(onClick: () -> Unit, modifier = Modifier)
sealed interface WorkbenchJob { Ready; Working(title, fraction, count?, secondsLeft?, onStop?);
    Done(title, whereItWent, nextStep?, onNextStep?, onUndo?); Failed(reason, onTryAgain, details?, originalUnchanged = true) }
enum class WorkbenchSheetValue { PEEK, OPTIONS, ADVANCED }
class WorkbenchSheetState(initial = OPTIONS) { var value; showOptions(); showAdvanced(); peek(); handleBack(): Boolean }
fun rememberWorkbenchSheetState(initial = OPTIONS): WorkbenchSheetState
fun OsWorkbench(title, onBack, primaryLabel, onPrimary, page: @Composable BoxScope.() -> Unit, options: @Composable ColumnScope.() -> Unit,
                modifier = Modifier, meta: String? = null, job: WorkbenchJob = Ready, sheetState = rememberWorkbenchSheetState(),
                sheetHeading: String? = null, sheetHeadingMeta: String? = null, primaryIcon: ImageVector? = null,
                primaryEnabled = true, advancedInside: List<String> = emptyList(), advanced: (@Composable ColumnScope.() -> Unit)? = null,
                belowPage: (@Composable () -> Unit)? = null, actions: (@Composable RowScope.() -> Unit)? = null,
                pageAspect: Float = A4_ASPECT, pageDescription: String? = null)
fun OsWorkbenchListFrame(title, onBack, modifier = Modifier, meta: String? = null, job = Ready, primaryLabel: String? = null,
                         onPrimary: (() -> Unit)? = null, primaryIcon = null, primaryEnabled = true, actions = null,
                         content: @Composable (Modifier) -> Unit)
fun OsWorkbenchHeader(title, onBack, modifier = Modifier, meta: String? = null, actions: (@Composable RowScope.() -> Unit)? = null)
fun OsBeforeAfter(before: @Composable () -> Unit, after: @Composable () -> Unit, split: Float, onSplitChange: (Float) -> Unit,
                  modifier = Modifier, beforeFigure: String? = null, afterFigure: String? = null)   // also a Painter overload
fun rememberSplit(initial: Float = 0.5f): SplitHolder   // data class SplitHolder(value: Float, onChange: (Float) -> Unit)
fun OsPagePager(page: Int, pageCount: Int, onPageChange: (Int) -> Unit, modifier = Modifier)   // 1-based
sealed interface AdvancedSummary { Empty; Names(names); NamesAndMore(first, second, more); companion fun of(names, locale) }
fun advancedSummaryText(names: List<String>): String?
fun AdvancedRow(inside: List<String>, onClick: () -> Unit, modifier = Modifier, title: String = "Advanced")
fun advancedLabel(name: String, term: String?): String   // "Sharpness (300 DPI)"
fun AdvancedOptionRow(name: String, modifier = Modifier, term: String? = null, description: String? = null,
                      onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null)
fun AdvancedScreen(onBack: () -> Unit, modifier = Modifier, title: String = "Advanced", intro: String? = null,
                   onBackToUsual: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit)
```

### Design decisions

- **Solid bar.** The blur still runs, clipped to the bar (so the glass's floating shadow does not fall across the rows), then
  the screen's paper at 88 % over it and a hairline under it. "Paper" is the `background` token, the colour `PaperSurface`
  paints, not the `paper` token: the bar and the dock fade must meet the screen's real surface. The bar's row is a minimum
  52 dp rather than a fixed height, so a title with a subtitle survives 200 % text. Its title is not a heading (the big title
  is), so TalkBack does not hear the screen's name twice. `solid = false` keeps the clear bar.
- **Quiet chips.** Selected = the segmented control's lifted paper pill (paper, 1 dp shadow) with an `inkFaint` rim and ink
  text. `ChipTone` stays for source compatibility and no longer changes the look. The touch target is 48 dp and the pill is
  drawn at 40 dp inside it, so every chip row grows by 8–12 dp; no caller sets a fixed height (checked).
- **Modal surfaces live in their own window.** `ModalBottomSheet` and `DropdownMenu` are separate windows, so there is
  nothing behind them to blur. The sheet and the menu draw the frosted glass tier over paper (tint, grain, rim, tilt light);
  their look does not change with the glass tier. The workbench's options sheet is in the screen's window and uses the real
  tier. `OsBottomSheet` does not expose Material's experimental `SheetState`, so callers never need an opt-in; it always
  opens fully.
- **ConfirmSheet.** The safe button is last and full width, Back/drag/scrim mean it too, and it takes first focus so a hardware
  keyboard's Enter keeps the thing. The sheet does not close itself on confirm: the caller removes it in the same state
  change that starts the delete. Its words sit in `core:designsystem` (`os_core_designsystem_confirm_*`), because the
  component lives there.
- **Menu items close the menu first**, through a composition local, so no caller forgets.
- **Loading.** `DelayedLoadingGate` is pure (the caller passes the time), so the 300/400 ms rule is tested with plain numbers.
  `OsLoadingGate` shows nothing for the first 300 ms, never the empty state. The skeleton shapes clear their own semantics;
  the gate's polite live region says one label.
- **Progress has no indeterminate state.** A job that cannot count yet is Ready or Queued, not Working. Time left rounds to
  5-second steps up to 55 s, then whole minutes rounded up. "About 40 seconds left." and "You can leave this screen." are two
  whole sentences on two lines, never joined in code.
- **Live regions.** Progress and done cards are polite, failures assertive.
- **Workbench.** The desk is the page (`OsPageSheet`, A4 by default, tilted −1.2°, at most 420 dp wide), ringed in saffron
  while working and in red after a failure. The options sheet takes at most 60 % of the height, then scrolls. Three sheet
  states: Peek (heading and primary only), Options, Advanced (in the same sheet, with "Back to the usual choices");
  `WorkbenchSheetState.handleBack()` lets a screen's back handler close Advanced first (`core:ui` has no activity-compose,
  so the workbench does not install a back handler itself). Working replaces the options and the primary with the progress
  card; Done shows the done card; Failed shows the failure card and "The original is unchanged." with the options still
  there to change.
- **Before/after.** `before` is on the start side of the split (the right in RTL). The split is a TalkBack slider in tenths.
- **Advanced subtitle.** One to three names are all listed; four or more list two and "N more" (a plural). Names are given
  as they read mid-sentence and the first is capitalised in the person's locale. The bracketed term is styled from the end of
  the plain name, so a translation may move the brackets.

### Gallery

"Preview as" at the top of the gallery switches theme (App, Light, Dark), glass tier (App, Full, Reduced, Frosted), right to
left and double-size text for everything below, without touching the app's settings. New sections: Title bars and chips (solid
and clear bars over rows, chips, the dock fade), Menus and sheets (a live menu, a sheet, the Delete forever confirm, the
danger button), States (skeletons, a replayable 1.5 s load through the gate, progress, done, both failures), Workbench
(Compress with the split, pager and Advanced; the list frame working), Advanced (the row and an option with its term).
The gallery's strings are app strings (see the wiring in the report).

### Try it

Open the design gallery (`DesignGalleryRoute`; nothing in the app navigates to it in this build, so it is reached through a
debug push of the route or seen in `DesignGalleryScreenshotTest`'s images). Tap Dark, then Frosted, then Right to left: every section redraws. In
Menus and sheets tap the menu button (four items, Trash with 3, Delete folder in red), "Open a sheet", "Open a confirm"
("Delete Tenancy letter forever?", Back keeps it). In States tap Replay: nothing for 300 ms, a skeleton row, then the row.
In Workbench drag the split, tap the pager, the chevron (peek) and Advanced.

### Not delivered

- No feature screen is migrated (later phases do it). The shell does not place `DockFade` yet (R.4).
- The workbench renders no previews of its own: each tool feeds its render (R.14).
- No new Roborazzi test (the module siblings have none); the existing `DesignGalleryScreenshotTest` goldens change and need
  re-recording by the orchestrator, as do any camera/money goldens that draw a chip.

## Behaviour parts (R1b)

The undo window, the held delete, and the one model of background work. No screen uses them yet; R.2 onwards does.

### Files

- `core/designsystem/.../component/Snackbar.kt` (changed): `UndoHost` 8 s window with the countdown ring.
- `core/designsystem/src/test/.../component/UndoHostTest.kt` (extended).
- `core/data/.../undo/PendingDeletes.kt`, `core/data/.../undo/PendingDeleteFile.kt` (new).
- `core/data/src/test/.../undo/PendingDeletesTest.kt` (new).
- `core/ui/.../UndoLocal.kt` (changed): `PendingDeleteOffer`, `rememberPendingDelete()`.
- `core/ui/src/test/.../PendingDeleteOfferTest.kt` (new, Robolectric).
- `core/domain/.../work/WorkLedger.kt`, `WorkTags.kt`, `WorkManagerWorkReporter.kt` (new). `WorkerRegistry.kt` unchanged.
- `core/domain/src/test/.../work/WorkLedgerTest.kt`, `WorkTagsTest.kt` (new).

No new strings: the ring is decorative for TalkBack and its number is a formatted integer.

### Design decisions

- **One timer for the window.** An undo offer asks Material for `Indefinite` and carries `countdownMillis`; `OsSnackbarHost`
  closes it when the window ends. The timer starts when the offer reaches the screen, so an offer queued behind another still
  gets its whole 8 s. Material's own timing still applies to every snackbar without Undo.
- **Accessibility timeout.** `rememberUndoHost` passes the platform's recommended timeout ("time to take action"), so the
  window stretches for someone who asked for longer, and never shrinks below 8 s.
- **Reduce motion.** The ring stays full and only its number steps down once a second. Animated, the number follows the ring.
- **Exactly one outcome.** `offerUndo` runs either `onUndo` (button or Ctrl+Z) or `onClosed` (timeout, swipe, or the screen's
  scope cancelled), once. `onClosed` runs from the job's completion, so even an offer whose scope died before it showed is
  closed. Ctrl+Z claims the offer before dismissing the snackbar, so the dismissal is never read as "closed".
- **Where the held delete lives: `core:data`, package `app.openscanner.core.data.undo`.** It needs the settings store
  (`core:datastore`, which `core:domain` cannot see) and the committers; one module holding both keeps it one class. The
  file is `settings/pending_deletes.json` through `SettingsStoreFactory` (D2: preferences, not schema). The committer
  interface sits beside it rather than in `core:domain`; features that need it already depend on `core:data`.
- **Keys are (kind, id).** `cancel` and `commit` take the kind as well as the id, because two kinds can share an id ("1").
- **Settle completes.** A process death in the window completes the delete on the next start: the person asked for it and
  did not take it back, the thing was already hidden, and this matches Trash, where a death in the window leaves the thing
  deleted. Two cases keep the thing instead: a kind no committer handles (dropped, it shows again) and a committer that fails
  three starts in a row (given up on). Entries this process scheduled are never settled; their windows are still open.
- **Idempotence.** Every call is serialised; `commit` of an entry that is gone returns false and calls nothing. The committer
  and the entry's removal run as one non-cancellable step, so a screen leaving mid-delete cannot split them; a death between
  the two runs the committer again on the next start, which is why a committer must be idempotent.
- **No backstop timer.** `onClosed` always fires while the process lives (see above), and `settle` covers a death, so the
  store does not run a timer of its own that could commit while a stretched accessibility window still offers Undo.
- **WorkLedger model in `core:domain`, WorkManager adapter beside it.** `core:domain` already has `work-runtime`, so the
  adapter (`WorkManagerWorkReporter`) is in the same package. The model names no WorkManager type; the mapping goes through
  `WorkSnapshot`, so it is host-tested without WorkManager.
- **Tag convention.** `os.work.<kind>` (required), `os.doc.<id>`, `os.periodic` on periodic requests; progress `os.done`,
  `os.total`, `os.title`; failure output `os.reason` (a `FailReason` key) and `os.detail`. Built by `WorkTags.tags/progress/
  failure`. Waiting is read from constraints: enqueued behind an unmetered network is "Waiting for Wi-Fi", behind a charger
  "Waiting to charge", enqueued after a failed attempt "will try again". A periodic job shows only while running or failed.
  Cancelled jobs are not shown.
- **One source per job.** Non-WorkManager work (the send queue's rows, the Wi-Fi transfer) reports through its own
  `WorkReporter`; its workers then carry no `os.work.*` tag, or the job would be listed twice.
- **Actions are intents.** Stop is WorkManager's (cancel by id). Send now and Try again go to the kind's `WorkActionHandler`;
  a kind without one offers Stop alone. `WorkLedger.perform` refuses an action the item does not currently offer.

### Workers to tag (later phases; not wired here)

| Worker | Tags | Progress / output |
|---|---|---|
| `OcrBackfillWorker` | `READING_TEXT` | write `os.done`/`os.total` with its `done`/`total` |
| `PipelineWorker` | `PREPARING_PAGES`, `os.doc.<id>` | none; failure `os.reason` (`not_found` when the document is gone) |
| `PackDownloadWorker` | `LANGUAGE_PACK` | percent as `os.done`/`os.total`=100, `os.title` = pack name |
| `ImportWorker` | `IMPORT` | `os.done`/`os.total` beside its `done`/`total` |
| `RecipeBatchWorker` | `RECIPE` | documents done of total |
| `RuleScheduleWorker` | `RULES`, `os.periodic` | none |
| `BackupWorker` | `BACKUP`, `os.periodic` | percent; failure `os.reason` (`no_space`, `no_connection`) |
| `MigrationImportWorker` | `IMPORT` | `os.done`/`os.total` |
| `LibraryExportWorker` | `EXPORT` | `os.done`/`os.total` |
| `UploadWorker` | none: `SendQueue` reports its rows through a `WorkReporter` (`source = "send"`) | |
| Trash purge, version sweep, search reindex, due reminders | none: maintenance, not the person's work | |

`setProgress` replaces the whole progress data, so a worker writes its old keys and the `os.*` keys in one `Data`. Make smaller
runs in the view model today, not in a worker; R.14 gives it a worker (or a reporter) with `MAKING_SMALLER`.

### Not delivered

- No feature uses the held delete or the ledger yet (R.2 deletes, R.4 the chip and sheet).
- The `SendQueue` and transfer reporters are later phases' work, as the brief says.
- The WorkManager adapter's query is not host-tested (it needs a WorkManager instance); its mapping is.
