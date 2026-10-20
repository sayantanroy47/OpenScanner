# 01 Navigation and structure

Board section: `sections/01-navigation.html` (`#s-nav`). Options N1 (Refine), N2 (Bold), N3 (Wild).

## Problem and evidence

Features grew faster than the map. The critique scores Recognition 2/4 and Minimalism 2/4, and its P1 "Feature sprawl
has broken the information architecture" is mostly a navigation problem.

- Dock: Library | Scan orb (76dp; holding it fans Document, Receipt, ID card, Book, QR code) | Settings.
  `DockDestination` in `core/navigation/src/main/kotlin/app/openscanner/core/navigation/Routes.kt` has three entries;
  the shell draws `Dock` / `DockRail` in `app/src/main/kotlin/app/openscanner/app/shell/OpenScannerShell.kt`.
- Scrolling down tucks both stops into the orb (`tuckWatcher`, idea board 11). From deep in a list, Settings needs a
  scroll back to the top (critique, persona Casey). The tucked orb sits over rows with no scrim.
- The Library title shares its row with Trash N / Import / Tools chips (`LibraryActions`,
  `feature/library/impl/.../LibraryScreen.kt` around line 558). Seven controls come before the first document.
- Tools hub: 58 rows in 8 groups (`feature/tools`), "Scan a document" twice. Expenses, Warranties, Recipes and
  Barcode history are reachable only from there.
- Timeline opens only from inside Search (`SearchEntries.kt` `onOpenTimeline`). The Review inbox opens only from
  Settings, Suggestions (`ShellContributions.kt`, `InboxSettingsSection`) and has no back control.
- IDs and cards (`ShelfRoute`) is a row in the Library; People and Kits hang off it.
- Medium/expanded windows show `DockRail` with the same two stops (`OsWindowLayout.usesRail`).

A "where it lives" table for every top-level thing, per option, is on the board under the before/after map.

## Options

### N1 Refine: One More menu, the same dock (effort S)

What changes
- Library: the title row keeps only an overflow button (More, `morev` icon). Under it: count line, search field,
  filter chips, documents. The three chips go.
- More menu (glass, anchored to the button): Import, Review inbox (with count), Timeline, All tools, divider, Trash
  (with count, always shown). A small ink dot on More while suggestions wait.
- Collapsed title bar: solid paper (raise the `LargeTitle` collapsed alpha, as the critique asks) with Search and
  More as icon buttons.
- Tools: most tools move onto the document (Do more, area 03). The slim hub stays at More, All tools.
- Dock on scroll: still tucks; the stops come back when the list rests for 500 ms or scrolls up. The tucked orb gets
  a soft paper halo so it never sits flat on text.
- Rail: unchanged. On medium/expanded widths More's five items render as inline icon buttons.

Code
- `LibraryScreen.kt`: replace `LibraryActions` with `LibraryTopActions(trashCount, pendingCount, ...)` using
  `OsIconButton` and a glass `DropdownMenu` (new `OsMenu` in `core:designsystem` component).
- `LibraryEntries.kt`: wire `onOpenTimeline = { goTo(TimelineRoute) }`, `onOpenInbox = { goTo(InboxRoute) }`;
  library VM observes `suggestionRepository.observePendingCount()`.
- `OpenScannerShell.kt` `ShellBody`: add an idle timer to the tuck watcher (`LaunchedEffect(scrollTick) { delay(500);
  tucked = false }`).
- `core:ui` `LargeTitle.kt`: collapsed bar background `app` at 86-90 percent.
- Inbox screen: add a back arrow (critique P2, belongs to whichever area owns the inbox).

Strings: `library_more_action` "More", `library_menu_timeline` "Timeline", `library_menu_inbox` "Review inbox",
`library_menu_tools` "All tools". Reuse `library_trash_action` "Trash", `library_import_action` "Import".

Risks: low. Top-level jobs still hide in a menu at the top of the screen.

### N2 Bold: Four stops, Library | Find | orb | Tools | Settings (effort M)

Why each slot
- Library: documents, folders and nothing else. Its home.
- Find: the second most common job after scanning. Search, Timeline (as By month) and IDs and cards (as Show a card)
  are all ways of finding, so they share a stop at thumb height.
- Orb: unchanged in the centre. Tap scans, hold fans the five modes.
- Tools: a slim destination for starting from nothing: Bring in files (Import), Images to PDF, Merge, Convert a file,
  Text grab, Barcode history; Automations (Rules, Recipes, Automation, merged per the critique); Money (Expenses,
  Warranties); the Review inbox; and a search over all tools. What sits inside is area 03's design.
- Settings: stays one tap away because the app lock, backup and privacy controls matter in a privacy-first app.

What changes
- Library: title, count, a Review strip ("3 suggestions to review", only while some wait), filter chips, documents.
  More holds Trash (with count) and Select.
- Find: a top-level screen with no back arrow. Search field, recent searches, Show a card, By month, and action
  matches ("compress" offers Make a PDF smaller). The search shortcut (`OsShortcut.SEARCH`) switches to this tab.
- Dock on scroll: replaces the tuck. The bar slims from 56 to 44dp and its labels fade; all four stops stay tappable.
  Under reduce motion it switches state without animating. This changes signature detail 11, flagged for the owner.
- Rail: four stops and the orb, top to bottom; on expanded widths Find's field also sits above the list pane.

Code
- `Routes.kt`: `DockDestination` gains `FIND(SearchRoute, "nav_find")` and `TOOLS(ToolsRoute, "nav_tools")`;
  `dockDestination(wide)` maps `SearchResultsRoute`, `TimelineRoute`, `ShelfRoute` to FIND and the tool routes to
  TOOLS on wide windows.
- `OpenScannerShell.kt`: `dockVisible` covers four destinations; `Dock` takes a list of stops and draws the
  `four` layout (orb notch centred between stops 2 and 3); `DockRail` likewise; the tuck float becomes a slim float.
- `feature/search/impl`: `SearchScreen` gains a top-level mode (no back), Show a card and By month sections; Timeline
  stays a route opened from a month tile. Action matches read the tool registry titles and keywords
  (`ToolRegistrationTest.kt` shows the registry shape).
- `feature/tools/impl`: hub slimmed and regrouped (area 03); Import and Inbox entries added.
- `LibraryScreen.kt`: `LibraryActions` removed; Review strip composable; More menu with Trash and Select.
- `ShellContributions.kt`: `InboxSettingsSection` keeps the inbox's settings only; the door moves to Tools and the
  Library strip.

Strings: `nav_find` "Find", `nav_tools` "Tools", `library_review_strip` "%d suggestions to review" (plural),
`library_review_strip_sub` "Titles and dates to check", `find_cards_title` "Show a card", `find_months_title`
"By month", `find_actions_title` "Actions match too".

Risks: four stops on a 360dp phone are tight (check at 320dp and at 200 percent font size: labels may need to drop
to icons-only with content descriptions). Dropping the tuck reverses an earlier pick. Find and Tools need loading,
empty and first-run states.

### N3 Wild: The orb is the only door (effort L)

What changes
- No dock. The orb stands alone at the bottom centre. Tap scans, hold fans the modes, swipe up (or tap the grip
  above it) opens a glass command sheet.
- Library: title with a Settings button, count, chips, documents two to a row.
- Command sheet: one field. Empty, it shows Go to chips (Trash 1, Import, Timeline, Review inbox 3, IDs and cards,
  Settings) and recent actions. Typed, it lists actions first, then documents and page text, then single settings.
  Enter runs the top row. Plain phrases become filter chips on the phone ("receipts from March" -> Receipt, March
  2026). Nothing leaves the phone.
- Hint: a glass "Swipe up to find or do" pill for the first week, then a small grip with a dot when suggestions
  wait.
- On scroll: the orb shrinks to 58dp and the grip fades; it never leaves.
- Rail: none. On wide windows the orb sits under the list pane and the sheet opens as a centred palette; Ctrl+K
  (the existing search shortcut) opens it.

Code
- `OpenScannerShell.kt`: remove `Dock`/`DockRail`; `ScanOrb` gains a vertical drag detector and a semantics custom
  action "Find or do"; new `CommandSheet` host.
- New `feature/command` (api/impl) or inside `feature/search/impl`: an `ActionIndex` built from every tool
  contribution plus each `SettingsSection.searchKeywords` (declared today, never read), and a small deterministic
  phrase parser (type words, month names, years) over the existing document search.
- `Routes.kt`: `DockDestination` shrinks to LIBRARY and SCAN; Settings opened from the Library bar.

Strings: `orb_hint` "Swipe up to find or do", `command_hint` "Find a document or do something", group headings
"Do", "Documents", "Settings", `command_goto` "Go to", `a11y_orb_command` "Find or do".

Risks: a gesture is hidden by nature; it needs the hint, the grip, the TalkBack action and Ctrl+K. A swipe up 20dp
above the system gesture area can conflict with Home on gesture navigation (start the drag only inside the orb's
bounds, and keep tap-the-grip). Largest build: a new index across 28 modules.

## Recommendation

N2, with one piece of N3: Find matches actions and settings as well as documents. Four stops put every top-level job
at the thumb, end the three-pill header and the 58-row front door, and give Timeline, IDs and cards and the Review
inbox homes that match what they are for. N3 is the most striking but trades visible structure for a gesture, which
fails Sam and Jordan. N1 is the fallback if the owner wants to keep the tuck.

## Build first

1. The Library header (common to every option): remove `LibraryActions`, add More, solid collapsed bar. S.
2. Back control on the Review inbox. XS.
3. `DockDestination` to four, `Dock` and `DockRail` taking a list, slim-on-scroll. M.
4. Find as a tab (Search top-level mode, By month, Show a card), then action matching from the tool registry. M.
5. Tools slimmed into a destination, together with area 03.

## Open questions for the owner

1. N2 replaces "the dock tucks into the orb" (idea 11) with a dock that slims but stays. Keep the tuck instead?
2. Slot label: "Tools" (familiar) or "Do" (matches the document's Do more)?
3. Should Settings leave the dock for a Library title-bar button, making room for Find without crowding?
