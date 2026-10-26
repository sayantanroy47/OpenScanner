# Phase R.fix1 Two taps, Move to folder, and a search that refreshes after Undo

Roadmap: [ROADMAP §10a, row R.9](../../ROADMAP.md#10a-milestone-r-one-app) ("Two taps from a document to a saved place") and the
R.8 gap ("Move to folder" left out of the document overflow). Plan: [MR-one-app.md](../MR-one-app.md) (D4 Undo, D6 words, the
glossary). Built on R.1 (`UndoHost`, `OsBottomSheet`, `OsListRow`), R.2 (Undo on every delete) and R.9's share sheet.

Three fixes, one package. Nothing was compiled or run: the rules forbid Gradle in this package. The orchestrator's serial build is
the first compile.

## 1. Share: two taps to a saved place

Before: Share (1), pick a saved place (2), adjust step, Share to <place> (3). Now: Share (1), tap a saved place (2). The sheet
closes and the send is queued at once.

Files:
- `feature/sendto/impl/.../SendQueue.kt`: `undoQueued(jobId)`. Cancels a send only while its row is `QUEUED` (no worker has started
  it). Running, waiting to retry, signing in, sent, cancelled and missing rows are left alone and return false.
- `feature/sendto/impl/.../UploadWork.kt`: `UploadConstraints.waits(destinationId, settings)`. True when Wi-Fi only or charging only
  holds a cloud send. A folder on the phone never waits.
- `feature/sendto/impl/.../SendTargets.kt`: `data class QueuedSend(jobId, waits)`. `send(..., onQueued)` reports a send only when this
  call started it (`SendRequest.Queued.started`), so a second tap on a queued place does not offer a second Undo. `undoQueued(jobId)`.
- `feature/sendto/impl/.../SendTargetsRow.kt`: `rememberPlaceSender(documentId, onQueued)` takes the `SavedPlace` and the choice.
  `SavedPlaceRows(places, onSend, onChange)`: the row's tap sends at once with the place's saved format and size; a "Change" text
  button opens the adjust step for that place. The button carries a content description that names the place.
- `feature/sendto/impl/.../ShareSheet.kt`: `sendAtOnce(place)` (a queued place sends with `defaultFor(place)`; an app the file is
  handed to, such as email, takes the file as the place keeps it, through `handOffTo`). The adjust step's primary keeps its
  behaviour and calls the same helpers. When a send is queued the sheet closes (`onDismiss`) and an `UndoHost.offerUndo` snackbar
  shows the words, with an 8 s ring and Undo. Undo calls `undoQueued`; if a worker has started the send, the snackbar says so.
- `feature/sendto/impl/src/main/res/values/strings.xml`: `queued_for` ("Queued for %1$s"), `waits_in_sending_for` ("Waits in Sending
  for %1$s"), `undo`, `undo_started`, `cd_change_place`.

Recent apps, Save to phone and Print keep their behaviour. Nothing else in the sheet changed.

## 2. Document: Move to folder

Files:
- `feature/document/impl/.../DocumentFolders.kt` (new, `@Inject`): wraps the Library's own move. `move(document, folder)` is
  `OrganizeActions.moveDocuments` (the Library selection's function), which returns the `OrganizeUndo` that puts the document back in
  the folder it was in. `observeFolders()` is `FolderRepository.observeAll()`. `createFolder(name)` makes a top-level folder.
- `feature/document/impl/.../DocumentFolderSheet.kt` (new): `FolderRow` and the pure `flattenFolderTree` (each folder under its
  parent, name order, depth; a folder listed once). `MoveToFolderSheet` is an `OsBottomSheet`: Top level (when the document is in a
  folder), the tree without the folder it already sits in, and New folder (name field, "Create and move"). `MoveToFolderHost` wires
  the sheet to the document: a pick or a new folder moves the document, closes the picker, and shows "Moved to <folder>" (or "Moved
  to the top level") with Undo; a failed move says so and the document stays put.
- `feature/document/impl/.../DocumentScreen.kt`: optional `documentFolders` parameter (null leaves the item out), `folderSheetOpen`,
  the overflow item "Move to folder" between Notes and Delete, and the host.
- `feature/document/impl/.../DocumentEntries.kt`: injects `DocumentFolders` and passes it to the screen.
- `feature/document/impl/src/main/res/values/strings.xml`: nine strings and the `folder_documents` plural.

Why a new picker and not the Library's: `FolderPickerSheet` is `internal` to `feature:library:impl`, and a feature may not depend on
another feature's impl. The move and its undo are shared (`core:domain`); the picker is the same shape.

## 3. Search refresh after Undo

Before: Delete removed the hit from the list; Undo called `actions.restore` straight from the screen, so the view model never heard,
and the document only came back on the next keystroke.

Files:
- `feature/search/impl/.../SearchViewModel.kt`: new constructor parameter `onRestore` (the Undo's restore, a function as `onDelete`
  is); new action `SearchAction.Restore(documentId)`. On success the question runs again, so the document is listed where it ranks.
  On failure the list is left as the delete left it and `messageKey` is `error_restore_failed`.
- `feature/search/impl/.../SearchScreen.kt`: the `onUndoDelete` parameter is removed; the snackbar's Undo sends `Restore` to the view
  model. The unused `DocumentId` import is removed (the build treats warnings as errors).
- `feature/search/impl/.../SearchEntries.kt`: `onRestore = { documentId -> actions.restore(documentId) }` in place of the screen
  parameter.

Find shares this screen, so it is fixed too.

## Design decisions

- **Two taps means the place's own choice.** A tap sends with the format and size the place keeps (`defaultFor`), so the adjust
  step is no longer on the way. "Change" is the only path to it, and it saves the person's changes back to the place as before.
- **The sheet closes on a queued send.** The snackbar is the confirmation; the sheet would otherwise sit over it. The close happens in
  the callback, so a notification question first (the one-time permission) keeps the sheet open until it is answered.
- **Undo only cancels a send nothing has started.** Cancelling a running send would race its worker. A late Undo says the send
  will finish; it does not pretend.
- **Move to folder is the Library's move.** The undo is `OrganizeUndo`, the same one a Library selection gets, so the two screens
  cannot disagree about what a move does.
- **Restore goes through the view model.** The list's own state decides what is shown, so the refresh is a search, not a patch.

## Try it (emulator)

1. Settings › Destinations and profiles: keep one saved place (a folder works). Open a scanned document, tap Share. Tap the place's
   row: the sheet closes and the snackbar reads "Queued for <place>" with Undo. Undo within 8 s (before the send starts) cancels it:
   it leaves Sending. "Change" on a row opens the adjust step for that place.
2. Open a document, tap the overflow (⋯). Tap "Move to folder": pick a folder, or "New folder" › name › "Create and move". The
   snackbar reads "Moved to <folder>" with Undo; Undo puts the document back where it was.
3. Search (Find) for a word that matches a document. Delete a result: it leaves the list, with Undo. Tap Undo: the result is listed
   again at once, without typing.

## Tests

- `SendQueueTest` (+3): undo cancels an unstarted send; leaves a running send and returns false; does nothing to a sent or missing one.
- `SendTargetsViewModelTest` (+6): a queued place reports its job once; a second tap on a queued place reports the same job (so Undo
  cancels one send); a cloud place under Wi-Fi only is reported as waiting; the place's choice is kept before its send is built;
  undo cancels while unstarted; undo after the send finished returns false.
- `UploadConstraintsTest` (+3): a folder never waits; a cloud send waits under the default Wi-Fi only setting; charging only.
- `DocumentFoldersTest` (new, 4): a move and its undo over the real `OrganizeActions` (`core:testing` fakes); the top-level move and
  its undo; a missing folder moves nothing; a new folder is made at the top level.
- `FolderTreeTest` (new, 3): order and depth; the empty tree; a folder given twice is listed once.
- `SearchViewModelTest` (+2): undoing a delete lists the document again at once; a failed restore leaves the list as the delete left it.
- `SearchScreenshotTest`, `SmartViewsViewModelTest`: fixtures pass the new `onRestore`.

## Not delivered, and why

- **Compile and host tests**: not run (the rules).
- **Undo on an unconstrained send is often too late.** WorkManager starts an unconstrained folder send within seconds, so Undo
  frequently says "It has started sending, so it will finish." A short hold before the worker starts would fix that; it changes the
  queue's timing and is for the owner to decide.
- **"Waits in Sending for <place>" is shown for every cloud place under the default Wi-Fi only setting**, even on Wi-Fi where the send
  goes at once. The rule is the setting, not the connection. A connectivity check would be more exact.
- **A race in `undoQueued`**: it reads the row and then cancels it. A worker that claims the row between the two wins, and the send
  finishes. The window is small; a conditional update in `UploadQueueRepository` would close it (`core:data`, not owned here).
- **A failed Search restore is silent on screen.** The Search screen does not render `messageKey` (existing behaviour for every
  message key on that screen), so `error_restore_failed` is set but not shown.
- **Goldens**: `ShareScreenshotTest`, `SendingScreenshotTest` and any document screenshot that opens the overflow may change. Not
  re-recorded.

## Wiring for the orchestrator

None. `DocumentFolders` is `@Inject` and its dependencies (`OrganizeActions`, `FolderRepository`) are already in `AppGraph`. No route,
migration, worker or dependency changed.

## Symbols I was unsure of

- `androidx.compose.ui.semantics.contentDescription` as a `SemanticsPropertyReceiver` property, used in `SendTargetsRow.kt`.
- `pluralStringResource(id, count, formatArg)` with three arguments, used in `DocumentFolderSheet.kt`.
- `OsTextButton(modifier = ...)` applying the content description to the button (`SendTargetsRow.kt`).
- `TemporaryFileStoreRule` and `FakeDocumentStore.seed`, used as `OrganizeActionsTest` uses them (`DocumentFoldersTest.kt`).
