# 02 Library home: plan

Board section: `sections/02-library.html` (`#s-library`). Options L1 (Refine), L2 (Bold), L3 (Wild).

## Problem and evidence

Seen live on a 720 x 1600 emulator phone (`today/library.jpg`, `library-scrolled.jpg`, `library-list.jpg`, `sort.jpg`)
and in the critique's P1 ("The Library home buries the library"):

- No document is on the first screen. Before the first of 43 documents: Trash 1 / Import / Tools pills
  (`LibraryActions`, `LibraryScreen.kt:558`), the count line "43 documents · 18 MB on this phone", search, an empty gap,
  the toolbar (`ToolbarRow`, `LibraryParts.kt:117`: "Sort and filter", "Date modified" wrapping onto two lines, an
  unlabelled "+" for New folder, the grid toggle), the half-screen `ContinueCard` (`LibraryScreen.kt:576`), then
  `OutsideRecentSection` (`LibraryScreen.kt:999`) printing "primary:Download/bad.pdf" and "Open it again from the app that sent".
- Folders (`FolderTile`, `LibraryParts.kt:172`) are full-width grey slabs; another screen before documents.
- Scrolled, `OsCollapsedTitleBar` (`core/ui/.../LargeTitle.kt:122`) draws a clear `GlassSurface`, so rows read through
  "Library".
- List thumbnails are about 30dp and mostly white. "rental-form" appears six times; two have the same 14 pages. Nothing
  tells them apart (`Document.cardLine` shows only pages and time).
- Selected sort chips render as heavy black slabs. Loading draws nothing (`state.loading` only blanks the count line).
- The orb sits on the last row with no fade under the dock.

## Shared rules (all three options)

1. **Same name, told apart.** When two or more visible documents share a title, the title dims (`inkFaint`) and the
   line under it shows what differs, in order: the first line of recognised text; else the source app ("From Genius
   Scan", "From Files"); else the day and time. A "3 share this name · Rename" link renames each from its first line
   (one undo for the batch).
   - Data: `Document` has no first line or source. Add `firstLine: String?` (first non-empty OCR line, 48 chars,
     filled when OCR finishes) and `sourceApp: String?` (label of the sending app, captured by the import and
     outside-open paths). Room migration on `OpenScannerDatabase`, a column on the documents table, written by
     `core/data/.../DocumentRepository.kt` and the OCR worker. Duplicate detection is a `groupingBy { title }` in
     `LibraryViewModel` over the shown list, no query.
2. **Loading.** Skeleton stacks in the real grid (two `.skel` sheets leaning with the same tilt seed as the real
   card), chip and strip skeletons. Title and search are live from the first frame. `semantics { liveRegion }`
   announces "Loading your library". New `LibrarySkeleton` composable in `LibraryParts.kt`, shown while
   `state.loading`.
3. **The bar.** `OsCollapsedTitleBar` gains a `solid: Boolean = true` path: paper at 86% under the blur (the board's
   `.cbar`), a hairline under it, and an optional `subtitle` (the group or month in view and its count, taken from
   the first visible group key of the grid state). This fixes Settings and every other user of `LargeTitle.kt` too.
4. **Living stacks, bigger.** Each card uses `PaperStack(tilt = seededTilt(id))` (−2.6° to +2.6° from the id hash) and
   `count = pageCount`. Grid cell minimum 96dp (L1) or 150dp (L2). List rows go to 52dp stacks.
5. **A paper fade under the dock**: a 120dp vertical gradient to `paper` at 92%, so the orb never sits on a row. Belongs
   to the shell (`app/.../shell`) but the library is where it shows; flag to the navigation agent.
6. **Quiet selected chips.** `OsChip(selected = true)` draws raised paper with an `inkFaint` rim, not a black slab and
   not saffron (saffron stays on the orb). Change in `core/designsystem/.../component` chips; check other users.
7. **Outside files** show display names only (`OpenableColumns.DISPLAY_NAME`, fall back to the last path segment
   without "primary:"). "Open it again from the app that sent" becomes "Ask the other app to send it again".

## L1 Refine: same home, ruthless order (Effort M)

Screen by screen:
- **Top**: wide title "Library" with one More button; search with a Sort and filter icon button beside it (label for
  TalkBack: "Sort and filter", with the active count). The count line goes (the "All 43" figure moves into the sort
  sheet header and the More menu).
- **Places row**: one horizontally scrolling chip row: pinned Home tiles (IDs and cards, kits, people, smart folders),
  then folders, then "From other apps 3". Merges `HomeTilesRow` (`HomeTiles.kt:181`), `FolderTile` and
  `OutsideRecentSection` into one `PlacesRow`. Tapping "From other apps" opens a sheet with the outside list.
  New folder moves into the More menu; long-press a folder chip for Rename / Delete folder / Pin.
- **Continue strip**: 62dp card: small stack, "Just scanned · 9:12", title, page count, Continue. Replaces
  `ContinueCard`. Add pages is reached from the review tray Continue opens (and the strip's long-press menu). Shown
  for the newest scan of the day until midnight. `ResumeCard` ("Unfinished scan") uses the same strip shape.
- **Documents**: 3-column grid of leaning stacks with month headings and counts ("Today 3", "This week 35",
  "September 2026 3").
- **Scrolled**: solid bar "Library" with subtitle "This week · 35", Search and More.
- **More menu** (dropdown from the title row): Select, New folder, Import, Trash (with count), Show as a list, Tools
  (if the navigation agent does not give Tools a dock slot).

Components and files: `LibraryScreen.kt` (remove `LibraryActions`, replace `ContinueCard`, `OutsideRecentSection`,
`ToolbarRow`), `LibraryParts.kt` (new `PlacesRow`, `ContinueStrip`, `LibrarySkeleton`; `DocumentCard` second line),
`HomeTiles.kt` (content reused inside `PlacesRow`), `LargeTitle.kt` (solid bar, subtitle), chips in
`core/designsystem`.

Strings: add `os_feature_library_impl_more_menu` "More", `..._places_outside` "From other apps",
`..._same_name` "%1$d share this name", `..._rename_from_text` "Rename", `..._from_app` "From %1$s",
`..._loading` "Loading your library"; rename `..._outside_not_kept` to "Ask the other app to send it again";
`..._continue_eyebrow` becomes "Just scanned · %1$s". Retire `..._tools_action` pill use.

Risks: folder-heavy users get a long sideways row (mitigate: folders past eight collapse into "All folders"). Grid
scroll position restore with the new header items. Roborazzi goldens for Library change.

## L2 Bold: the desk, a contact sheet of real pages (Effort M)

- **Top**: title, Search icon, Library menu icon. One chip row: sort ("Newest"), then type filters with counts (All 43,
  Receipts 9, IDs 4, Letters 12...). Types come from `DocumentType`; tag and colour filters stay in the sort and filter
  sheet (`FilterSheet`, `LibrarySheets.kt:104`).
- **Documents**: 2-column contact sheet, stacks about 150dp wide, grouped by month with counts. Every card's second
  line is its first line of text, so recognition does not depend on the title.
- **Continue**: the newest scan of the day wears a glass "Continue" button on its own stack and "Just scanned · 9:12"
  under its title. No separate card.
- **Scrolled**: the solid bar becomes the month ("October 2026", "Library · 38 of 43"). A glass month rail on the right
  edge jumps by month (`LazyGridState.scrollToItem` on the month header index); hidden under 2 months.
- **Library menu**: a bottom sheet: storage line on top, four tiles (Import, Tools, Trash with count, From other apps),
  Folders list with New folder, then Select and Show as a list. Pinned Home tiles can be added as chips in the filter
  row.

Files: as L1 plus a new `MonthRail` and `LibraryMenuSheet` in `LibrarySheets.kt`; `LibraryViewModel` groups by month
instead of Today / This week / Earlier (keep those three for the first month only, as "Today" and "This week"
headings inside October).

Strings: add `..._library_menu` "Library menu", `..._month_count` "Library · %1$d of %2$d", tile subtitles
("Photos or files", "Merge, convert", "%1$d document" plural, "%1$d files" plural).

Risks: half the density of L1; first line of text needs OCR done (falls back to pages and time). Folders one tap
further away.

## L3 Wild: three piles on a desk (Effort L)

- **Home**: three piles. Today: the newest scan on top of a small pile with Continue and Add pages beside it (this is
  the Continue card). This week: five newest pages fanned like a hand of cards under a big count. Earlier: month spines
  (September 3, August 1, 2025 1).
- **A pile open**: tapping a pile runs the cover-opens transition (the fanned top sheet grows into the bar) into a
  timeline: a vertical spine with day markers, rows with 44dp stacks and three lines (title, first line, source and
  time). Duplicates gather under "3 share this name · Rename". Solid bar with Back, the pile name, count and date
  range.
- **Loading**: ghost piles in the same positions.
- Folders, Import, Trash, Tools and outside files live in the L2 library menu.

Files: new `LibraryDesk.kt` (piles, fan layout with `Modifier.graphicsLayer` rotations, spines), new route
`LibraryPile(range)` in `core:navigation`, reuse the shared-element setup in `motion/Shared.kt`. Search and selection
need to work inside a pile.

Risks: two taps to an older document; new gestures to teach; most screenshot tests; selection across piles is harder.

## Recommendation

**Build L1 now, with two pieces of L2 in it**: the first line of text as the card's second line everywhere, and the
month in the collapsed bar. L1 fixes every point in the critique without new navigation, keeps folders one tap away,
and its parts (solid bar, skeleton, places row, duplicates rule) are the ones L2 and L3 need anyway, so nothing is
thrown away if the owner later wants the desk. L2 is the strongest picture of "documents are the hero" and is a fair
pick if the owner accepts half the density. L3 is a later experiment.

## Build order

1. Solid `OsCollapsedTitleBar` with subtitle (helps every screen).
2. `firstLine` / `sourceApp` columns and the duplicates rule on cards.
3. `LibrarySkeleton`.
4. Header rework: More menu, `PlacesRow`, `ContinueStrip`; remove `LibraryActions` and the outside section.
5. Larger seeded-tilt stacks, quiet selected chips, dock fade.
6. Update Roborazzi goldens and the library UI tests.

## If a top-bar menu holds Trash and Import

In all options Trash, Import, Select, New folder and the list toggle move into the library's own menu. If the
navigation agent puts a global top-bar menu on every tab, Trash and Import move there and the library menu keeps
only Select, New folder and Show as a list (L2's sheet keeps Folders and From other apps). Tools leaves the library
entirely if it gets a dock slot.

## Open questions

1. Is the first line of recognised text acceptable on the home screen for privacy (someone looking over a shoulder)?
   An option: hide it for documents marked sensitive, which already exists as `Document.sensitive`.
2. Should folders stay visible on the home (L1 chips) or move into the menu (L2)?
3. Month headings everywhere, or keep Today and This week before the months?
