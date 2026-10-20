# 08 Safety, states and words

Board section: `sections/08-systems.html` (`#s-systems`, "Safety and words"). Three groups, one pick per group:
delete and undo (Y1, Y2, Y3), loading and progress (P1, P2), vocabulary (W1, W2).

## Problem and evidence

The same kind of tap is safe on one screen and permanent on the next. Screens go silent while they work, and one
thing has up to six names. The critique scores User Control 2, Visibility of Status 2, Consistency 1, Error Prevention 2.

**Delete and undo.**
- Undo snackbar: Library trash, Document delete, Review page delete, Ledger, Warranties, Recipes, Notes
  (`core/ui/.../UndoLocal.kt`, `core/designsystem/.../component/Snackbar.kt`, `SnackbarDuration.Short`, about 4 s).
- Confirm dialog: Search delete, folder delete (`os_feature_library_impl_delete_folder_title`), Person, Kit, Storage
  clears, Backup restore, Destinations profile delete.
- Neither, in 15 places: Trash "Delete forever" (`feature/library/impl/.../TrashScreen.kt:125`, `TrashAction.Purge`);
  camera "Discard" drops the whole session (`feature/camera/impl/.../CameraViewModel.kt:841`); unfinished-scan discard
  (`LibraryViewModel.kt:468`); Rules delete (`feature/rules/impl/.../RulesScreens.kt`); Automation "Make a new key"
  (`AutomationSection.kt`, `os_feature_automation_impl_key_regenerate`); Crash report delete (`CrashReportScreen.kt`);
  Privacy Activity "Clear"; language pack "Remove" (`os_feature_document_impl_pack_remove`); Form designer and Organize
  pages "Discard"; Barcode history delete (`BarcodeHistoryScreen.kt`); Expert compression "Compress in place"
  (`ExpertCompressScreen.kt`) and Page workbench "Replace this document" (`PageWorkbenchScreen.kt`), both relying on a
  hidden version snapshot; Destinations "Inbox mode" trashes originals (`DestinationsSection.kt`).

**States.** No loading state in Library, Document, Timeline, Storage, Diagnostics, Transfer. Crash report shows "No
crash report" (`os_feature_settings_impl_crash_none_title`) before the file is read. Licences use the same screen for
empty and failed. Only Recipes has a progress bar. Viewer failure "This PDF can't be shown" offers only Back. Copy key
and Add field fail silently.

**Words.** Share / Share to an app / Share or send / Send to / Save to device / Export. Delete / Trash / Move to trash /
Discard / Remove / Delete forever. "Done" = finish an edit (`os_feature_editor_impl_done`), finish the camera session
(`os_feature_camera_impl_finish`), leave a mode (`os_feature_library_impl_done_action`). "QR code" (`orb_mode_qr`) vs
"QR and barcode" (`os_feature_camera_impl_mode_barcode`). "Merge PDFs" vs "Merge documents". "Inbox mode"
(`os_feature_sendto_impl_inbox_title`) vs "Review inbox" (`os_feature_inbox_impl_title`). Model / language pack /
pack. Version history / Undo history / Keep versions. Undone / Taken back (`os_feature_rules_impl_log_status_undone`)
/ Restore undone (`os_feature_history_impl_message_undone`). In `strings.xml`: 29 "colour", 26 "color" (the critique
counts 43 / 25 including code). Developer text: `{title}` tokens, "Send it in the extra app.openscanner.extra.KEY"
(`os_feature_automation_impl_key_subtitle`), ".osbackup", "with %1$s of 64 bits different"
(`os_feature_inbox_impl_why_logo`), "Sure: %1$d %%" (`os_feature_inbox_impl_confidence`), raw ids like "id card".

## Options

### Y1 Refine: one rule, undo if it can come back, a named confirm if it can't (Effort M)

- Reversible: act now, snackbar with Undo for 8 s and a countdown ring; the real delete waits until the snackbar
  closes ("pending delete"). Irreversible: a bottom-sheet confirm whose title names the thing ("Delete Tenancy letter
  forever?"), one line of consequence, danger button, then a full-width safe button that is also the Back default.
  Never neither.
- Screens: Trash (Delete forever gets the sheet), Camera (Discard moves from the secondary row behind Close (X) and
  opens "Discard this scan?" with the page thumbnails and "Discard 4 pages" / "Keep scanning"), Rules (delete at once
  with Undo). The full mapping of 22 actions is the table on the board.
- Overwrites become reversible by exposing what exists: after "Compress in place" or "Replace this document" the
  snackbar offers Undo, and Versions keeps the original.
- Components: new `ConfirmSheet` in `core/designsystem/.../component/` (replaces ad-hoc `AlertDialog`s); `UndoHost` in
  `Snackbar.kt` gets an 8 s duration and the ring; `rememberUndoAction` in `core/ui/UndoLocal.kt` gets a pending-delete
  variant. Touches `TrashScreen.kt`, `CameraViewModel.kt` / camera chrome, `LibraryViewModel.kt`, `RulesScreens.kt`,
  `AutomationSection.kt`, `CrashReportScreen.kt`, Settings privacy, `RecognitionSection.kt`, `FormDesignerScreen.kt`,
  `PageOrganizeScreen.kt`, `BarcodeHistoryScreen.kt`, `ExpertCompressScreen.kt`, `PageWorkbenchScreen.kt`,
  `DestinationsSection.kt`, `StorageScreen.kt`, backup restore.
- Strings added: `os_core_ui_confirm_delete_forever_title` ("Delete %1$s forever?"), `..._consequence_pages`
  ("Its %1$d pages and their text leave this phone now. This can't be undone."), `os_feature_camera_impl_discard_title`
  ("Discard this scan?"), `..._discard_body`, `..._discard_action` ("Discard %1$d pages"), `..._keep_scanning`,
  `os_feature_rules_impl_deleted` ("Deleted the rule \"%1$s\""), `os_feature_automation_impl_key_confirm_body`
  ("Apps using the old key stop working.").
- Risks: each repository needs a pending-delete step; process death during the 8 s must still complete or cancel the
  delete deterministically (persist the pending id).

### Y2 Bold: nothing is deleted at once (Effort L)

- Every removable thing (documents, pages, camera sessions, rules, recipes, keys, destinations, barcode history) goes to
  one Trash for 30 days (`Document.TRASH_RETENTION` already is 30 d). Each delete is act-now + Undo; "Put back" works for
  a month. Only "Empty Trash" and per-item "Delete forever" confirm. Privacy activity and crash reports stay outside
  Trash and keep a confirm (the log is evidence; a crash report should not linger).
- Screens: Trash becomes one list with filters (All, Documents, Pages, Other), each row with kind and days left; camera
  Discard closes at once and the session lands in Trash; owning screens (Rules) show a quiet "Trash, 1 rule" link.
- Components: generic `TrashItem` table in `core/database` (kind, payload ref, origin, deleted at) with a restore
  handler per kind in each feature's data layer; Trash screen moves out of `feature/library` into a shared route.
- Strings: "Put back", "Empty Trash?", "%1$d things, %2$s, leave this phone for good.", "%1$s moved to Trash".
- Risks: restore paths for pages, sessions and keys do not exist; a restored key must be invalid while in Trash;
  storage accounting must count Trash.

### Y3 Wild: every document has a rewind (Effort L)

- Each document keeps a timeline of plain-language steps (scanned, cropped, renamed, page deleted, made smaller,
  replaced, moved, deleted). A thin glass timeline sits under the pages; dragging it previews the document at that
  step, with deleted pages as dashed ghosts. "Go back to 9:31" is itself a step. Trash is the list of documents whose
  last step is "Deleted". Only "Delete forever" (which drops the steps) confirms.
- Built on `feature/history` (Version history, Undo history, Keep versions become one idea: Steps).
- Still needs Y1's rule for things without a document (rules, keys, camera sessions).
- Risks: storage per step; needs a visible cap (30 days or 10 steps) and pruning.

### P1 Refine: a states kit, used everywhere (Effort M)

- Four parts in `core/designsystem`: `OsSkeleton` (real content shapes, e.g. page-stack skeletons; chrome is real at
  once), `OsProgressCard` ("Reading text, Page 3 of 12", time left, "You can leave this screen", Stop), `OsDoneCard`
  (result plus the next step and Undo: "Made smaller, 4.2 to 1.1 MB, Share the smaller copy"), `OsFailure` (reason in
  plain words, the fix first, another way out, "Show details" for the technical text).
- Applied to Library, Document (text arrives page by page), viewer failure ("This PDF is locked" with "Enter
  password" / "Open in another app"), Timeline, Storage, Diagnostics, Transfer, Crash report (no "No crash report"
  before the read), Licences (separate failure: "Couldn't read the licence list. Try again."). Copy key and Add field
  report in a snackbar.
- Each view model gets an explicit `Loading` state instead of an empty default list (about 12 modules).
- Strings: `os_feature_viewer_impl_failure_locked_title` ("This PDF is locked"), `..._locked_body`,
  `..._open_elsewhere`, `os_core_ui_progress_page_of` ("Page %1$d of %2$d"), `os_core_ui_progress_leave_ok`,
  `os_feature_automation_impl_key_copied` ("Key copied").
- Risks: skeletons must not flash for fast loads (show after 300 ms, hold at least 400 ms); screen readers announce
  "Loading library" then the count.

### P2 Bold: one glass "work" chip for everything in the background (Effort M)

- A small glass chip floats at the top of the Library while anything runs or has failed: a ring and "3 working".
  Tapping it opens one glass sheet listing every job (reading text, making smaller, sending, waiting for Wi-Fi,
  backup), each with its document, a real number and Stop / Send now / Try again. Failures stay at the top in red until
  handled. Documents being worked on say so in their caption.
- Model: a `WorkLedger` in `core/domain` over WorkManager tags; the send queue (`feature/sendto/.../SendQueue.kt`) and
  `feature/transfer` report into it. Chip and sheet live in the shell (`app/.../shell/OpenScannerShell.kt`).
- Risks: one more floating glass element; it hides in the camera and full-screen viewers and never competes with the
  orb. Pairs with P1 rather than replacing it.

### W1 Refine: a glossary, applied (Effort M)

- About 30 words, one meaning each; the 20-row table on the board is the spec. Key rules: Share is the one outbound
  verb (Save to device is a destination inside it); Sending is the queue noun; Delete always means "to Trash"; Delete
  forever only in Trash; Discard only for unsaved edits ("Discard changes"); Remove takes something off a list; Clear
  only empties an input; edits end with Save, the camera with "Save 4 pages", Done only leaves a mode; "QR code";
  "Merge documents"; "Inbox mode" becomes "Delete after sending"; "Review inbox" becomes "Suggestions"; "Language
  pack"; "Versions"; "Undone"; British "colour", "recognised"; tokens show as chips; ".osbackup" becomes "OpenScanner
  backup"; "Sure: 85 %" becomes "Likely"; the bit-distance reason becomes a sentence; raw ids map to labels.
- About 140 string values in 22 modules; keys stay, values change. A JVM unit test (in `core/testing` or a
  `buildSrc` check) scans every `src/main/res/values/strings.xml` for banned words and braces.
- Risks: string changes break Roborazzi goldens and any UI test that matches text; redo translations if started.

### W2 Bold: the glossary plus one way to hide expert controls (Effort L)

- Everything in W1, plus the "Advanced" convention: three or four everyday choices stay in front; one row called
  "Advanced", always last in its group, with the same icon and chevron, and a subtitle listing what is inside in plain
  words ("Archive format, password, 4 more"). Inside, each control leads with a plain name and keeps the searchable
  term in brackets ("Archive format (PDF/A)", "Sharpness (300 DPI)", "Text layer (hOCR, ALTO)"), plus "Back to the usual
  choices".
- What moves where is the table on the board (Share, Make smaller, Scanning, Text recognition, Automation, Backup,
  Suggestions, Form designer).
- Components: `AdvancedRow` and `AdvancedScreen` scaffold in `core/ui`; Settings search indexes the Advanced pages
  through the existing, unused `searchKeywords`.
- Risks: every other area must agree what stays in front; this option sets the rule and they apply it.

## Recommendation

**Y1 + P1 + W2**, with Y2's single Trash as a later step.

- Y1 closes every gap in one pass with two shared components, and the table makes it checkable. Y2 is the better
  long-term promise ("anything can be put back for a month") but needs a restore path for six new kinds; it can grow
  from Y1 because Y1's pending-delete step is the first half of it. Y3 is the most delightful but leaves rules and keys
  uncovered and carries a storage cost.
- P1 fixes what people actually see (silent loads, false empties, dead-end failures) and gives every other area the
  parts it needs. P2 is worth doing after P1, once Sending and Backup have real states to report.
- W2 because the owner already decided "expert controls move behind Advanced"; W2 makes that one consistent pattern
  instead of each area inventing its own.

## Build first

1. `ConfirmSheet`, 8 s `UndoHost` with ring, pending-delete helper. Then the four worst: Trash Delete forever, camera
   Discard, Rules delete, Make a new key.
2. The glossary lint test (it fails today), then the string pass module by module until it passes.
3. States kit; Library, Document and the viewer failure first, Crash report and Licences next.
4. `AdvancedRow` / `AdvancedScreen` on Share, then hand the pattern to the other areas.

## Open questions

1. Camera Discard: confirm sheet (Y1) or straight to Trash with Undo (Y2)? The Y1 table assumes the confirm.
2. Should "Delete after sending" (Inbox mode) stay at all, or become "Move to a folder after sending"?
3. British spelling everywhere, including "Colour" in theme names, if a US translation is never planned?
