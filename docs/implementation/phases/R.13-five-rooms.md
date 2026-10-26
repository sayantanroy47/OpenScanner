# Phase R.13: Five rooms

Roadmap: [ROADMAP §10a, row R.13](../../ROADMAP.md#10a-milestone-r-one-app). Pick S2 (Bold), plan
[plan/06-settings.md](../../design/explorations/2026-10-redesign/plan/06-settings.md), board
`sections/06-settings.html` (`data-id="S2"`). Decision D13 (five group names). Calls: "Rules in Settings (S2) and automations
(A2)": Automations stay under Tools; Settings › Library and naming keeps a link row.

## What was built

- **Five rooms.** `SettingsGroup` (core/ui): SCANNING, LIBRARY, SENDING, PRIVACY, LOOK. Every `SettingsSection` names its room
  (`group`, required). The root draws five flat tiles (Scanning and Library, Sending and Privacy, Look across the width). Each
  tile's second line is live: the room's sections' `summary()` lines joined with a middle dot.
- **Room page** (`SettingsGroupRoute(groupId, highlightEntryId)`): the wide title, the room's status lines as one sentence
  (Privacy: "Nothing has left this phone since …", from the activity ledger), then each section as a block. Compact windows have
  Back; wide windows show it in the detail pane beside the tiles. Search icon in the page.
- **Search** (`SettingsSearch.kt`, pure): folded text (lower case, accents removed), word-start matching, phrase matching for
  "mobile data", synonyms ("password" to PIN and passphrase, "dark" to Theme, "wifi"/"wireless" to network, "OCR" to text
  recognition, and more). Every word of the query must match. A row's own name ranks above a keyword. Results show their path
  ("Privacy and security › App lock"). "OpenScanner calls these a PIN or a passphrase." appears for "password".
- **Search screen** (`SettingsSearchRoute(query)`): field, results, hint "Also try …", "No setting matches …". A result replaces
  the search on the stack with its room, highlighting the section that holds the row.
- **Row entries.** `SettingEntry(id, title, kind, keywords, subPage)` and `@Composable entries()` on sections. Composable because
  titles are string resources that only the owning module can read.
- **Merges.** Language packs: one list, under Scanning and text (Privacy's copy and its Remove removed). Privacy and security:
  one room, with App lock, Block screenshots and the crash switch in the same room. Crash reports: the switch stays in Privacy;
  Diagnostics keeps its link.
- **Actions out of the list.** Sheets and labels (`SheetsAndLabelsRoute`, screen in `feature/camera/impl/settings`): separator
  sheet and numbered labels leave Scanning, which keeps one link row. "ASN labels" is now "Numbered labels".
- **Defect fixes.** Opaque bar: `OsCollapsedTitleBar` is solid by default (R.1), used by both pages. Backup restored notice:
  padded to the card's 16 dp gutter. Last row clear of the dock: the 148 dp spacer is kept on every page.
- **Summaries (live)**: Look (family and theme mode), Scanning (auto-capture on or off), Scanning and text (text recognition
  on or off), Naming (preset, off, or own template), Privacy and security (ledger sentence) and App lock (on or off),
  Sending and backup (last backup, or the schedule), Library (Suggestions waiting; Versions kept), Sending (copies waiting).

## Old → new row table (as built)

| Today: section › row | New home | Change |
|---|---|---|
| Appearance › Look, Theme, Glass, Reduce motion, Haptics | Look and about › Appearance block | none |
| Performance › tiers | Look and about › Performance block | listed as expert choice |
| About › Version, Source, Licences, Diagnostics | Look and about › About block | links unchanged |
| Scanning › Auto-capture, Shutter sound, timing rows, Continuous, Split, Drop blank, Evidence, Barcode history, Scan icon | Scanning and text › Scanning block | none |
| Scanning › Separator sheet, ASN labels | Scanning and text › Sheets and labels (link) → Sheets and labels screen | action leaves the list; "Numbered labels" |
| Text recognition › Recognise, Read older pages, Only while charging, Languages, Language packs, Mobile data, Install from files | Scanning and text › Text recognition block | one pack list |
| Privacy › Language packs list, Remove | removed here (kept under Scanning and text) | duplicate removed |
| Naming › all rows | Library and naming › Naming block | "{token}" chips: tokens still render as braces in the template field (see not delivered) |
| Suggestions › Open the inbox | Library and naming › Suggestions block | status "N waiting" |
| Rules › Automations link | Library and naming › link to Automations | no change |
| Version history › Keep versions | Library and naming › Versions block | status line |
| Storage › Open the storage manager | Library and naming › Storage block (link) | none |
| Destinations › all rows | Sending and backup › Sending block | status "N waiting, sending or needing you" or "Nothing waiting to be sent" |
| Backup › Back up now, Restore, schedule, folder, passphrase | Sending and backup › Backup block | status: last backup, or the schedule |
| Privacy › Allow language pack downloads, Keep crash reports, Activity, Clear activity | Privacy and security › Privacy block | the clear-activity row asks first (unchanged) |
| Privacy & security › App lock, Timeout, Biometric, Change PIN, Block screenshots | Privacy and security › App lock block | status "App lock is on/off" |
| Managed by your organisation | Privacy and security › block (only when managed) | none |

## Checklist: nothing cut

Every row above stays reachable: the room page, the search, or the link it names. Nothing was removed except the duplicate pack
list in Privacy, which Scanning and text keeps.

## Tests

- `feature/settings/impl`: `SettingsSearchTest` (synonyms, accents, prefixes, phrase, ranking, every row findable by its own title,
  synonym line, fold). Screenshot tests updated to the new signatures and `group`.
- `app`: `SettingsSectionsTest` gains the room assignment test (each section in its room, every room non-empty) and calls
  `entries()` and `summary()` when rendering.
- `core/navigation`: `ListDetailTest` asserts the group route is a detail route, and search is not.

## Not delivered (and why)

- **Advanced rows per room.** The W2 table's Advanced rows are not split out: the timing and evidence controls stay in their
  sections on the room page. Splitting needs a sub-page per room; not built this pass.
- **Row-level highlight.** The highlight lights the section block that holds the row, not the row. Rows live inside each
  section's own `OsSettingsSectionFrame`; a row highlight needs a `highlightEntryId` parameter in every section's Content.
- **Switches flip in place in search results.** Results open their room, as the brief allows for the first pass.
- **Network page merge.** Wi-Fi only and Only while charging stay in Sending (Destinations). Download on mobile data stays in
  Languages. The one Network page that composes slices from three modules was not built: it needs the sendto and document view
  models to expose their slices, which are not in this package's files.
- **Look preview.** The Look tile previews the four looks: not drawn; the tile shows the name and mode.
- **Template chips.** Naming's `{token}` chips still show braces; the chip input belongs with the naming screen (R.3 note).
- **Storage summary.** The Library tile shows no storage size (needs a byte formatter in the settings module).
- **Find.** `FindCandidates` opens the section's room. Find cannot read row entries (they are composable), so row-level Find
  results come from Settings search only.
- **Sheets link in Find/search.** The Scanning room's Sheets row is searchable; its result opens the room, not the screen.

## Wiring for the orchestrator

1. `core/navigation/.../EntryInstaller.kt`, in `AppRouteSerializers`, add:
   `subclass(SettingsGroupRoute::class)`, `subclass(SettingsSearchRoute::class)`, `subclass(SheetsAndLabelsRoute::class)`.
2. `core/navigation/.../Routes.kt` (R4 owns it): `DockDestination.forRoute` or `dockSubStop` should map `SettingsGroupRoute` and
   `SettingsSearchRoute` to `DockDestination.SETTINGS`, so the dock highlights Settings on a compact window while a room is open.
   Without it, a room on a phone highlights no stop.
3. `app/src/main/.../MainActivity.kt` line 282 pushes `SettingsSectionRoute("app_lock")`. It still works (the old entry is kept),
   but it can become `SettingsGroupRoute("PRIVACY", highlightEntryId = "applock.lock")` once wiring 1 is in.
4. No new `@Provides`, worker or migration. `SettingsEntries` and `SheetsEntries` are contributed through Metro.
5. Goldens: the settings and window screenshot baselines change; re-record them.

## Symbols I was unsure of

- `BringIntoViewRequester` / `bringIntoViewRequester` (foundation.relocation): assumed present in the Compose BOM in use.
- `animateColorAsState(targetValue, label = …)`: standard signature, not compiled.
- `AppNavigator.replaceTop`, `current`: used as the existing navigator exposes them.
- `OsTextField` `label` parameter order: taken from the signature in `TextFields.kt`.

## R13b: finishing Settings (what the R13 "Not delivered" list became)

Not compiled: Gradle was not run (hard rule). The orchestrator's serial build is the first check.

### Built

- **Row-level highlight.** `SettingsSection.Content(modifier, highlightEntryId)` (abstract) and `AdvancedContent(modifier, highlightEntryId)`
  (default empty). Each row applies `Modifier.settingsRowHighlight(entryId, highlightEntryId)` (core/ui). A room page provides a
  `SettingsHighlight` through `LocalSettingsHighlight` per section block; a block lights as a whole only when no row of it answered the
  search (`SettingsSectionBlock`, `SettingsGroupScreen.kt`).
- **Advanced rows.** `SettingEntry.advanced`. A room with expert rows ends with one `AdvancedRow` (W2) that opens
  `SettingsAdvancedRoute(groupId, highlightEntryId)` (`SettingsAdvancedScreen`, an `AdvancedScreen` with one heading per section).
  Rows: Scanning › Timing, Evidence, Barcode history, Scan icon; Look › Glass, Performance; Sending › Automation apps (link to
  `AutomationOtherAppsRoute`); Scanning › Languages › install from files and folder; Library › the naming template and "Use the default
  template".
- **Network page.** `SettingsNetworkRoute(highlightEntryId)` (`SettingsNetworkScreen`) composes every `NetworkSlice` contributed through
  Metro (`Set<NetworkSlice>`, `@ContributesIntoSet`), in order: language pack downloads (Privacy), cloud sends Wi-Fi only and only while
  charging (Sending, `SendToNetworkSlice`), download on mobile data (Scanning, `DocumentNetworkSlice`). A slice with no rows (the
  `fossOffline` build, no INTERNET permission) is not drawn at all, so no empty heading shows. The old places show one read-only line
  each and open the page: Privacy "Network", Sending "Network", Languages "Mobile data".
- **Crash reports.** Privacy › "Keep crash reports on this phone" (switch) and "A crash report is saved" (link) to `CrashReportRoute`,
  where Read, Share and Delete (with confirm) already live. Diagnostics keeps its link.
- **Backup.** Sending › Backup is one status row, "Last backup …", opening `BackupRoute`. Back up now and Restore sit on the Backup
  screen (never under the orb).
- **Naming tokens as chips.** `core/ui/SettingsTokens.kt`: `TemplateTokens` (parse, format, `repairEdit`), `TemplateTokenField`,
  `TemplateTokenChips`. The naming template (Library › Advanced) and the email subject and body (Sending › Email) show labelled chips
  ("Title", "Date", "Issuer", "First line", "Type", "Counter"; email: "Time", "Pages"). Stored text keeps its braces. A backspace into a
  chip removes the chip. Pure rules tested in `core/ui/src/test/.../TemplateTokensTest.kt`.
- **Live status.** Library's status line is the storage size ("612 MB in use", `StorageSection.summary`, read with
  `StorageRepository.usage()`). Look and about previews the four looks as small paper cards (`LookPreviews`, `SettingsScreen.kt`).
- **Clear recent apps.** Sending row calling `RecentShareControl.clear()` (through `RecentAppsSettingsViewModel`, key "recent-apps").
- **Search.** A result opens its page: the room, the room's Advanced page for an expert row, or the Network page for a slice row
  (`SettingsSearchPage`). Slice rows are searchable (`NetworkSlice.entries()`).

### Old to new (this pass)

| Was | Now |
|---|---|
| Privacy › Allow language pack downloads | Network page, "Language packs" (Privacy keeps a link line) |
| Sending › Wi-Fi only, Only while charging | Network page, "Cloud sends" (Sending keeps a link line) |
| Languages › Download on mobile data | Network page, "Mobile data" (Languages keeps a link line) |
| Languages › Install from files / folder | Languages › Advanced (`AdvancedContent`) |
| Scanning › Timing, Evidence, Barcode history, Scan icon | Scanning › Advanced |
| Appearance › Glass; Performance | Look › Advanced |
| Naming › template and default | Library › Advanced; presets and example stay on the page |
| Automation apps (link in Sending) | Sending › Advanced |
| Backup › Back up now, Restore, and the list | Backup screen; one status row on the room |
| Privacy › crash switch (only) | switch plus a link to the saved report |
| Storage (no size) | Library status line shows the size |

### Checklist: nothing cut

Every row listed above stays reachable: on the room page, on its Advanced page, on the Network page, or behind the link line that names
it. Nothing was removed.

### Tests

- `core/ui`: `TemplateTokensTest` (parse with known/unknown/broken braces, case, format round-trip, backspace into a chip, typed letter in
  a chip, untouched edit, replacement over a chip).
- `feature/settings/impl`: `SettingsSearchTest` fixture id now `sendto.wifi_only` (matches the slice's id). Screenshot fakes take the new
  `Content` signature. `NamingSettingsContent` callers compile through a defaulted parameter.
- `app`: `SettingsSectionsTest` calls `Content(Modifier, null)` and `AdvancedContent(Modifier, null)`.
- Helper-owned tests updated: `VersionRetentionSectionScreenshotTest`, `DestinationsSectionScreenshotTest` (new `Content` signature).

### Not delivered (and why)

- **"Back to the usual choices"** (W2) on Advanced pages: it would need every expert control to know its default and reset it. Not built.
- **Switches flipped in place in search results.** A result opens its page with the row lit instead, as in R13.
- **Find** still reads sections only (row entries are composable). Row results come from Settings search.
- **Barcode history row** does not open `BarcodeHistoryRoute`; it is a switch, as before.
- **Sheets link in search** opens the Scanning room, not the Sheets and labels screen.
- **Goldens** are not re-recorded (no build).

### Wiring for the orchestrator

1. `core/navigation/.../EntryInstaller.kt`, `AppRouteSerializers`: add `subclass(SettingsAdvancedRoute::class)` and
   `subclass(SettingsNetworkRoute::class)` (R13 already listed SettingsGroupRoute, SettingsSearchRoute, SheetsAndLabelsRoute).
2. `core/navigation/.../Routes.kt` (R4): `DockDestination.forRoute` and `dockSubStop` map `SettingsAdvancedRoute` and
   `SettingsNetworkRoute` to `DockDestination.SETTINGS`, as for the group route.
3. Metro: `SettingsEntries` injects `Set<NetworkSlice>`. Confirm the graph provides it (contributions: `PrivacyNetworkSlice` in
   feature/settings, `SendToNetworkSlice` in feature/sendto, `DocumentNetworkSlice` in feature/document). `RecentAppsSettingsViewModel`
   needs a `RecentShareControl` binding in the graph (check; if missing, add the `@Provides` in `AppGraph`).
4. `ShellContributions.settingsSectionsOf` (done in this pass): `RecognitionSection(onOpenNetwork)`, `DestinationsSection(onOpenNetwork,
   onOpenAutomationApps)`, `BackupSection(onOpenBackup)`, `PrivacySection(onOpenNetwork, onOpenCrashReports)`,
   `StorageSection(usageBytes = { container.storageRepository.usage().totalBytes })`.
5. Goldens: the settings screenshots change; re-record.

### Symbols I was unsure of

- `withFrameNanos` (compose runtime) in `SettingsSectionBlock`.
- `produceState<Long?>(initialValue = null)` in `StorageSection.summary`.
- Metro `Set<NetworkSlice>` injection into a class (the pattern follows `List<SettingsSection>`, which AppGraph provides).
- `SpanStyle(background = …)` in `TemplateTokenVisual` (the Compose BOM is recent; expected to exist).
- `EgressPermissions.isDeclared` read in the slices' `entries()` (a composable call reading a static).
