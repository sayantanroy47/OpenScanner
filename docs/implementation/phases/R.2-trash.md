# Phase R.2 Nothing lost by accident: one rule for deleting, one Trash for everything

Roadmap: [ROADMAP §10a, row R.2](../../ROADMAP.md#10a-milestone-r-one-app). Picks Y1 + Y2. Plan:
[MR-one-app.md](../MR-one-app.md) (D3, D4, D5, the glossary). Built on the R.1 parts
([R.1-foundations.md](R.1-foundations.md)): `ConfirmSheet`, `ConfirmDeleteForeverSheet`, `OsBottomSheet`, the 8 s
`UndoHost`, `rememberPendingDelete` with `PendingDeletes`, `OsWorkbenchListFrame`, the states kit.

## The rule

Anything that can come back goes **at once**, to Trash (or, with no Trash home, to a held delete), and the snackbar holds
**Undo for 8 seconds** with the ring. Undo puts it back from Trash, so a process death in the window leaves it in Trash,
never half-deleted. Only **Delete forever** and **Empty Trash** confirm things that can come back. The privacy activity log,
a crash report, a backup restore, deleting a version, deleting a folder and discarding unsaved edits are outside Trash and
confirm with a `ConfirmSheet` that names the thing. Nothing is neither.

## The 22 actions

| # | Action | Where | Before | Now | Test |
|---|---|---|---|---|---|
| 1 | Delete a document | Library, Document, Search | Undo; a dialog in Search | To Trash at once + Undo everywhere; Search's dialog is gone | `LibraryViewModelTest.choosing_again_…_one_undo` (existing), `TrashRepositoryTest` (merge) |
| 2 | Delete a page | Document selection, camera tray (Review) | Document: Undo held in memory; tray: files deleted at once | Each page a Trash row ("Invoice March, page 3"), files kept; Undo = Put back in place | `DocumentPageTrashTest`, `CameraViewModelTest.a_page_deleted_from_the_tray_…`, `TrashRepositoryTest` (pages) |
| 3 | Delete an entry | Ledger, Warranties, Recipes, Notes | Undo | Recipes: to Trash + Undo. Ledger, Warranties, Notes keep their Undo (see decisions) | `RecipesViewModelTest.a_deleted_recipe_…` |
| 4 | Delete forever | Trash | Nothing | `ConfirmDeleteForeverSheet` naming the thing and its pages | `TrashViewModelTest.delete forever asks first…` |
| 5 | Discard | Camera | Whole session purged, camera stayed open | Session to Trash at once, camera closes, Undo on the screen behind; closing with unsaved pages asks "Save 4 pages" / "Discard 4 pages" / Keep scanning | `CameraViewModelTest.discard_sends_a_new_scan_…`, `…discarding_pages_added_to_a_document_…` |
| 6 | Discard the unfinished scan | Library, Continue card | Purged | To Trash (a draft in Trash) + Undo; Put back makes it the Continue card again | `LibraryViewModelTest.discarding_the_unfinished_scan_…`, `TrashRepositoryTest.a discarded scan is not offered…` |
| 7 | Delete a rule | Rules (list and editor) | Gone at once | To Trash + Undo; quiet "Trash · 1 rule" link under the list | `RuleRepositoryTest.a deleted rule goes to Trash…` |
| 8 | Make a new key | Automation | Old key lost | Old key to Trash (refused while there) + Undo; Put back swaps it with the newer key | `AutomationKeyTrashTest` |
| 9 | Delete the crash report | Diagnostics | Nothing | `ConfirmSheet` "Delete this crash report?" (D5: stays out of Trash) | UI only (see Not delivered) |
| 10 | Delete activity log | Privacy | Nothing | `ConfirmSheet` "Delete the activity log?" counting its requests | UI only |
| 11 | Remove a language pack | Text recognition, Privacy | Removed at once | Held delete (D4) + Undo; committed when the window closes or on the next start | `PendingDeletesTest` (R.1), committer is one line |
| 12 | Discard changes | Form designer, Organize pages | Nothing | `ConfirmSheet`, only offered while there are changes | UI only |
| 13 | Delete QR and barcode history | Camera history | Gone at once | One entry or the whole list to Trash + Undo; text stays sealed in Trash | `BarcodeHistoryTest.a_deleted_entry_…`, `…deleting_the_whole_history_…` |
| 14 | Compress in place | Make smaller › Advanced | Hidden snapshot | Undo restores the snapshot from Versions | UI + `PdfToolActions.newestVersionId` (Versions tests) |
| 15 | Replace this document | Page workbench | Hidden snapshot | Undo restores the snapshot from Versions | UI + `PdfWorkbenchActions.restoreVersion` |
| 16 | Inbox mode | Destinations | Trashed the original after sending | "Move to a folder after sending": the original moves to a chosen library folder ("Sent" by default); nothing goes to Trash | `SendQueueTest.move after sending …` (4 tests), `DestinationsSettingsViewModelTest.the folder sent documents move to…` |
| 17 | Delete a folder | Library | Material sheet | `ConfirmSheet` naming the folder and counting its documents; keeps or trashes them; Undo from the notice | `OrganizeActionsTest` (existing) |
| 18 | Delete a person, kit, Home pin | People, Kits, Home | Dialog; pins gone at once | Person and kit to Trash + Undo (documents stay); a Home pin comes off with Undo (no Trash row) | `KitTrashTest` |
| 19 | Delete a destination profile | Destinations | Dialog | To Trash + Undo; the password waits in the vault | `ProfileStoreTest.a deleted profile goes to Trash…` |
| 20 | Clear cache | Storage | Dialog | Acts at once; the snackbar says how much was freed | UI only |
| 21 | Delete old versions | Versions | Inline confirm | `ConfirmSheet` naming the version's date and the size it frees | `HistoryViewModelTest` (existing) |
| 22 | Restore a backup | Backup | Dialog | `ConfirmSheet` naming the backup's date and what replaces the library | UI only |

Plus Empty Trash (`TrashViewModelTest.empty Trash asks only…`) and the 30-day purge of both stores (`TrashPurgeTest`,
`TrashRepositoryTest.the purge takes…`).

## What was built

- **Model** (`core/model/.../TrashItem.kt`): `TrashItemId`, `TrashItem(id, kind, ownerRef, title, payload, deletedAt,
  sizeBytes, origin)`, `TrashKinds` (page, rule, recipe, automation_key, destination_profile, barcode_scan, home_tile,
  person, kit), `TrashFilter { ALL, DOCUMENTS, PAGES, OTHER }`; `Ids.trashItem()`.
- **Schema 26** (`core/database`): `TrashItemEntity` / `TrashItemDao` (`TrashItems.kt`), `MIGRATION_25_26`
  (`MigrationTrash.kt`), registered in `OpenScannerDatabase` (entity, `trashItemDao()`, VERSION 26, migration list).
  `DocumentDao.observeDrafts`/`latestDraft` now skip trashed drafts; new `observeTrashedDraftIds()`.
- **Trash** (`core/data/.../trash/`): `TrashKindHandler` (SPI), `TrashRepository` + `TrashEntry`, `PageTrash` +
  `TrashRepository.addPages`. Kind logic beside its owner: `RuleTrash` + `deleteRule` (`core/data/rules`),
  `BarcodeHistory.trashPayload/putBack`, `PersonRepository.deleteToTrash/putBack`, `KitRepository.deleteToTrash/putBack`,
  `HomeTileRepository.pinAt`, `DocumentRepository.deletePageFiles/observeTrashedDraftIds`, `PendingDeleteKinds`.
- **Handlers** (each `@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())`): `PageTrashHandler`
  (document), `BarcodeScanTrashHandler` (camera), `RuleTrashHandler` (rules), `RecipeTrashHandler` (recipes),
  `AutomationKeyTrashHandler` (automation), `ProfileTrashHandler` (sendto), `PersonTrashHandler`, `KitTrashHandler`
  (shelves). One `PendingDeleteCommitter`: `LanguagePackDeleteCommitter` (document).
- **Trash screen** (`feature/trash/impl`, new module): `TrashScreen` on `OsWorkbenchListFrame`, `TrashViewModel`,
  `TrashEntries` (answers `TrashRoute`). The old screen left `feature/library`.
- **Purge**: `TrashPurgeWorker.purge(actions, trash, now)` runs both stores; the worker takes an optional `TrashRepository`.
- **Storage**: an "In Trash" row with Trash's bytes, opening Trash; clean-ups act at once with a "Freed 9 MB" snackbar.

## Design decisions

- **Camera sessions and unfinished scans are documents in Trash, not items.** A session *is* a draft document; trashing
  the draft keeps its pages and files with no new restore path. Trash lists a trashed draft as "Camera scan" under Other
  (the board's mockup), and Put back makes it the Library's unfinished scan again. Drafts in Trash are no longer offered to
  continue (`observeDrafts` skips them).
- **Pages keep their files while in Trash.** `deletePages` already removed only the rows; the Trash row holds the `Page`
  itself, Put back is the old Undo's re-insert at the old index (or the end, if the document is shorter now), and a page put
  back into a document in Trash brings the document out too. Delete forever and the purge remove the page's folder, never
  while the page has a row again.
- **The key is never in Trash in the clear.** "Make a new key" moves the old key to its own vault name
  (`automation.key.trashed.<uuid>`), which the guard never reads, so a key in Trash is refused. Put back swaps the two
  keys: the old one is the key again and the newer one goes to Trash in its place, so neither is lost; the settings note
  and the snackbar say apps using the other key stop working. Trash is reached lazily from `AutomationService`
  (`Lazy<TrashRepository>`), because Trash's handler set contains the key's handler.
- **QR and barcode history stays sealed.** Its Trash payload is the sealed rows; the row's name is "Code read 12 Oct
  14:05", never the code's text. Deleting the whole list is one Trash row that Put back restores whole.
- **Destination profiles keep their password in the vault while in Trash** (ids are never reused); Delete forever removes
  it. Put back restores the profile under its own id, so rules and queued sends naming it work again.
- **Language packs use a held delete, not Trash.** Putting a pack back would be downloading it again, which the same list
  offers at any time, so a Trash row would only hold a promise. The pack hides at once (Privacy) or reads as not installed
  (Text recognition), Undo cancels, the window closing commits, and `PendingDeletes.settle` completes it after a restart.
- **Home pins get Undo, not Trash.** A pin is a shortcut ("Remove", per the glossary: the thing itself stays); Undo puts
  it back at its old place (`HomeTileRepository.pinAt`). This narrows D3's list by one kind.
- **Ledger, Warranties and Notes keep their own Undo.** Each already deletes with an 8 s Undo; notes are a soft delete.
  Moving them into Trash would need three more payload kinds for little gain; recipes did move.
- **"Move to a folder after sending" keeps the stored preference.** `SendToSettings.inboxMode` still means "move"; a new
  `inboxFolderId` (null = a top-level "Sent" folder, made when first needed) is chosen from a sheet under the switch.
  `SendSource.trash` became `moveAfterSending(id, folderId)`.
- **Days left count started days**: just deleted reads "30 days left", three hours to go "1 day left", past the window 0.
- **Put back of a document offers Undo** (it goes to Trash again, lossless); other kinds are only said, because putting a
  page or a rule back is itself the undo of a delete. A kind no handler in this build claims is listed, can be deleted
  forever, and cannot be put back.
- **Overwrites**: `PdfToolApi.newestVersionId` and `PdfWorkbenchApi.newestVersionId/restoreVersion` were added with
  default bodies (fakes keep compiling). After the write, the newest version is the snapshot the write took; Undo
  restores it, and Versions keeps the overwritten file as the restore's own snapshot.
- **Folder delete** stays a two-answer sheet (keep the documents, or put them in Trash), now on `ConfirmSheet` with the
  safe answer "Keep the folder"; both answers are undone from the existing notice.

## Try it (emulator)

1. Library › open a document › select two pages › Delete: "2 pages in Trash" with the ring; Undo puts them back in place.
2. Library › Trash chip: one list, chips "All 2 / Documents 0 / Pages 2 / Other 0"; each row "Page · 30 days left";
   Delete forever opens "Delete Invoice March, page 2 forever?"; Empty Trash asks "Empty Trash?" with the count and size.
3. Scan two pages › X: "Save this scan?" with Save 2 pages / Discard 2 pages / Keep scanning. Discard: the camera closes,
   "Scan of 2 pages in Trash", Undo; the Library shows the Continue card again.
4. Settings › Rules › delete a rule: "Receipts" is in Trash, Undo; "Trash · 1 rule" appears under the list.
5. Settings › Automation › Make a new key: "Old key in Trash…", Undo restores it. Trash › Put back the old key: the newer
   one appears in Trash.
6. Settings › Destinations › turn on "Move to a folder after sending" › Folder for sent documents: pick a folder.
7. Settings › Storage: "In Trash" with its size; Empty renders acts at once and says "Freed …".
8. Settings › Privacy › Delete activity log: the sheet counts the requests. Diagnostics › crash report › Delete asks first.

## Not delivered

- No Roborazzi screenshot test for the Trash screen (its siblings' screenshot tests are re-recorded by the orchestrator);
  the camera close sheet, crash report, activity log, backup, version and discard sheets are UI-only and have no host test.
- The Library's own Trash chip still sits where R.5 will redesign it; owning-screen links exist for Rules only.
- The Search result list does not re-run after an Undo of a delete (the result stays hidden until the next search).
- A trashed person's assignments to documents that were themselves in Trash at the time are not kept.
