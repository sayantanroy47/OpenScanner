# Phase R.3: One word for one thing

Requirements: board section 08, options **W1** (the glossary, applied) and **W2** (the Advanced convention); decision **D6** in
[MR-one-app](MR-one-app.md#decisions) (the glossary and its calls); ROADMAP §10a row R.3.

## What this phase did

- **Values renamed** in every module's `src/main/res/values/strings.xml` (the owned set, excluding `core/ui` and
  `core/designsystem`, which other packages were editing). Keys keep their names. 133 existing values changed, 31 keys were
  added (the label keys in the Kotlin mappings below), and two plurals (four items) changed. No key was removed; no string became unused.
- **Kotlin edits**, only where a raw id, a score or a token reached the screen. Each is local (see the mappings).
- **Glossary test**: `tools/konsist/src/test/kotlin/app/openscanner/architecture/GlossaryTest.kt` reads every
  `src/main/res/values/strings.xml` (and plural item) under the source trees and fails, naming file, key and value, on a
  retired word, an American spelling, a score, a raw id, a file extension or a brace. Three tests: the banned-word sweep, the
  allowlist check (an excepted string must still hold its exception), and a guard that the sweep read the real strings.
- **Tests updated**: `app/src/androidTest/.../ScanForResultTest.kt` tapped the return button by its old text "Send"; it now
  taps "Share". No unit test asserted a renamed value (`EmailTest` asserts the email template defaults, which are kept).
  No Roborazzi golden or `.png` was touched.
- **Scan at the end of the pass** (a perl mirror of the test's rules, since Gradle was not run): 3,691 strings read across all
  modules, including `core/ui` and `core/designsystem`; 0 offenders after the allowlist.

## Decisions

- **British spelling everywhere (D6).** Mixed usage was resolved to the British form: "organisation" (7) against
  "Organize" (5) became "Organise pages" and "Organise" (the Tools group). "colour" and "recognised" were already the majority.
  "Resize" and "license" stay (resize is standard in both; "licence" only appears in keys).
- **Share is the one outbound verb.** "Export" and "Send" that meant "a copy goes out" became "Share"; a place inside it is
  "Save to phone" (the folder destination, the share sheet's local place). "Sending" stays the noun for the queue; "Sent to %1$s"
  stays, as a past state.
- **Delete means to Trash.** Library's "Trash" button became "Delete"; the search confirm reads "Delete" and says "It goes to
  Trash". "In Trash" is the snackbar and list wording. "Delete forever" was not introduced anywhere.
- **Language packs.** Removing a pack is "Delete" (D3 puts language packs in Trash). "Remove" is kept only where something
  leaves a list (Home pins, outside files, fields, the rule's conditions and actions, the link in Expenses).
- **Clear** is kept only for emptying an input (search, filters, selection, a field value, the signature pad). Storage caches
  are emptied with "Empty" (renders, share copies), and the privacy log is "Delete activity log", as the glossary says.
- **Done** is kept where it leaves a mode or a finished tool (the camera, Library selection and Home, Viewer annotation, the
  tool results), and **Save** replaces it in the page editor, which edits. The camera's own button stays "Done" (D6).
- **Discard** is kept for unsaved edits only: the camera session, the form designer, page organiser, bookmarks and the unfinished
  scan. The camera's "Discard changes" does not yet name its pages (see *Not done*).
- **Undone.** The past of Undo everywhere ("Restore undone" and "Taken back" became "Undone" or "Reminder removed"). "Undo takes
  back the whole tap" stays: it is a verb phrase, not the retired word.
- **Tokens.** Naming-template help text lists the tokens in words ("Use Title, Date, Time, Type, Pages or Counter"). The braces
  remain in the stored template data, which the code reads (`FilenameTemplate`); the chip input that shows them is a screen
  change for a later phase (see *Not done*).
- **Email defaults** `{title}` and `{title}, {pages} pages, {date}` are template data the code expands when the fields are blank.
  They keep their braces and are the only allowlisted braces (EmailTest asserts them).
- **Inbox mode** is now "Move to a folder after sending", with a subtitle that states the target behaviour: "Once a copy is in
  the folder and checked, the document is moved there. Nothing goes to Trash." The behaviour itself is R.2's. **Until R.2 lands,
  the code still moves originals to Trash, so the subtitle is ahead of the code.** R.2 must make the two agree.
- **Scores.** "Sure: 85 %" became "Likely" (below 90 %) or "Very likely" (90 % and above), in Suggestions, and "%1$d%% sure"
  became "likely" or "very likely" in the document's word and field readings. The bit-distance reason is a sentence ("The
  letterhead matches this correspondent's other documents.").
- **Automation key.** The front text no longer names the extra. The sentence that does, "Send it in the extra
  app.openscanner.extra.KEY.", has no home yet; it belongs in the Automation Advanced screen (see *Not done*).
- **Backup file name.** The `.osbackup` extension remains in `BackupRules`/`BackupScreen` as the file name the system save dialog
  and the restore picker need. It is not shown as text on any screen; the W2 table names it under Advanced.

## Kotlin label mappings

| File | Was | Now |
|---|---|---|
| `feature/inbox/.../InboxScreen.kt` | `R.string.os_feature_inbox_impl_confidence` with `%d` (the score) | `confidenceLabelRes(confidence)`: `os_feature_inbox_impl_confidence_very_likely` at 0.9 and above, otherwise `os_feature_inbox_impl_confidence` ("Likely") |
| `feature/inbox/.../InboxScreen.kt` | `DocumentType.id.replace('_', ' ')` on the document-type chips (printed "id card") | `typeLabelRes(type)`: 12 `os_feature_inbox_impl_type_*` labels, `UNKNOWN` included for exhaustiveness |
| `feature/inbox/.../InboxScreen.kt` | `os_feature_inbox_impl_why_logo` formatted with the bit distance | the string takes no argument; the `reason.detail` argument is dropped |
| `feature/document/.../DocumentScreen.kt` | Details "Source" row printed `SourceMode.id` (e.g. "idcard") | `sourceLabelRes(mode)`: 15 `SourceMode` values; shared captures reuse `os_feature_document_impl_type_*`, the rest use `os_feature_document_impl_source_{text_grab,id_photo,long,import}` |
| `feature/document/.../DocumentScreen.kt` | Details "Type" row printed `DocumentType.id` | `typeLabelRes(type)`: 12 `os_feature_document_impl_type_*` labels |
| `feature/document/.../DocumentScreen.kt` | extracted-field subtitle printed `%d%% sure` | `judgementRes(confidence)`: `os_feature_document_impl_very_likely` / `_likely` |
| `feature/document/.../viewer/PageViewerScreen.kt` | word reading printed `%d%% sure` (and the `PERCENT` constant) | `judgementRes(confidence)`; `PERCENT` removed |

Each mapping's `when` is exhaustive over its enum (`DocumentType` 12 values, `SourceMode` 15). The new keys were verified to
exist in their module's `strings.xml`.

New keys (all in the module that uses them): `os_feature_inbox_impl_confidence_very_likely`; `os_feature_inbox_impl_type_*`
(12); `os_feature_document_impl_type_*` (12); `os_feature_document_impl_source_{text_grab,id_photo,long,import}` (4);
`os_feature_document_impl_likely`, `os_feature_document_impl_very_likely`.

Plural items changed (the generated table below covers `<string>` values): `os_feature_library_impl_trashed_several`
("%1$d document in Trash" / "%1$d documents in Trash"); `os_feature_document_impl_sideload_installed` ("Installed %1$d language
pack from your files." / "...language packs..."). `os_feature_sendto_impl_pages_all` and the other sendto plurals keep their
words.

## Rename list

Module (path under the repository), key, old value, new value. Rows marked *(new key)* were added.

| Module | Key | Old | New |
|---|---|---|---|
| `app` | `orb_mode_qr` | QR code | QR and barcode |
| `app` | `shortcut_barcode_long` | Read a QR code or barcode | Scan a QR and barcode |
| `app` | `return_title` | Send scan | Share scan |
| `app` | `return_send` | Send | Share |
| `core/enterprise` | `os_core_enterprise_export_title` | Export network log | Share network log |
| `core/enterprise` | `os_core_enterprise_export_subtitle` | Save a CSV file of what the app sent, and what it refused to send. | Share a CSV file of what the app sent, and what it refused to send. |
| `destinations/folder` | `os_destinations_folder_label` | Save to a folder | Save to phone |
| `feature/automation/impl` | `os_feature_automation_impl_permission_description` | Lets an automation app scan, export, upload and search your documents while Automation is on in OpenScanner. | Lets an automation app scan, share, upload and search your documents while Automation is on in OpenScanner. |
| `feature/automation/impl` | `os_feature_automation_impl_section_subtitle` | Scan, export, upload and search from Tasker, MacroDroid or Automate | Scan, share, upload and search from Tasker, MacroDroid or Automate |
| `feature/automation/impl` | `os_feature_automation_impl_key_subtitle` | Send it in the extra app.openscanner.extra.KEY. Anyone with it can use the commands above, so keep it private. | Apps you allow can scan and share with this key. Anyone with it can use the commands above, so keep it private. |
| `feature/automation/impl` | `os_feature_automation_impl_events_title` | Send events to | Share events with |
| `feature/automation/impl` | `os_feature_automation_impl_folder_none` | Not set. Exports go to the app that asked, as a file it may read once. | Not set. Shares go to the app that asked, as a file it may read once. |
| `feature/automation/impl` | `os_feature_automation_impl_folder_set` | Exports are saved here as well as sent back. | Shares are saved here as well as sent back. |
| `feature/automation/impl` | `os_feature_automation_impl_folder_clear` | Clear the folder | Remove the folder |
| `feature/camera/impl` | `os_feature_camera_impl_discard` | Discard | Discard changes |
| `feature/camera/impl` | `os_feature_camera_impl_history_clear` | Clear | Delete all |
| `feature/document/impl` | `os_feature_document_impl_type_unknown` | (new key) | Unsorted |
| `feature/document/impl` | `os_feature_document_impl_type_document` | (new key) | Document |
| `feature/document/impl` | `os_feature_document_impl_type_receipt` | (new key) | Receipt |
| `feature/document/impl` | `os_feature_document_impl_type_id_card` | (new key) | ID card |
| `feature/document/impl` | `os_feature_document_impl_type_book` | (new key) | Book |
| `feature/document/impl` | `os_feature_document_impl_type_whiteboard` | (new key) | Whiteboard |
| `feature/document/impl` | `os_feature_document_impl_type_business_card` | (new key) | Business card |
| `feature/document/impl` | `os_feature_document_impl_type_barcode` | (new key) | Barcode |
| `feature/document/impl` | `os_feature_document_impl_type_passport` | (new key) | Passport |
| `feature/document/impl` | `os_feature_document_impl_type_photo` | (new key) | Photo |
| `feature/document/impl` | `os_feature_document_impl_type_table` | (new key) | Table |
| `feature/document/impl` | `os_feature_document_impl_type_evidence` | (new key) | Evidence |
| `feature/document/impl` | `os_feature_document_impl_source_text_grab` | (new key) | Text grab |
| `feature/document/impl` | `os_feature_document_impl_source_id_photo` | (new key) | ID photo |
| `feature/document/impl` | `os_feature_document_impl_source_long` | (new key) | Long image |
| `feature/document/impl` | `os_feature_document_impl_source_import` | (new key) | Imported file |
| `feature/document/impl` | `os_feature_document_impl_likely` | (new key) | likely |
| `feature/document/impl` | `os_feature_document_impl_very_likely` | (new key) | very likely |
| `feature/document/impl` | `os_feature_document_impl_trashed` | Moved to the trash | In Trash |
| `feature/document/impl` | `os_feature_document_impl_packs_intro` | Latin text is read with what comes in the app. Other scripts need a small model, downloaded once and kept on this phone. Nothing is sent while you read; only the download itself uses the internet. | Latin text is read with what comes in the app. Other scripts need a language pack, downloaded once and kept on this phone. Nothing is sent while you read; only the download itself uses the internet. |
| `feature/document/impl` | `os_feature_document_impl_pack_remove` | Remove | Delete |
| `feature/document/impl` | `os_feature_document_impl_packs_mobile_subtitle` | Off: packs wait for Wi-Fi. | Off: language packs wait for Wi-Fi. |
| `feature/document/impl` | `os_feature_document_impl_packs_sideload_subtitle` | Pick the downloaded model files, or a ZIP of them. No connection needed. | Pick the downloaded language pack files, or a ZIP of them. No connection needed. |
| `feature/document/impl` | `os_feature_document_impl_packs_sideload_folder_subtitle` | Every pack file in a folder you copied to this phone | Every language pack file in a folder you copied to this phone |
| `feature/document/impl` | `os_feature_document_impl_sideload_incomplete` | Some files were found, but a pack needs all of its files. | Some files were found, but a language pack needs all of its files. |
| `feature/document/impl` | `os_feature_document_impl_details_storage_history` | Undo history | Versions |
| `feature/document/impl` | `os_feature_document_impl_word_read_as` | Read as “%1$s”, %2$d%% sure | Read as “%1$s”, %2$s |
| `feature/document/impl` | `os_feature_document_impl_extracted_row` | %1$s, page %2$d, %3$d%% sure. Tap to see the page. | %1$s, page %2$d, %3$s. Tap to see the page. |
| `feature/document/impl` | `os_feature_document_impl_proactive_notice_taken_back` | Reminder taken back. | Reminder removed. |
| `feature/document/impl` | `os_feature_document_impl_proactive_take_back` | Take back reminder | Remove reminder |
| `feature/editor/impl` | `os_feature_editor_impl_done` | Done | Save |
| `feature/editor/impl` | `os_feature_editor_impl_filter_magic_color` | Color | Colour |
| `feature/formdesigner/impl` | `os_feature_formdesigner_impl_action_discard` | Discard | Discard changes |
| `feature/formdesigner/impl` | `os_feature_formdesigner_impl_action_export` | Export data | Share data |
| `feature/formdesigner/impl` | `os_feature_formdesigner_impl_action_export_fdf` | Export as FDF | Share form data (FDF) |
| `feature/formdesigner/impl` | `os_feature_formdesigner_impl_action_export_xfdf` | Export as XFDF | Share form data (XFDF) |
| `feature/formdesigner/impl` | `os_feature_formdesigner_impl_problem_on_state` | The on state cannot hold spaces or the characters / ( ) &lt; &gt; [ ] { } % #. | The on state cannot hold spaces or punctuation such as slashes, brackets or percent signs. |
| `feature/history/impl` | `os_feature_history_impl_action_history` | Version history | Versions |
| `feature/history/impl` | `os_feature_history_impl_title` | Version history | Versions |
| `feature/history/impl` | `os_feature_history_impl_message_undone` | Restore undone. | Undone. |
| `feature/history/impl` | `os_feature_history_impl_section_title` | Version history | Versions |
| `feature/inbox/impl` | `os_feature_inbox_impl_title` | Review inbox | Suggestions |
| `feature/inbox/impl` | `os_feature_inbox_impl_confidence` | Sure: %1$d %% | Likely |
| `feature/inbox/impl` | `os_feature_inbox_impl_confidence_very_likely` | (new key) | Very likely |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_unknown` | (new key) | Unsorted |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_document` | (new key) | Document |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_receipt` | (new key) | Receipt |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_id_card` | (new key) | ID card |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_book` | (new key) | Book |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_whiteboard` | (new key) | Whiteboard |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_business_card` | (new key) | Business card |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_barcode` | (new key) | Barcode |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_passport` | (new key) | Passport |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_photo` | (new key) | Photo |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_table` | (new key) | Table |
| `feature/inbox/impl` | `os_feature_inbox_impl_type_evidence` | (new key) | Evidence |
| `feature/inbox/impl` | `os_feature_inbox_impl_why_logo` | The letterhead looks like this correspondent\'s other documents, with %1$s of 64 bits different. | The letterhead matches this correspondent\'s other documents. |
| `feature/inbox/impl` | `os_feature_inbox_impl_settings_open` | Open the inbox | Open Suggestions |
| `feature/library/impl` | `os_feature_library_impl_trash_action` | Trash | Delete |
| `feature/library/impl` | `os_feature_library_impl_trashed_message` | Document moved to trash | Document in Trash |
| `feature/library/impl` | `os_feature_library_impl_trash_empty_title` | The trash is empty | Trash is empty |
| `feature/library/impl` | `os_feature_library_impl_merge_action` | Merge | Merge documents |
| `feature/library/impl` | `os_feature_library_impl_delete_folder_trash` | Move the documents to the trash | Put the documents in Trash |
| `feature/migration/impl` | `os_feature_migration_impl_tool_export_title` | Export library | Share library |
| `feature/migration/impl` | `os_feature_migration_impl_export_title` | Export library | Share library |
| `feature/migration/impl` | `os_feature_migration_impl_export_summary_title` | Ready to export | Ready to share |
| `feature/migration/impl` | `os_feature_migration_impl_export_what` | Each document gets its own folder with its PDF, its page pictures, its text and a document.json. Trashed documents are not exported. | Each document gets its own folder with its PDF, its page pictures, its text and a document.json. Documents in Trash are not included. |
| `feature/migration/impl` | `os_feature_migration_impl_export_start` | Export library | Share library |
| `feature/migration/impl` | `os_feature_migration_impl_export_running` | The library is being written. You can leave this screen; the export goes on in the background. | The library is being written. You can leave this screen; the copy goes on in the background. |
| `feature/migration/impl` | `os_feature_migration_impl_export_failed` | The export could not be completed. Nothing was deleted; a partial export can be removed in the folder you chose. | The copy could not be made. Nothing was deleted; a partial copy can be removed in the folder you chose. |
| `feature/migration/impl` | `os_feature_migration_impl_channel_name` | Imports and exports | Imports and shares |
| `feature/migration/impl` | `os_feature_migration_impl_channel_desc` | Progress of an import from another app, and of a library export | Progress of an import from another app, and of a library copy |
| `feature/migration/impl` | `os_feature_migration_impl_notify_export` | Exporting the library | Sharing the library |
| `feature/money/impl` | `os_feature_money_impl_report_export` | Export | Share |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_action_organize` | Organize pages | Organise pages |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_organize_title` | Organize pages | Organise pages |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_organize_discard` | Discard | Discard changes |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_merge_title` | Merge | Merge documents |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_merge_run` | Merge | Merge documents |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_tool_organize_title` | Organize pages | Organise pages |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_tool_merge_title` | Merge PDFs | Merge documents |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_workbench_footer` | Footer text, such as Page {page} of {pages} | Footer text, such as Page 3 of 12 |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_expert_intro` | Changes this file in place. The file is kept as a version first, so the change can be undone from its history. | Changes this file in place. The file is kept as a version first, so the change can be undone from Versions. |
| `feature/pagetools/impl` | `os_feature_pagetools_impl_expert_applied` | Compressed. The earlier version is kept in the file\'s history. | Compressed. The earlier version is kept in Versions. |
| `feature/pdfstructure/impl` | `os_feature_pdfstructure_impl_bookmarks_discard` | Discard | Discard changes |
| `feature/recipes/impl` | `os_feature_recipes_impl_cd_export` | Export %1$s as JSON | Share %1$s as JSON |
| `feature/recipes/impl` | `os_feature_recipes_impl_step_send` | Send to a destination | Share with a destination |
| `feature/rules/impl` | `os_feature_rules_impl_list_empty_message` | A rule can name, file, tag, pin, colour or send a document once it has been read, with no taps. | A rule can name, file, tag, pin, colour or share a document once it has been read, with no taps. |
| `feature/rules/impl` | `os_feature_rules_impl_action_send` | Send | Share |
| `feature/rules/impl` | `os_feature_rules_impl_hint_template` | Name template, such as {date:yyyy-MM-dd} {issuer} | Name template, such as Date (yyyy-MM-dd), then Issuer |
| `feature/rules/impl` | `os_feature_rules_impl_problem_destination` | Choose where to send it. | Choose where to share it. |
| `feature/rules/impl` | `os_feature_rules_impl_step_send` | Send to %1$s | Share with %1$s |
| `feature/rules/impl` | `os_feature_rules_impl_log_status_undone` | Taken back | Undone |
| `feature/rules/impl` | `os_feature_rules_impl_change_sent` | Sent to %1$s, which cannot be taken back | Shared with %1$s, which cannot be undone |
| `feature/search/impl` | `os_feature_search_impl_delete_title` | Move this document to the trash? | Delete this document? |
| `feature/search/impl` | `os_feature_search_impl_delete_message` | You can restore it from the trash later. | It goes to Trash. You can put it back for 30 days. |
| `feature/search/impl` | `os_feature_search_impl_delete_confirm` | Move to trash | Delete |
| `feature/sendto/impl` | `os_feature_sendto_impl_save` | Save to device | Save to phone |
| `feature/sendto/impl` | `os_feature_sendto_impl_export_failed` | The export failed. Check that there is free space and try again. | The copy could not be made. Check that there is free space and try again. |
| `feature/sendto/impl` | `os_feature_sendto_impl_change_folder` | Change save folder | Change folder |
| `feature/sendto/impl` | `os_feature_sendto_impl_share_to_app` | Share to an app | More apps |
| `feature/sendto/impl` | `os_feature_sendto_impl_name_hint` | Used for every file you share or save. Leave empty for the title. | Used for every file you share. Leave empty for the title. |
| `feature/sendto/impl` | `os_feature_sendto_impl_sending_empty_message` | Files you send to a folder, a cloud account or by email show here while they go, and if they did not go. | Files going to a folder, a cloud account or by email show here while they go, and if they did not go. |
| `feature/sendto/impl` | `os_feature_sendto_impl_send_to` | Send to | Where to? |
| `feature/sendto/impl` | `os_feature_sendto_impl_auto_title` | Auto-export | Share automatically |
| `feature/sendto/impl` | `os_feature_sendto_impl_auto_export_title` | Export finished documents | Share finished documents |
| `feature/sendto/impl` | `os_feature_sendto_impl_folder_none` | Not chosen. Auto-export and Save to a folder both need one. | Not chosen. Share automatically and Save to phone both need one. |
| `feature/sendto/impl` | `os_feature_sendto_impl_folder_chosen` | Chosen. Auto-export and Save to a folder use it. Tap to change it. | Chosen. Share automatically and Save to phone use it. Tap to change it. |
| `feature/sendto/impl` | `os_feature_sendto_impl_inbox_title` | Inbox mode | Move to a folder after sending |
| `feature/sendto/impl` | `os_feature_sendto_impl_inbox_subtitle` | Once a copy is in the folder and checked, the document goes to the trash. It stays there for 30 days. | Once a copy is in the folder and checked, the document is moved there. Nothing goes to Trash. |
| `feature/sendto/impl` | `os_feature_sendto_impl_email_tokens` | Use {title}, {date}, {pages}, {type} or {counter} in the subject or body. Leave them empty for the defaults. | Use Title, Date, Pages, Type or Counter in the subject or body. Leave them empty for the defaults. |
| `feature/sendto/impl` | `os_feature_sendto_impl_notify_channel_results` | Send results | Share results |
| `feature/sendto/impl` | `os_feature_sendto_impl_notify_failed` | Could not send %1$s | Could not share %1$s |
| `feature/sendto/impl` | `os_feature_sendto_impl_profile_folder_hint` | Save to a folder writes into the folder chosen in Settings, Destinations, Folder. The folder below is made inside it. | Save to phone writes into the folder chosen in Settings, Destinations, Folder. The folder below is made inside it. |
| `feature/sendto/impl` | `os_feature_sendto_impl_profile_subfolder_hint` | Such as Invoices/2026. Leave it empty to send to the top level. | Such as Invoices/2026. Leave it empty to keep it at the top level. |
| `feature/sendto/impl` | `os_feature_sendto_impl_profile_naming_hint` | Use {title}, {date}, {time}, {type}, {pages} or {counter}. Leave it empty to use the file name from the send settings. | Use Title, Date, Time, Type, Pages or Counter. Leave it empty to use the file name from the send settings. |
| `feature/sendto/impl` | `os_feature_sendto_impl_profile_error_destination` | Choose a destination this app can send to. | Choose a destination this app can share with. |
| `feature/sendto/impl` | `os_feature_sendto_impl_profile_error_template` | Every opening brace needs a closing one. | A name part was not closed. Check the file name pattern. |
| `feature/sendto/impl` | `os_feature_sendto_impl_reason_onenote_too_large` | OneNote takes pages up to 25 MB. Send this file somewhere else. | OneNote takes pages up to 25 MB. Share this file somewhere else. |
| `feature/sendto/impl` | `os_feature_sendto_impl_action_share` | Share or send | Share |
| `feature/settings/impl` | `os_feature_settings_impl_diagnostics_row` | Versions, models, background work and a short log, to read or share | Versions, language packs, background work and a short log, to read or share |
| `feature/settings/impl` | `os_feature_settings_impl_storage_open_subtitle` | See what takes space, and clear what can be made again | See what takes space, and empty what can be made again |
| `feature/settings/impl` | `os_feature_settings_impl_storage_versions` | Undo history | Versions |
| `feature/settings/impl` | `os_feature_settings_impl_storage_exports` | Export files | Share copies |
| `feature/settings/impl` | `os_feature_settings_impl_storage_clear_renders` | Clear renders | Empty renders |
| `feature/settings/impl` | `os_feature_settings_impl_storage_clear_exports` | Clear export files | Empty share copies |
| `feature/settings/impl` | `os_feature_settings_impl_storage_clear_renders_title` | Clear renders? | Empty renders? |
| `feature/settings/impl` | `os_feature_settings_impl_storage_clear_exports_title` | Clear export files? | Empty share copies? |
| `feature/settings/impl` | `os_feature_settings_impl_storage_clear_exports_message` | Shares and saves are made again the next time you send a document. | Shares and saves are made again the next time you share a document. |
| `feature/settings/impl` | `os_feature_settings_impl_storage_clear_confirm` | Clear | Empty |
| `feature/settings/impl` | `os_feature_settings_impl_storage_kept` | Originals, searchable text, undo history and voice notes are kept. They are yours, so they are never cleared from here. | Originals, searchable text, versions and voice notes are kept. They are yours, so they are never cleared from here. |
| `feature/settings/impl` | `os_feature_settings_impl_privacy_clear_log` | Clear | Delete activity log |
| `feature/settings/impl` | `os_feature_settings_impl_privacy_allow_downloads` | Allow model downloads | Allow language pack downloads |
| `feature/settings/impl` | `os_feature_settings_impl_privacy_pack_remove` | Remove | Delete |
| `feature/shelves/impl` | `os_feature_shelves_impl_card_gone_message` | It was moved to the trash or removed from this device. | It is in Trash, or was removed from this device. |
| `feature/shelves/impl` | `os_feature_shelves_impl_kit_export_pdf` | Export one PDF | Share one PDF |
| `feature/shelves/impl` | `os_feature_shelves_impl_kit_export_zip` | Export separate files | Share separate files |
| `feature/tools/impl` | `os_feature_tools_impl_group_organize` | Organize | Organise |
| `feature/tools/impl` | `os_feature_tools_impl_tool_export_title` | Share or save | Share |
| `feature/tools/impl` | `os_feature_tools_impl_tool_text_title` | Recognized text | Recognised text |
| `feature/transfer/impl` | `os_feature_transfer_impl_tool_title` | Send to a computer | Share with a computer |
| `feature/transfer/impl` | `os_feature_transfer_impl_empty_title` | Nothing to send yet | Nothing to share yet |
| `feature/transfer/impl` | `os_feature_transfer_impl_share_title` | Send the documents | Share the documents |
| `feature/transfer/impl` | `os_feature_transfer_impl_qr_description` | QR code of the address %1$s | QR and barcode for the address %1$s |
| `feature/transfer/impl` | `os_feature_transfer_impl_end_time_limit` | Stopped after an hour. Start again to send more. | Stopped after an hour. Start again to share more. |
| `feature/viewer/impl` | `os_feature_viewer_impl_annotate_stamp_custom_hint` | You can use {date}, {time}, {datetime}, {author} and {page}. | You can use Date, Time, Date and time, Author and Page. |
| `feature/viewer/impl` | `os_feature_viewer_impl_annotate_exchange_export_xfdf` | Export XFDF | Share XFDF |
| `feature/viewer/impl` | `os_feature_viewer_impl_annotate_exchange_export_fdf` | Export FDF | Share FDF |

## W2: what stays in front, and what moves behind Advanced

This is the table later phases apply (R.5 to R.14). Nothing here moved yet: R.3 is words only. Each Advanced control keeps the
plain name first and the searchable term in brackets, so Settings search still finds the expert term. "Back to the usual
choices" is the one way back on every Advanced page. Advanced is always the last row of its group, with the same icon and
chevron, and its subtitle lists what is inside.

| Screen | Stays in front (everyday) | Behind Advanced (label, searchable term) |
|---|---|---|
| **Share** | Format; Size; Pages; Searchable text | Archive format (PDF/A); Sharpness (300 DPI); Password; Text layer (hOCR, ALTO); Remove hidden details; File name pattern |
| **Make smaller** | Target size | Expert compression: Subset fonts (font subsetting); Object streams (PDF object streams); Picture quality (JPEG quality) |
| **Scanning settings** | Auto-capture; Page size; Colour | Auto-capture window (capture timing); Hands-free page wait (time between pages); Keep session open (camera session); ASN labels (archive serial numbers) |
| **Text recognition** | Languages; Read text after scanning | Recognition engine (OCR engine); Model files (language pack files); hOCR and ALTO export (hOCR, ALTO XML) |
| **Automation** | Allowed apps; Make a new key | Intent names (intent actions); Intent extras (app.openscanner.extra.KEY); The raw key (the key itself) |
| **Backup** | Where; How often; Restore | File format (.osbackup, OpenScanner backup); Encryption details (encryption settings) |
| **Suggestions** | Likely match, and its reason | Scores and matching details (confidence, bit distance) |
| **Form designer** | Fill; Share filled form | Form data in FDF (FDF); Form data in XFDF (XFDF) |

Candidates the board does not list, found while renaming (proposed, not moved; the owner decides): the email subject and body templates in Destinations (template tokens); the Name template in Naming (its tokens); Page workbench stamps (Bates, exhibit, font, margin, opacity, angle).

## Not done, and why

- **Camera "Discard" does not yet name its pages.** The glossary's "Discard 4 pages" needs the count, so it needs a plural key
  and a call site that has the count. The chip in `CameraChrome.kt` reads `os_feature_camera_impl_discard` and has no count in
  scope. R.2 (the confirm sheet) or R.11 (the camera) should add `os_feature_camera_impl_discard_pages` (a plural) and use it.
- **Inbox mode behaviour.** Words only (see Decisions). R.2 changes the behaviour; the subtitle already states the target.
- **Automation extra copy.** The sentence "Send it in the extra app.openscanner.extra.KEY." is behind Advanced by the W2 rule.
  It has no screen yet, so it is not in the app; the Automation Advanced page (R.7 or R.13) should carry it.
- **Privacy activity row title.** It prints the `EgressPurpose` name in sentence case ("Language pack download", "Destination
  upload"). These are readable labels rather than raw ids, so they were left. R.13 can map them to labels when the Settings
  section is rebuilt.
- **Token chips.** The hints that show tokens now list them in words. The chip input that replaces typed braces belongs to the
  naming and template screens (R.13 or the Destinations phase).
- **Roborazzi goldens.** Many screens now show different words. The orchestrator re-records them; no `.png` was changed.
- **Not in this pass:** `core/ui` and `core/designsystem` strings (other agents' files). The glossary scan found nothing in
  them today.

## Wiring for the orchestrator

No edits are needed in files this package does not own, except that the glossary test is new and runs with `check`:

- `tools/konsist/src/test/kotlin/app/openscanner/architecture/GlossaryTest.kt` is new. The Konsist module's test task already
  runs with the repository root as its working directory, which the test relies on.
- No `@Provides`, route, worker or migration is involved.

## Verification notes

- The Gradle test was not run (the rule: no Gradle in this package). The perl mirror of the test's rules over all
  `strings.xml` files gave 3,691 strings and 0 offenders.
- Every `R.string.*` key added by the Kotlin changes was checked against its module's `strings.xml`.
- Line endings: the edited files keep the CRLF working-copy endings; the new test file is LF, like `LayeringTest.kt`.
