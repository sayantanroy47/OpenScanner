# Phase R.9 Where to first: the share sheet opens on "Where to?"

Roadmap: [ROADMAP §10a, row R.9](../../ROADMAP.md#10a-milestone-r-one-app). Pick H2 (plan `04-document.md`, board
`sections/04-document.html` article `data-id="H2"`). Plan: [MR-one-app.md](../MR-one-app.md) (D6 "Save to phone", D8 recent
share targets). Built on R.1 (`WorkLedger`, `OsWorkbenchListFrame`, `OsBackButton`, `AdvancedRow`, `OsBottomSheet`) and R.3
(the W2 Share row: Format, Size, Pages and Searchable text in front; the rest under Advanced).

## Files

Created:
- `core/datastore/.../sendto/RecentShareTarget.kt`: the recent app record and `RecentShareRules` (newest first, one per app,
  cap 4, clear).
- `feature/sendto/api/.../RecentShareControl.kt`: `record(component)` and `clear()`, for the sheet's host and for Settings.
- `feature/sendto/impl/.../RecentShares.kt`: the store behind `RecentShareControl`, over `TypedSettingsStore<SendToSettings>`.
- `feature/sendto/impl/.../ShareChoiceReceiver.kt`: the chooser's report receiver, and `RecentShareHost`.
- `feature/sendto/impl/.../SharePlaces.kt`: `PlaceDefault` and `SharePlaces` (a place's format and size, the Format segments
  per document kind, the Size presets).
- `feature/sendto/impl/.../SendWorkReporter.kt`: the send queue as a `WorkReporter` (`source = "send"`), and the pure `SendWork`
  mapping.
- `feature/sendto/impl/.../ShareSheet.kt`: the sheet (`ShareScreen`), "Where to?", the adjust step, the More formats sheet.
- Tests: `core/datastore/src/test/.../sendto/RecentShareRulesTest.kt`, `feature/sendto/impl/src/test/.../SharePlacesTest.kt`,
  `SendWorkTest.kt`, `RecentSharesTest.kt`; two tests added to `SendQueueTest.kt`.

Changed:
- `core/datastore/.../sendto/SendToSettings.kt`: `recentShareTargets`, `placeFormats`, `placePresets` (all defaulted).
- `feature/sendto/impl/src/main/AndroidManifest.xml`: the `ShareChoiceReceiver` (not exported).
- `feature/sendto/impl/.../ShareScreen.kt`: the old one-page sheet removed; its helpers (format chips, Size, presets, the
  personal-numbers card, the file-name options) kept and made `internal` for `ShareSheet.kt`.
- `ShareViewModel.kt`: `recentApps` in the state, `RecordRecent`.
- `ShareIntents.kt`: `chooserRecording` (replaces `chooser`) and `forComponent`.
- `SendTargets.kt`: `placeDefaults` in the state; `send(..., choice)` saves a place's choice before it queues the send.
- `SendTargetsRow.kt`: rewritten as the "Saved places" rows, `rememberPlaceSender` (the notification question), `SavedPlace`.
- `SendQueue.kt`: a place that is not a profile is built in its own format and preset (`optionsFor`); `sendNow`;
  `UploadScheduler.scheduleNow` (a default method, overridden by `WorkUploadScheduler` with no constraints).
- `UploadWork.kt`: `WorkUploadScheduler.scheduleNow`.
- `SendingScreen.kt`: the list uses `OsWorkbenchListFrame` (X2's list frame, no page canvas).
- `strings.xml`: 20 strings added; "Images" is now "Pictures"; `share_to_app` ("More apps") and `profiles_label` removed.

## What the sheet does

1. **Where to?** Recent apps (up to four, from this app's own shares, tapped to share at once with the current file), then
   "All apps" (the system chooser). Saved places (profiles, then destinations, in the order the destinations give). Save to
   phone and Print in the footer. "Goes as a PDF, 1.8 MB · Change": the artifact's real size, or "Estimating…".
2. **A saved place's adjust step** opens on the place's own format and size. Format segments are the three the document kind is
   shared as (PDF, Pictures, Text; table: Spreadsheet, CSV, PDF; evidence: Evidence, PDF, Pictures). Size segments are Original,
   Fits email, Smallest. Then the size estimate, the Pages row and Searchable text (system shares only), the personal-numbers
   line, "More formats and options", and the saffron "Share to Accountant".
3. **Change** opens the same adjust step for the system share, whose primary reads "Share PDF" (or pictures, text, or the
   format's name) and opens the chooser.
4. **Saved places go through `SendQueue`** and wait in Sending when offline or on Wi-Fi only. The primary saves the format and
   size onto the place (a profile's own columns; a destination's `placeFormats`/`placePresets`) and then queues the send.
5. **Email** is a saved place that is handed to the mail app. It is built as a PDF that fits email for this share only.

## Decisions

- **Two taps.** The plan's adjust step is kept: picking a place opens it, and its saffron primary sends. So a document reaches
  a saved place in two taps (Share, then the place) and the send is a third. A one-tap send is a separate call for the owner.
- **A place's format and size are kept on the place.** Changing them in the adjust step changes the place's default. Sends
  through the queue use the place's saved choice, so the queue and the sheet agree (`SendQueue.optionsFor`).
- **Queued places show only what the queue can do.** The queue sends the whole document in the place's format and preset, so
  Pages, Searchable text and the personal-numbers mask are not offered for a saved place. A place with personal numbers found
  gets one line saying so; the mask is available through the system share ("Share PDF").
- **Recent apps are recorded from the chooser's own answer** (`EXTRA_CHOSEN_COMPONENT` through a mutable `PendingIntent` to a
  non-exported receiver), and from the Recent tiles. Nothing is read from the system's ranking. Labels and icons are read at
  display time, so a renamed or removed app is not listed under its old name; an app that cannot be started gets the "no apps"
  message and is not recorded again.
- **Sending is the one noun.** The queue's rows are a `WorkReporter` (`source = "send"`): Stop, Send now (a waiting send, with no
  Wi-Fi or charging constraint) and Try again. A send is listed once; its workers carry no `os.work.*` tag.
- **Size segments map to the presets' caps**, so a place keeps only what the queue can rebuild (`SharePlaces.presetFor`). A
  custom ceiling (Under 500 KB, Under 200 KB) stays under More formats and options, for a share that is not sent to a place.

## Try it (emulator)

1. Share a scanned document (Document screen › Share). The sheet opens on "Where to?" with Recent (empty on a fresh install), "All
   apps", the saved places (Settings › Destinations and profiles, if set), Save to phone and Print.
2. Tap "All apps", pick an app, then open Share again: the app is listed under Recent, and one tap shares to it.
3. Tap a saved place: the adjust step shows its format and size. Tap "Share to <place>". With no network the row waits in
   Sending (Settings › Sending) with Send now and Stop.
4. Tap "Change" on the "Goes as" line: the adjust step for the system share; "Share PDF" opens the chooser.

## Not delivered

- The masked-copy preview page with bars (H1's step). The offer, the ticked list and "Share a masked copy" / "Share as it is"
  are the existing card; the preview is a later pass.
- Pages and Searchable text for saved places (the queue has no page range or text-layer option per send).
- A one-tap send to a place from the first screen (see Decisions).
- The Settings row that calls `RecentShareControl.clear()`: R.13 places it in Settings › Sending and backup.

## Wiring for the orchestrator

Not in files this package owns:

1. `app/src/main/kotlin/app/openscanner/app/AppGraph.kt`: add an accessor to the graph interface, next to `sendToSettingsAccessor`:
   ```kotlin
   /** The recent share targets, for the share chooser's receiver and Settings (R.9, D8). */
   val recentShares: RecentShareControl
   ```
   and `import app.openscanner.feature.sendto.api.RecentShareControl`. (`RecentShares` is `@ContributesBinding` and
   `@SingleIn(AppScope::class)`; `SendWorkReporter` is `@ContributesIntoSet(binding<WorkReporter>())`, so `workReporters` and
   the ledger pick it up with no other change.)
2. `app/src/main/kotlin/app/openscanner/app/OpenScannerApplication.kt`: implement the receiver's host:
   ```kotlin
   class OpenScannerApplication : Application(), Configuration.Provider, AutomationHost, LibraryProviderHost, RecentShareHost {
       ...
       /** The share chooser's report reaches the recent-app history through this (R.9, D8). */
       override val recentShares: RecentShareControl get() = graph.recentShares
   ```
   with `import app.openscanner.feature.sendto.api.RecentShareControl` and `import app.openscanner.feature.sendto.impl.RecentShareHost`.
3. R.13 (Settings): one row whose action is `RecentShareControl.clear()`, in Sending and backup.
4. Roborazzi: `ShareScreenshotTest` and `SendingScreenshotTest` goldens change; re-record them.

No route, no migration, no worker registration, no new dependency.

## Tests

- `RecentShareRulesTest` (core/datastore): order, dedupe, cap of four, shown order, clear, two activities of one package.
- `RecentSharesTest` (Robolectric): a pick is recorded, the newest is first and listed once, four kept, clear.
- `SharePlacesTest`: Format segments per document kind, Size presets and their caps, a profile's and a destination's default,
  an unset destination.
- `SendWorkTest`: queue states to ledger states, actions per state, wait and failure reasons, progress, the file name without
  its extension.
- `SendQueueTest` (added): a place is built in its saved format; a saved size preset; send now starts a waiting send without
  constraints and refuses a sent one.

Not compiled or run: the rules forbid Gradle in this package. The orchestrator's serial build is the first compile.

## Symbols I was unsure of

- `androidx.core.content.IntentCompat.getParcelableExtra(Intent, String, Class)` (used by `ShareChoiceReceiver`); present in
  `androidx.core` 1.11+.
- Whether `PackageManager.getActivityInfo` on a recorded component from another app succeeds on API 30+ without a `<queries>`
  entry: the sheet's `<queries>` covers `SEND` with `*/*`, which is how the chooser picked it, so it should.
- `Modifier.clickable(role = Role.Button, onClick = ...)` and `RoundedCornerShape(percent = 50)` in the tile (both standard).
