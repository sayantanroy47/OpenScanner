# 06 Settings: plan

Board section: `sections/06-settings.html` (`#s-settings`). Options S1 (Refine), S2 (Bold), S3 (Wild).

## Problem and evidence

- **One page, 16 sections, about 130 controls, no search.** `settingsSectionsOf()` in
  `app/src/main/kotlin/app/openscanner/app/shell/ShellContributions.kt:125-168` registers Appearance, Scanning,
  Text recognition, Naming, Suggestions, Rules, Destinations, Backup, Managed by your organisation (conditional), Privacy,
  Automation, Privacy & security, Performance, Storage, Version history and About. `SettingsScreen.kt`
  (`feature/settings/impl`) sorts them by `order` and renders every one in one `verticalScroll` column on a compact window.
- **Search is declared and never used.** Every section sets `searchKeywords` (`core/ui/.../SettingsSection.kt`, "v1.1+");
  nothing reads them.
- **Duplicates.** Network consent sits in four places (Privacy "Allow model downloads", Text recognition "Download on
  mobile data", Destinations "Wi-Fi only" and "Only while charging"). Language packs are listed in Text recognition and
  again in Privacy (with Remove in both). Crash reports appear in Privacy (Keep crash reports), as a crash row, and
  through About › Diagnostics. "Privacy" (210) and "Privacy & security" (220) are adjacent sections. "Only while
  charging" is the label of two different switches (background reading, cloud sends).
- **Actions mixed into preferences.** Back up now, Restore from a backup, print Separator sheet, print ASN labels, New
  rule and Rule log, Open the inbox, Open the Sending list, Open the storage manager, Copy key and Make a new key, Clear
  (ledger), Remove (pack), Export network log.
- **Seen live** (`today/settings.jpg`): the collapsed glass bar lets "Use {title}, {date}, {pages}, {type} or {counter}
  in the subject or body" read through it; the Backup restored-notice text touches its card edge; the dock's orb covers
  "Restore from a backup".
- **Jargon on the surface.** Raw `{title}` braces (email and naming), "ASN labels", "Send it in the extra
  app.openscanner.extra.KEY", "Inbox mode" (which trashes originals with no confirm), "Auto-capture window", "Keep
  session open" and "Hands-free page wait" as three unexplained timers.

## The new information architecture (shared by S1 and S2; S3 re-labels it as questions)

Five groups, from the critique: **1 Scanning and text, 2 Library and naming, 3 Sending and backup, 4 Privacy and
security, 5 Look and about.** Every group has at most one "Advanced" row for expert controls. Actions that start work
open their own screens and are linked from a status row.

| # | Group | Pages inside | S3 question |
|---|---|---|---|
| 1 | Scanning and text | Camera rows (top), Text recognition, Languages, Paper stacks, Advanced (Timing, Evidence, Barcode history, Scan icon) | What happens when I scan? |
| 2 | Library and naming | Names, Suggestions, Rules, Versions, Storage | What are documents called? (Names, Rules, Suggestions); How much room does it take? (Storage, Versions) |
| 3 | Sending and backup | Auto-export, Accounts, Email, Profiles, Backup, Advanced (Automation apps) | Where do documents go? / What if I lose this phone? |
| 4 | Privacy and security | Network (all consents), Network activity, App lock, Block screenshots, Crash reports, Managed by your organisation | What can leave this phone? / Who can open OpenScanner? |
| 5 | Look and about | Look, Theme, Reduce motion, Haptics, Advanced (Glass, Performance), About (Version, Source code, Licences, Diagnostics) | How should it look and feel? / About this app |

Moved out of the settings list (each still reachable from its group, and by search): Back up now and Restore (Backup
screen, `BackupRoute`), Sheets and labels (new screen for the separator sheet and numbered labels), Rule log
(`RuleLogRoute`, from the Rules page overflow), Sending list (`SendingRoute`, also from the Library overflow), Review
inbox (`InboxRoute`, also from the Library), Storage manager (`StorageRoute`), Automation key actions (Automation apps
page).

## Full row-by-row mapping, old to new

Columns: today's section and row; new home in S1/S2 (group › page › row); S3 question; change. "Top" means the row
sits on the group page itself (S2) or in the group's block on the one page (S1).

| Today: section › row | New home (S1/S2) | S3 question | Change |
|---|---|---|---|
| Scanning › Auto-capture | 1 › top › Auto-capture | Scan | none |
| Scanning › Shutter sound | 1 › top › Shutter sound | Scan | none |
| Scanning › Continuous mode | 1 › top › Continuous mode | Scan | S3 folds it into the "Take the page" choice |
| Scanning › Auto-capture window (stepper) | 1 › Advanced › Timing | Scan | one-line example under each timer |
| Scanning › Keep session open (stepper) | 1 › Advanced › Timing | Scan | renamed "Keep the camera open after the last page" |
| Scanning › Hands-free page wait (stepper) | 1 › Advanced › Timing | Scan | subtitle keeps "in book modes" |
| Scanning › Split at separator sheets | 1 › Paper stacks | Scan | none |
| Scanning › Drop blank backs | 1 › Paper stacks | Scan | none |
| Scanning › Separator sheet (print) | Sheets and labels screen, linked from 1 › Paper stacks | Scan | action leaves the list |
| Scanning › ASN labels (print) | Sheets and labels screen | Scan | renamed "Numbered labels"; "ASN" in its help line |
| Scanning › Stamp evidence pages | 1 › Advanced › Evidence | Scan | none |
| Scanning › Barcode history (switch) | 1 › Advanced › Barcode history | Scan | row also opens `BarcodeHistoryRoute` |
| Scanning › Scan icon | 1 › Advanced › Scan icon | Look and feel | none |
| Text recognition › Recognise text | 1 › Text recognition | Scan | top row shows "On · English, Hindi" |
| Text recognition › Read older pages in the background | 1 › Text recognition | Scan | none |
| Text recognition › Only while charging (backfill) | 1 › Text recognition | Scan | renamed "Read older pages only while charging" |
| Text recognition › Languages (From your phone + chips) | 1 › Languages | Scan | none |
| Text recognition › Language packs x10 scripts (Download, Retry, Remove) | 1 › Languages | Scan | the only pack list; Remove asks first |
| Text recognition › Download on mobile data | 4 › Network (shown read-only on 1 › Languages with a link) | Leave this phone | one home for consent |
| Text recognition › Install from files | 1 › Languages › Advanced | Scan | none |
| Text recognition › Install from a folder | 1 › Languages › Advanced | Scan | none |
| Naming › Name documents when saved | 2 › Names | Called | none |
| Naming › 4 presets | 2 › Names | Called | preview line kept |
| Naming › Template field and tokens | 2 › Names › Advanced | Called | braces hidden behind labelled chips ("Date", "Issuer", "Title", "First line", "Type", "Counter") |
| Naming › Use the default template | 2 › Names › Advanced | Called | none |
| Suggestions › Open the inbox | 2 › Suggestions (status "3 waiting") → `InboxRoute` | Called | also on the Library |
| Rules › list (on/off, reorder, edit, delete) | 2 › Rules page | Called | Delete gets undo (critique P1); coordinate with the Automations area |
| Rules › New rule | 2 › Rules page | Called | none |
| Rules › Rule log | Rules page overflow → `RuleLogRoute` | Called | action leaves the list |
| Destinations › Export finished documents | 3 › Auto-export | Go | none |
| Destinations › Folder | 3 › Auto-export | Go | none |
| Destinations › Inbox mode | 3 › Auto-export | Go | renamed "Move to the trash after export"; turning it on asks first |
| Destinations › Format | 3 › Auto-export | Go | none |
| Destinations › Accounts (up to 11: Connect, Disconnect, SharePoint library, OneNote section) | 3 › Accounts | Go | none |
| Destinations › Wi-Fi only | 4 › Network › Cloud sends | Leave this phone | one home for consent; 3 › Accounts shows a read-only line |
| Destinations › Only while charging | 4 › Network › Cloud sends | Leave this phone | none |
| Destinations › Email: Default recipient, My own address | 3 › Email | Go | none |
| Destinations › Email: Subject, Body, token line | 3 › Email | Go | token line becomes insert chips; fixes the read-through seen live |
| Destinations › Profiles (list, Add a profile) | 3 › Profiles | Go | none |
| Destinations › Open the Sending list | 3 status row "Sending · 0 waiting" → `SendingRoute` | Go | also on the Library overflow |
| Backup › restored / rolled back / failed notice | 3 › Backup, top, padded | Lose | fixes the edge-touching notice |
| Backup › Back up now | 3 › Backup, primary button | Lose | out of the list |
| Backup › Restore from a backup | 3 › Backup, secondary button | Lose | out of the list; never under the orb |
| Backup › Scheduled backups Off/Daily/Weekly | 3 › Backup | Lose | none |
| Backup › Where they go | 3 › Backup | Lose | none |
| Backup › Backup passphrase, Change | 3 › Backup | Lose | none |
| Backup › Last backup | 3 › Backup, and the group's status line | Lose | none |
| Appearance › Look (4 swatches) | 5 › top | Look | none |
| Appearance › Theme System/Dark/Light | 5 › top | Look | none |
| Appearance › Glass Auto/Full/Reduced/Frosted | 5 › Advanced | Look | none |
| Appearance › Reduce motion | 5 › top | Look | none |
| Appearance › Haptics | 5 › top | Look | none |
| Managed by your organisation (conditional) | 4 › top banner → its page | Leave this phone | none |
| Managed › Export network log | 4 › Managed page | Leave this phone | none |
| Privacy › headline ("This build cannot reach the network…") | 4 › Network, header sentence | Leave this phone | S2/S3: written from the ledger |
| Privacy › Allow model downloads | 4 › Network › Language pack downloads | Leave this phone | none |
| Privacy › Keep crash reports | 4 › Crash reports | Who can open (S3: "If it closes unexpectedly") | one home |
| Privacy › crash report row (Read, Share, Delete) | 4 › Crash reports → `CrashReportRoute` | same | Delete asks first |
| Privacy › Activity ledger, Refresh | 4 › Network activity | Leave this phone | none |
| Privacy › Activity Clear | 4 › Network activity | Leave this phone | asks first |
| Privacy › Language packs list, Remove | merged into 1 › Languages | Scan | duplicate removed; 4 › Network links to it |
| Privacy & security › App lock | 4 › App lock | Who can open | S2: top row on its own page |
| Privacy & security › Lock after (5 chips) | 4 › App lock | Who can open | chips at 48dp |
| Privacy & security › Unlock with biometrics | 4 › App lock | Who can open | none |
| Privacy & security › Change PIN | 4 › App lock | Who can open | none |
| Privacy & security › Block screenshots | 4 › top | Who can open | none |
| Storage › Open the storage manager | 2 › Storage status row "612 MB" → `StorageRoute` | Room | none |
| Version history › Keep versions chips, age note | 2 › Versions | Room | none |
| Automation › Allow automation apps | 3 › Advanced › Automation apps | Go | none |
| Automation › Automation key, Copy key | 3 › Advanced › Automation apps | Go | extra name moves to a help line |
| Automation › Make a new key | 3 › Advanced › Automation apps | Go | asks first |
| Automation › Send events to (Tasker, MacroDroid, Automate) | 3 › Advanced › Automation apps | Go | none |
| Automation › Include recognised text | 3 › Advanced › Automation apps | Go | none |
| Automation › Output folder, Choose, Clear | 3 › Advanced › Automation apps | Go | none |
| Performance › Automatic/Lite/Standard/Full | 5 › Advanced | Look | none |
| About › Version, Source code, Licences | 5 › About | About | none |
| About › Diagnostics | 5 › About → `DiagnosticsRoute` | About | links to 4 › Crash reports |

Nothing is cut. Three duplicates merge (language packs, network consent, crash reports); two sections join
(Privacy + Privacy & security).

## Shared foundation (all options): row-level search

- `core/ui/.../SettingsSection.kt`: add `val group: SettingsGroup` (new enum, five values) and
  `val entries: List<SettingEntry>` where `SettingEntry(id, titleRes, pathRes, keywords, kind)`; keep
  `searchKeywords` as the section-level fallback. Add `@Composable fun summary(): String?` for the status line.
- New `feature/settings/impl/SettingsSearch.kt`: a pure matcher (lower-case, accent-folded, prefix and synonym match:
  "password" → PIN/passphrase, "dark" → Theme/Lamplight/Ink, "wifi"/"wireless"/"mobile data" → network rows, "OCR" →
  Text recognition) with JVM tests. Results open the section with `highlightEntryId`, scrolled to the row.
- `core/navigation/.../Routes.kt`: `SettingsGroupRoute(groupId)` (S2/S3); `SettingsSectionRoute` gains an optional
  `entryId`. `ListDetail.kt` `isDetailRoute` accepts the group route.
- New `NetworkSection` (`feature/settings/impl`) composed of contributed slices: sendto's Wi-Fi/charging, document's
  mobile data, privacy's downloads. Each module keeps owning its preference (ADR-0014 "add, don't edit").
- `core/ui/LargeTitle.kt` `OsCollapsedTitleBar`: an opaque paper fill (86% paper plus blur) and hairline, so text
  never reads through (the same fix the Library needs).
- Settings page bottom padding stays 148dp; add a bottom fade under the dock.

## Options

### S1 Refine: five groups on one page, search at the top (Effort M)

- **Root:** big title, search field, five jump chips, then five headed groups (paper-cut spot icon per heading, idea
  04) with about 30 rows total. Each row's subtitle is its state. One "Advanced" row per group.
- **Collapsed:** title and jump chips ride in the opaque bar; the current group's chip is marked.
- **Search:** results with path lines; switches flip in place; screens (Sending list, Storage manager) also appear.
- Components: `OsLargeTitle`, `OsCollapsedTitleBar`, `OsListRow`, `OsSwitchRow`, `OsChip` (raise to 48dp touch),
  `PaperCutIcon`, new `OsSearchField` if none exists. Files: `SettingsScreen.kt`, every `*Section.kt` listed above,
  `ShellContributions.kt` (group order).
- Strings added: `os_feature_settings_impl_search_hint` "Search settings", `_group_scanning` "Scanning and text",
  `_group_library` "Library and naming", `_group_sending` "Sending and backup", `_group_privacy` "Privacy and security",
  `_group_look` "Look and about", `_advanced` "Advanced", `_search_count` "%1$d settings and %2$d screens",
  `_search_none` "No setting matches "%1$s"", `os_feature_camera_impl_paper_stacks_title` "Paper stacks",
  `os_feature_camera_impl_sheets_title` "Sheets and labels", `os_feature_camera_impl_numbered_labels` "Numbered labels".
  Renamed: `os_feature_sendto_impl_inbox_title` → "Move to the trash after export";
  `os_feature_document_impl_backfill_charging_title` → "Read older pages only while charging";
  `os_feature_camera_impl_continuation_window_title` → "Keep the camera open after the last page".
- Risks: one page is still long on small phones; `LazyColumn` migration needed for jump-to-group scrolling.

### S2 Bold: five rooms with a status line (Effort M to L)

- **Root:** title, "Search every setting", five tiles in a 2-column grid (Look and about spans the width and previews
  the four looks); each tile's second line is live state; a footer line "Nothing leaves this phone unless you share it."
- **Group page** (`SettingsGroupRoute`): wide title, a plain status sentence (Privacy: from `EgressAuditLog`), then
  headed blocks ("What may use the network", "Who can open it", "If the app closes unexpectedly"). Search icon in the top
  bar.
- **Search:** synonyms explained in a line ("OpenScanner calls these a PIN or a passphrase"); path includes the profile
  name for profile-level rows.
- Wide windows: tiles become the list pane, a group opens in the detail pane (existing FR-UX-008 plumbing).
- Additional work: `summary()` per section (live flows: lock state, last backup, ledger counts, connected accounts),
  `SettingsGroupScreen.kt`, `SettingsTile` composable (flat `OsCard`, not glass: glass stays on floating things).
- Strings added (on top of S1's): `_privacy_status_quiet` "Nothing has left this phone since %1$s.",
  `_privacy_status_downloads` "%1$d language packs were downloaded in %2$s.", `_net_heading` "What may use the network",
  `_lock_heading` "Who can open it", `_crash_heading` "If the app closes unexpectedly", `_search_synonym` "OpenScanner
  calls these %1$s.", `_footer` "Nothing leaves this phone unless you share it.", tile summaries per group.
- Risks: status lines must stay true (no stale cache) and cheap to compute on open; one extra tap to any switch.

### S3 Wild: settings that answer questions (Effort L)

- **Root:** "This phone" card (documents and size, sent this month, how it opens), then seven questions, each with
  today's answer as its subtitle.
- **Answer page:** sentences whose underlined words are controls; a tap opens a short sheet of choices that keeps the
  old setting's name in small type ("Auto-capture", "Continuous mode"). A list icon swaps to ordinary rows (required for
  TalkBack and experts).
- **Search:** plain requests ("stop using mobile data") return answer cards you can edit in place, plus "Show as a list
  of settings".
- Additional work: a sentence-template system (`SettingSentence` with typed slots), a token chip composable with
  `Role.Button` and full-sentence content descriptions, per-locale grammar review.
- Risks: localisation (word order, plurals, gender) is the big one; it doubles the copy to maintain; harder to add a
  new setting without a writer.

## Recommendation

**S2**, built on the shared search foundation. It answers the critique's question "what would Settings look like if it
had to fit on two screens?" literally, it reuses the list and detail panes the app already has, and the status lines
turn the privacy promise into something visible on the first screen. Borrow two things: S1's opaque collapsed bar and
bottom fade (they fix the live bugs whichever option ships), and S3's "This phone" sentence as the head of the Privacy
page (already shown in S2's second phone).

## What to build first

1. Row-level search (`SettingEntry`, matcher, results screen, scroll-to-row highlight). It helps every option and
   ships alone.
2. Merge the duplicates: one Languages page, one Network page, one Crash reports home, Privacy + Privacy & security.
3. Move the actions out (Backup screen buttons, Sheets and labels, Rule log, Sending list, inbox) and fix the three
   live defects (opaque bar, padded notice, last row clear of the orb).
4. Then the S2 root: group route, tiles and summaries.

## Open questions for the owner

1. Should Automation apps (Tasker and friends) live in Sending and backup › Advanced, or move with Rules and Recipes
   into the single "Automations" area another agent is proposing?
2. Is the Sending list a Library thing (overflow and a badge) or a Settings thing? The plan puts it on the Library and
   keeps a status row here.
3. Is "Look and about" acceptable as a group name, or would you rather see "Appearance" with About as a plain row at
   the bottom of the root?
