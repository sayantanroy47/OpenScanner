# 04 Document and Share

Board section: `sections/04-document.html` (`#s-document`). Two option groups: D1 to D3 for the document screen,
H1 and H2 for the share sheet.

## Problem and evidence

Sources: `today/document.jpg`, `today/selection.jpg`, `today/share.jpg`, the 2026-10-19 critique (P-items "Document
screen" and "Share sheet", Consistency score 1), and the code:
`feature/document/impl/src/main/kotlin/app/openscanner/feature/document/impl/DocumentScreen.kt` (1819 lines) and
`feature/sendto/impl/src/main/kotlin/app/openscanner/feature/sendto/impl/ShareScreen.kt` (1069 lines).

- Top bar mixes a back icon, the text buttons "Details" and "Edit", and an overflow (`cd_tools`, "Tools for this
  document") fed by `DocumentToolMenu`.
- Duplicates: Edit x3 (top bar, `DocumentActionDock`, double-tap in `PageCell`), Delete x3 (dock, `DetailsContent`
  "Delete document", `SelectionBar`), Rename x2 (title tap, Details header).
- `SelectionBar`: X, a bare count, then chips Rotate / Duplicate / Move / Stitch / ID photo / Remove glare in a row;
  the Delete icon is pushed off-screen.
- `DetailsContent`: Source and Type print enum ids; "Undo history", "Renders and thumbnails", "Serial number" (ASN)
  on the primary surface; about 8 actions (Rename, Fields, Notes, Insert from file, Split, Merge, Delete...).
- `AddPageCell` draws its dashed border with `Color.Gray.copy(alpha = 0.6f)` (line ~1112), which breaks dark mode.
- No loading state for the page grid; meta line shows "0 KB" while sizes are unknown.
- Dock primary Share is a muted brown; Review's primary is saffron (two accent tones).
- `ShareScreen`: `FormatRow` up to 14 chips at 40dp, `SizeTargetRow` presets, `RangeRow`, `ShareSafeSection`,
  `MoreOptions`, then Save to device, Print, Change save folder, Run a recipe, and a muted "Share to an app". The golden
  shows the second chip row colliding with "Save to device".
- Verbs drift: Share, Share to an app, Share or send, Send to, Save to device, Export.

## Shared decisions (apply whatever option is picked)

| Action | One home |
|---|---|
| Edit | "Edit" in the floating bar; double-tap stays as a shortcut |
| Delete document | Overflow, then undo snackbar (existing `trashWithUndo`) |
| Delete pages | Selection bar, last tool, always visible |
| Rename | Tap the title; a pen icon shows it is editable |
| Details | Info icon (D1, D3) or pull-up sheet (D2), plain words, ids behind "Advanced" |
| Tools | "Do more" in the bar: today's `DocumentToolMenu` list, ranked by document kind (area 05 owns the ranking) |
| Copy text | "Text" in the bar opens the page text with Copy all |
| Outbound | **Share** (any app or saved place), **Save to phone**, **Print**. "Sending" stays the queue's name |

Fixes that ship with any option: replace `Color.Gray` with `OsTheme` ink at low alpha; a skeleton cell for pages still
rendering; hide the size until it is known instead of "0 KB"; Share uses the saffron primary (`OsButton` primary).

## Options: document screen

### D1 Refine: One bar, one home for each action (effort S to M)

- Top bar: back, search in document, info (Details), overflow (Rename, Add pages, Move to folder, Notes and links,
  Delete). Title with a pen icon; meta line; chips shortened to "Searchable", "Evidence", "Table".
- Grid: `GridCells.Fixed(PAGE_COLUMNS)` from 4 to 3; skeleton cell; tokenised add tile "Add pages".
- `DocumentActionDock`: Share (saffron primary), Edit, Text, Do more. Delete leaves the dock.
- `SelectionBar`: X, "2 selected", Select all; a floating glass bar Rotate, Move, Duplicate, More, Delete. More holds
  Stitch pages, ID photo, Remove glare (and future page tools).
- Details sheet keeps its place but is rewritten in plain words (see D2's rows) with ids and storage behind Advanced.
- Files: `DocumentScreen.kt` (`DocumentScreen`, `SelectionBar`, `AddPageCell`, `DocumentActionDock`, `DetailsContent`),
  `DocumentToolMenu.kt` (menu now opened from "Do more").
- Strings: add `selected_count` (plural "%d selected"), `select_all`, `action_text` ("Text"), `action_do_more`
  ("Do more"), `add_pages` ("Add pages"), `cd_details` ("Details"), `cd_more` ("More"), `more_page_tools` ("More");
  rename `searchable` stays, `verify_open` chip label to "Evidence", `table_open` chip label to "Table";
  remove the top-bar `os_feature_document_impl_action_edit` usage.
- Risks: low. The Roborazzi goldens for document and selection need regenerating.

### D2 Bold: The pages are the screen (effort L)

- New default view: a `HorizontalPager` of pages at near full width; next page peeks at the edge; pinch to zoom
  reuses the page viewer's zoom. Filmstrip `LazyRow` below (hold to reorder or select). A grid icon toggles to D1's grid.
- A pull-up sheet (`BottomSheetScaffold`, peek about 64dp) with tabs Text, Details, To do. Text merges `PageTextCard`
  and the viewer's text; Details is `DetailsContent` in plain words ("What it is: An invoice, 6 pages", "Scanned: With
  the camera, 14 Oct, 8:53", "From, read from the text"), Advanced holds Serial number, storage breakdown, undo history;
  To do gathers the proactive panels (dates, things to do, linked documents, duplicates).
- Same floating bar as D1 and the same selection bar when pages are selected in the filmstrip.
- Files: `DocumentScreen.kt` split into `DocumentPager.kt`, `DocumentSheet.kt`; `DocumentEntries.kt` keeps
  `DocumentRoute`; the `PageViewerRoute` may be folded into the pager later. Shared element `SharedKeys.cover` lands
  on page 1 of the pager.
- Strings: as D1, plus `tab_text`, `tab_details`, `tab_todo` ("To do"), `details_what` ("What it is"),
  `details_scanned` ("Scanned"), `details_from_text` ("From, read from the text"), `details_on_phone`
  ("On this phone"), `details_advanced` ("Advanced"), and readable labels for every `DocumentType` and source enum.
- Risks: reordering many pages in a filmstrip is slower (grid toggle mitigates); pager plus sheet plus floating bar
  need careful insets; large refactor of a 1800-line file.

### D3 Wild: The reading desk (effort L)

- The document opens as a two-page spread with a light perspective fold; the rest of the pages wait in a fan below
  (extends Living stacks and "Pages with weight"). Holding the fan spreads it out for pick, reorder and select.
- The info icon turns the document over: its back is a paper label with the same plain-words details, plus one chip
  for a found date ("Remind me on the 16th") and Advanced.
- Same floating bar on both sides.
- Files: new `ReadingDesk.kt`, `DocumentBack.kt`; motion in `core:designsystem` `motion/`; resting states for reduce
  motion and battery saver.
- Risks: two pages at once are small on narrow phones; long documents need the grid fallback; the most motion work of
  the three.

## Options: share sheet

### H1 Refine: Three big choices, one smart size line (effort M)

- Three large tiles: PDF ("Searchable"), Pictures, Text. One row "More formats and options" opens the other eleven
  formats plus paper size, image quality, file name, change save folder and Run a recipe.
- Size becomes one line, "Fits email: 1.8 MB / Sharp enough to print"; tapping it shows Original, Under 1 MB, Smallest
  with the estimate rolling.
- Pages row ("All 6 pages / Or choose pages") opens the existing `RangeRow`.
- Bottom, in thumb reach: Save to phone and Print side by side, then the saffron primary named for the result
  ("Share PDF", "Share pictures", "Share text").
- Personal-numbers check: only when something is found, the sheet's next step "Hide personal numbers?" with a preview
  page showing the bars, ticked rows with "ending 4471 · page 1", primary "Share a masked copy", secondary "Share as it
  is", and the masked-copy note.
- Files: `ShareScreen.kt` (`FormatRow` becomes `FormatTiles` + `MoreFormatsSheet`, `SizeRow` + `SizeTargetRow` become
  `SizeLine`, `ShareSafeSection` becomes a step), `ShareViewModel.kt` (remember last format; label for the size line).
- Strings: `format_jpg` "Images" to "Pictures"; `save` "Save to device" to "Save to phone"; `share_to_app` replaced by
  `share_as` ("Share %1$s"); add `more_formats` ("More formats and options"), `size_fits_email` ("Fits email: %1$s"),
  `size_good_for_print` ("Sharp enough to print"), `size_small_note`, `pages_all_short` ("All %d pages"),
  `share_safe_intro` ("This document shows %d numbers people usually keep private. Tick what to black out."),
  `share_safe_where` ("ending %1$s · page %2$d").
- Risks: Word and Spreadsheet users take one more tap (the sheet remembers the last format).

### H2 Bold: Where to? first, format second (effort M to L)

- The sheet opens on "Where to?": recent apps (tracked locally from the app's own past shares, plus All apps which opens
  the system chooser), saved places (today's Destinations and Profiles from `SendTargets`/`ProfileStore`), Save to
  phone and Print, and one inferred line "Goes as a PDF, 1.8 MB · Change".
- Picking a place opens its adjust step: Format (PDF / Pictures / Text) and Size segments preset by the place, Pages,
  the personal-numbers line (one calm line when none found, H1's step when found), More formats and options, and the
  primary "Share to Accountant". Saved places go through the `SendQueue` (Sending).
- Files: `ShareScreen.kt`, `SendTargetsRow.kt` (promoted to the top), `ShareViewModel.kt` (per-place format rule),
  `ProfileStore.kt` (format and size per profile already exist), `ShareIntents.kt` (recent targets).
- Strings: add `where_to` ("Where to?"), `recent`, `saved_places` ("Saved places"), `all_apps` ("All apps"),
  `goes_as` ("Goes as a %1$s, %2$s"), `change`, `share_to_place` ("Share to %1$s"), `format_chosen_for`
  ("Format, chosen for %1$s"), `share_safe_none` ("None found, checked on this phone"), `waits_in_sending`.
  Retire `send_to` and "Share or send".
- Risks: Android does not expose the system chooser's ranking; recent apps must be tracked by the app itself from its
  own shares (privacy-safe, local only). Per-place format rules need a default for places created before.

## Recommendation

**D1 now, D2 next; H1 now, with H2's saved places folded in later.**

D1 removes every duplicate, the off-screen Delete, the dark-mode bug and the two-accent problem in about a week, and
its grid is D2's grid view, so nothing is thrown away. D2 is the right long-term shape because it merges the text
card, the Details sheet and the proactive panels into one sheet and finally makes pages the hero. H1 fixes the share
sheet's real failure (the primary buried under chips) with the least risk. H2's "Saved places" row can be added to H1's
sheet above the tiles once Destinations are commonly set up.

## Build first

1. Shared fixes: tokenised add tile, skeleton cells, hide "0 KB", saffron Share.
2. D1 `SelectionBar` with visible Delete and "More".
3. D1 top bar and overflow; Details rewritten in plain words with Advanced.
4. H1 tiles, size line, bottom actions, then the personal-numbers step.

## Open questions

1. Should "Do more" show the full contextual tool list in a sheet, or the top four plus "All tools"? (Depends on area 05.)
2. For D2, should the document open on the big page every time, or remember the last view (page or grid)?
3. For saved places in Share, may the app keep a local list of the apps you share to, so "Recent" works?
