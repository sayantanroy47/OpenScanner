# Fix R.fixA1: the Review stops answering in Adjust, and three small Review defects

Milestone R, after R.11 ([the darkroom](R.11-darkroom.md)). Owner: `feature/editor/**` only. No build was run (the
orchestrator builds); the evidence below is from the running emulator (`emulator-5554`, 2 cores, 2 GB) and its bugreport.

## The ANR: "OpenScanner isn't responding" after a switch in Adjust

### Evidence

- **Reproduced.** Library > document "I" (2 pages) > Edit > Review > Adjust > Paper; three switches tapped (White balance,
  Remove shadow, Whiten paper) a fraction of a second apart. `top` then showed the app at 137 % CPU with 857 MB resident on a
  2 GB, **2-core** emulator, the system at 90-110 % `sys` (memory pressure), and RES rising to 912 MB.
- **Per thread** (`top -H`): three `DefaultDispatcher` workers at 30-44 % each, the RenderThread at 15 %, the **main thread at
  7-15 %**. The main thread was not busy; it was starved.
- **The ANR traces** (`adb bugreport`, `FS/data/anr/trace_30`, app pid 20409, 19:22:00): four `DefaultDispatcher` workers in
  `state=R`, each inside `NativeFilters.nativeApply` (`unsharp` x3, `whiteBalance` x1) under
  `AndroidImageOps.applyFilter` < `FilterStep.process` (a full-size render). The main thread was runnable in Compose's snapshot
  code (`schedstat` 9.8 s run, **16.6 s waiting for a CPU**). The 19:17 trace (`anr_2026-10-20-19-17-04-237`) shows the main
  thread idle in `nativePollOnce`, again waiting rather than working; at the same time system_server's watchdog fired on
  `InputManagerService` (`anr_2026-10-20-19-17-08-932`, "Blocked in monitor ... for 18s"): the whole device was saturated.

### Cause

Every change on the Review asked for a **full-size render and never cancelled the one before**:

- `ReviewAction.Render` (the screen sends it 400 ms after a switch or slider settles), `SetOp`, `SetOpParameters`, `SetPaper`,
  `RotateClockwise`, `SelectPage` and the reloads each did `viewModelScope.launch { ... applyPage(page, render = true) }`.
- `applyPage` ran `renderer.render(page)` (the whole pipeline, native, on the IO pool, which allows 64 threads) and then
  `swatchMaker.make(...)`, with no job kept and no lock.

So three switches tapped quickly were three (with the live preview, four) full-megapixel native filter passes side by side,
each with its own decoded bitmaps. On two cores they took all the CPU and most of the memory; input dispatch waited past 5 s on
every touch, and because each tap queued another render, the ANR recurred on each input. Tapping the Clean-up tab "caused" it
only because the renders from the switches were still running. Nothing in composition did the work: `ResultImage`,
`PageThumbnail` (Coil, off the main thread) and the stack pager (thumbnails for every page but the one in front) were not the
cause.

### Fix (`ReviewViewModel`)

- One render at a time, newest wins: `applyPage` now calls `renderCurrent(page)`, which cancels `renderJob`, launches the new
  render as the new `renderJob` and waits for it. The render body runs under `renderLock` (a `Mutex`), so a cancelled render's
  current native pass (which cannot be interrupted) finishes before the next one starts, and the cancelled render stops at its
  next step (each step's `withContext` checks for cancellation). A superseded render never lands on screen, and a render whose
  page is no longer in front only clears the progress bar.
- The grade watch and the swatches run inside the same job, so they are cancelled with it and never run beside a render.
- `renderJob`, `renderLock` and `qualityJob` are declared above `init`: `init` starts the first render at once, and a property
  declared below it is still unset then (and its initialiser would later overwrite the job the first render stored, which was
  a latent bug for `qualityJob`).
- Kept as they were: the 400 ms settle in the screen (the debounce), and the live preview at 900 px from a cached small base
  (`FilterSwatches.preview`), which is single-flight and conflated.

## Small defects

- **First-save note.** `ReviewScreen` now watches `FirstSaveSettings` from the moment it opens and, on Save, decides with
  `watched || store.get()`: the note shows whenever `promiseDue` is set, whether it was set before or while the Review was open.
  The read runs after the commit (inside `commitAndExit`'s callback) and the screen leaves only after it, so neither the save
  nor the exit can overtake it. **The real cause is on the camera side:** on the emulator `onboarding.json` says
  `done: true` but `settings/first_save.json` does not exist, so the promise was never written. The installed build (18:12) set
  it only when a first-run session finished; a session that was discarded, undone and continued never finished. See "Camera".
- **Filter chips.** Five chips with "Auto (Colour)" are about 440 dp wide at the default font, so they cannot fit 360 dp. The
  row still scrolls (with its 16 dp padding inside the scroll, so B&W comes clear of the edge), and now fades the edge that has
  more behind it (`chipEdgeFade`, a `DstIn` mask over an offscreen layer, no colour of its own, mirrored for right-to-left).
  A cut chip now reads as "more this way".
- **Light sliders.** The value label is `sliderValueLabel(value, bipolar)`: the neutral value reads "0" on all three sliders,
  in the centre on Brightness and Contrast (two-way) and at the start on Detail (one-way); a two-way slider shows its sign
  ("+0.3", "-0.3"), a one-way slider its amount ("0.3"); a value that rounds to nothing never reads "+0.0" or "-0.0".

## Camera (for the camera fixer; not changed here)

`CameraEntries` (working tree) now writes the promise from `onFirstRunStarted`, at the first open, which is the right moment.
Two things keep it from being lost:

1. Write `promiseDue = true` **before** `onboarding.done = true`, not after: `onFirstRunStarted` runs in the camera's
   `LaunchedEffect(Unit)`, and anything that leaves the first run quickly ("Look around first", a refused camera, Back) cancels
   that effect, possibly between the two writes.
2. Better still, make the two writes one step that outlives the screen (an application-scoped coroutine or
   `withContext(NonCancellable)`), so leaving the camera at any moment cannot drop the promise.

## Try it

1. Library > a 2-page document > Edit. Adjust > Paper; tap White balance, Remove shadow, Whiten paper quickly, then the
   Clean-up tab, then Back. Expected: no "isn't responding"; `adb shell top -H -p $(pidof app.openscanner.debug)` shows at most
   one `DefaultDispatcher` worker busy with a render; the page develops with the last look.
2. Adjust > Light: Brightness, Contrast and Detail each read "0" at rest.
3. The chips under the page: the right edge fades; scroll, and B&W sits clear of the edge with the left edge fading.
4. With `promiseDue` set (a first run on a clean install), Done > Save N pages: the note "Saved on this phone..." shows; Keep it
   leaves to the document and does not show it again.

## Tests

- `ReviewViewModelTest.a_new_render_supersedes_the_one_running_and_two_never_run_at_once`: a pipeline pass that, like the
  native one, runs to its end once started; two looks rendered back to back never run at once, and the second look is the one
  rendered and stored. (`viewModel(...)` takes an optional renderer for it.)
- `SliderValueLabelTest`: "0" at the neutral value on two-way and one-way sliders; no "+0.0"/"-0.0"; sign on two-way only.

## Not delivered

- The camera's side of the promise (above); the camera is another fixer's.
- The header's Share (on a page, not the summary) still saves and shares without the note; the promise stays due and shows on
  the next Save.
- Not verified on the device after the change (no build in this step). Roborazzi goldens for the Review are stale (known).
