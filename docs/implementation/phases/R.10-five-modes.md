# Phases R.10 Five modes and R.12 Onboarding is the first scan

Roadmap: [ROADMAP §10a, rows R.10 and R.12](../../ROADMAP.md#10a-milestone-r-one-app). Picks C1 (camera) and O2
(onboarding). Plan: [MR-one-app.md](../MR-one-app.md) (D5, D6, D11), `plan/05-capture.md` C1, `plan/07-identity.md` O2.
Built on R.2 (Discard to Trash with Undo, the close-with-pages ask, kept as they were).

## R.10 Five modes (C1)

### What was built

- **Top bar.** Close, the auto-capture pill, Camera settings (the adjust icon, `OsIcons.Sliders`, replacing "More camera
  controls"), and the torch. All 48 dp (was 44).
- **Carousel.** Receipt, ID card, Document (centred, the default), Book, QR and barcode, then a sixth stop, More modes. The
  five come from `CameraModeSettings.pinnedModes`. When the mode in use is not on the carousel (chosen from More modes), the
  sixth stop reads that mode's name and is selected, so the mode in use is never hidden.
- **More modes sheet** (`MoreModesSheet.kt`, `OsBottomSheet`). Every mode not on the carousel, in four groups (Paper, Cards and
  IDs, Text and codes, Special), each tile with a short line. A tap chooses the mode. A hold (and a TalkBack custom action)
  puts the mode on the carousel in place of the least used one. The hint "Hold a mode to put it on the carousel" shows until
  the first pin.
- **Camera settings sheet** (`CameraSettingsSheet.kt`, `OsBottomSheet`). Three sections. Taking pages: Continuous, Hands-free
  (book modes only), Shutter sound. Stacks of paper: Two sides as one choice of three (One side / Turn the stack / Sheet by
  sheet, merging the Two sides and Backs chips), and Several documents. Framing: Grid, Level, Lens. Then Discard N pages
  (R.2's behaviour: to Trash, Undo). `SecondaryControls` is gone.
- **Viewfinder notes.** "pp. 12–13" (book modes) and "Now the backs" (fronts taken) sit above the shutter, on the viewfinder.
  The page counter is no longer in a chip row.
- **Tray, shutter, Done.** Done is 48 dp. The orb shutter, the light-trace edge, the page lift, the guidance words and
  auto-capture are unchanged.
- **Names.** "QR and barcode" everywhere. "Book, right to left", "Long page", "Photo print", "Several documents".

### Design decisions

- **Carousel as a list in the datastore.** `core:datastore` `camera/CameraModeSettings.kt` (store `camera_modes`): the pinned
  mode ids in order, use counts per mode, and the one-time hint flag. `pinned(modeId)` replaces the least used mode on the
  carousel. The centred Document mode never leaves. Between equally used modes the one further along is replaced, so the
  order the person sees changes least. Use counts only rank the carousel; nothing shows them.
- **Grouping is a pure object** (`CameraModeGroups`). Document, Book and Receipt are Paper, ID card is Cards and IDs, Barcode
  is Text and codes, and an unknown mode is Special, so no registered mode is ever unreachable.
- **Two sides as one choice** (`CameraAction.SetTwoSides`, `TwoSides`). It maps onto the existing duplex phase and back order,
  so no capture behaviour changed. The choice is locked while the backs are being taken.
- **Sheets, not chips.** Settings and More modes are `OsBottomSheet`s, so the viewfinder stays clear and every control is 48 dp.

## R.12 Onboarding is the first scan (O2)

### What was built

- **First launch opens the camera in first-run mode.** The route is the existing `OnboardingRoute`, whose entry now lives in
  `CameraEntries` (the camera owns the screen). `MainActivity` is unchanged: it still pushes `OnboardingRoute` on a first start.
- **The intro** (`FirstRunIntro.kt`). An empty page outline, "Hold your phone over a page", one line on why the camera is
  needed, "Turn on the camera" (the system prompt, the only prompt the first run shows) and "Look around first" (opens the
  Library). Nothing is asked before the button is tapped.
- **The live first scan.** Document mode, the light-trace edge and auto-capture, a "Stays on this phone" chip in place of the
  auto-capture pill, and no modes or settings sheet. Close and the torch remain.
- **A refused camera leads to the Library**, whose empty state explains how to turn the camera on (R5's work). Looking
  around also leads there.
- **The privacy promise waits for the first save.** Finishing a first-run session sets `FirstSaveSettings.promiseDue`
  (`core:datastore`, store `first_save`). The Review reads it on save (see wiring) and shows `FirstSaveNote`.
- **The first-run flag** (`OnboardingSettings.done`) is written when the first run opens, so the screens show once.
- **The slides are gone.** `feature/onboarding/impl` has no source left (its screens, view model, entries, strings and
  screenshot tests were removed).
- **The first-run state machine** is pure: `feature/onboarding/api` `FirstRunFlow` (INTRO, ASKING, LIVE, LIBRARY) with
  `Opened`, `TurnOn`, `Answered`, `LookAround` events.

### Design decisions

- **The first run reuses the camera's chrome**, behind a `firstRun` flag, rather than a second camera. One pipeline, one set of
  permissions and detectors.
- **The promise is a preference, not a call from the camera into the Review.** The camera cannot reach the editor's code, so it
  writes `promiseDue` and the Review shows the note once and clears it.
- **Done is set when the first run opens**, not when it ends, so an app killed during the first run does not show the intro
  again. Everyone who reaches the camera has been through the first run.

## Try it (emulator)

1. Clear the app's data, open the app. The camera frame shows an empty page outline and "Hold your phone over a page".
   "Look around first" is top right.
2. Tap "Turn on the camera". Allow: the live camera, Document mode, "Stays on this phone" at the top, no mode row.
3. Take a page, tap Done. The Review opens. Save: the one-time note "Saved on this phone. No account, nothing uploaded."
4. Deny instead (clear data first): the Library opens.
5. Open the camera again. The carousel reads Receipt, ID card, Document, Book, QR and barcode, More modes. Tap More modes:
   ten modes in four groups. Hold Table to put it on the carousel; the least used mode (not Document) leaves.
6. Open the settings button (adjust icon, top right): Taking pages, Stacks of paper, Framing, and Discard N pages after a page.

## Not delivered

- **The first-save note is not shown yet.** `FirstSaveNote` exists in `core:designsystem`, and `FirstSaveSettings.promiseDue` is
  set. The Review (`feature/editor`, R.11) must read the flag and show the note. Until it does, the promise never appears.
- **`feature/onboarding/impl` is an empty module** with no sources. Its entry in `settings.gradle.kts` and the app is left for
  the orchestrator to remove or keep.
- **The camera's screenshot goldens** change (the chrome moved). The orchestrator re-records them.
- **Long-press pin is not discoverable beyond the one-time hint.** It is also a TalkBack custom action.
- **Mode icons** are not drawn in More modes; the board's glyphs were left out to keep the sheet to text.

## Wiring for the orchestrator

- **Review (R.11, `feature/editor`).** On save, read `FirstSaveSettings` (`core.datastore.onboarding`, store
  `FirstSaveSettings.STORE`). If `promiseDue`, show `FirstSaveNote(message, keepLabel, scanAnotherLabel, onKeep, onScanAnother)`
  from `core.designsystem.component`. The strings are the Review's: "Saved on this phone. No account, nothing uploaded. It
  leaves only when you share it.", "Keep it", "Scan another page". Keep it and Scan another page both clear `promiseDue`;
  Scan another page then opens `CameraRoute()`.
- **`app/src/androidTest/kotlin/app/openscanner/app/FirstRunTest.kt`** imports `app.openscanner.feature.onboarding.impl.R` and
  reads the removed slide strings (`os_feature_onboarding_impl_privacy_title`, `_camera_title`, `_camera_on`, `_scan_title`,
  `_next`, `_scan_now`, `_skip`). It must be rewritten for the first-run camera, or it will not compile. `CardTapCountTest`,
  `PageJumpDeviceTest`, `TapCountTest` and `ToolsReachTest` only write `OnboardingSettings(done = true)` and still compile.
- **`settings.gradle.kts` / `app/build.gradle.kts`.** `feature:onboarding:impl` has no sources now. Remove it or keep it. The
  camera impl now depends on `feature:onboarding:api` (added to `feature/camera/impl/build.gradle.kts`).
- **`MainActivity.kt`, `FirstRun.kt`, `LaunchRoutes.kt`.** No change. First launch still pushes `OnboardingRoute`, which is now
  the first-run camera.
- **`core/navigation`.** No change. `OnboardingRoute` stays in `Routes.kt` and its serializer line stays.
- **Konsist `LayeringTest`.** Check that a feature impl may depend on another feature's `:api` (the camera does now).

## Tests

- `core/datastore/src/test/.../camera/CameraModeSettingsTest.kt`: default five, pin replaces the least used, Document never
  leaves, ties, pinning a mode already there, use counts, an empty stored file reads as the defaults, a round trip.
- `feature/onboarding/api/src/test/.../FirstRunFlowTest.kt`: granted, refused, look around, an allowed camera skips the intro,
  an answer that was not asked for changes nothing.
- `feature/camera/impl/src/test/.../CameraModeGroupsTest.kt`: the ten modes in the four groups, a mode moved off the carousel,
  empty groups, an unknown mode under Special.
- `feature/camera/impl/src/test/.../CameraViewModelTest.kt`: the Two sides choice, and the carousel default with the first-run
  flag (the `rig` helper takes `firstRun`).
- Not written: a Robolectric test of the sheets and chrome (the existing screenshot tests are the place; the orchestrator
  re-records them).
