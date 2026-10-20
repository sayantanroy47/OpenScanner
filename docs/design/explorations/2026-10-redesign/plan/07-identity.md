# 07 Every screen in Quiet glass

Board section: `sections/07-identity.html` (`#s-identity`). Options X1, X2, X3 (shared screen system) and O1, O2 (onboarding).

## Problem and evidence

The scanning core has a voice of its own. The other ~50 screens are titled rows inside rounded cards and could belong to any
utility app (critique 2026-10-19, heuristic 4 scored 1/4).

- Three scaffolds: `core/ui/.../OsScreen.kt` (28sp `headlineMedium` title, optional trailing X), `OsLargeTitle` (42sp, Settings),
  and hand-built `headlineSmall` headers in Tools hub, Convert, Recipes, PDF structure, Migration, History.
- X on the right and a back arrow on the left for the same kind of pushed screen. Diagnostics, Crash report and Licences announce their X as "Back".
- Three text-field implementations, four section-heading implementations (`OsSettingsSectionFrame`, `AppType.sectionHeader`,
  `labelLarge` headings, ad-hoc `Text`), 24 overlapping styles in `core/designsystem/.../theme/TypeTokens.kt` and `AppType`.
- 36dp `OsChip` used as the primary choice: `CompressScreen.kt` has 6 preset chips plus "Fit under a size";
  `LedgerScreen.kt` has a horizontally scrolling row of 8 category chips under a 3-way period control.
- Status: only Recipes has a progress bar. `os_feature_pagetools_impl_busy` = "Working on it"; `os_feature_convert_impl_images_working`
  = "Making your PDF" with no count. Crash report and Licences show their empty text before the file is read.
- `LedgerScreen.kt` ends with four equal-weight full-width secondary buttons (Report, Read a receipt, Open an e-invoice, Warranties).
- Onboarding (`feature/onboarding/impl/.../OnboardingScreen.kt`) opens on `PaperCutArt.PRIVACY`, which reads as a stock
  security shield, and asks for the camera on page 2, before anyone has chosen to scan.

## Shared rules (whichever option wins)

| Part | Rule |
|---|---|
| Header | One Title style, 24sp Mona Sans wide (`TypeTokens.titleFamily` at 122). Library and Settings keep the 34sp Hero. Collapses into the solid glass bar on scroll (`LargeTitle.kt`). |
| Leaving | Back arrow on the left for every pushed screen. X only on sheets and dialogs. |
| Choices | `OsSegmentedControl` for 2 to 3 answers; one row that opens a sheet for more. 48dp touch height everywhere; `OsChip` keeps filters only. |
| Tool screen | Document in, at most 3 decisions, live result, one primary action pinned at the bottom, the rest under Advanced. |
| Status | Every job: Ready, Working (real progress with a count), Done (names where the file went), Failed (original unchanged, Try again). Loading never shows the empty state. |
| Type | 8 styles: Hero 34, Title 24, Heading 17, Group 13 bold, Body 15, Label 13.5, Meta 12, Figure (wide, tabular). Remove the rest of `AppType` after migration. |
| Space | `OsSpacing` 4, 8, 12, 16, 24 only; a detekt rule flags raw `.dp` padding in `feature/*`. |

## Options

### X1 Refine: OsScreen v2, one header, one tool layout (Effort M)

- **What changes.** Every pushed screen uses `OsScreen` v2: back arrow left, 24sp wide title, one meta line, Fold icon actions right.
  Tool screens use `OsToolScreen` with fixed slots in this order: input (document row with thumbnail, size, Change), preview card
  (before/after pages and the predicted figure), up to three decisions, an Advanced row, and `OsJobBar` (glass, pinned).
- **Compress PDF** (`feature/pagetools/impl/.../CompressScreen.kt`): 6 chips become Quality (Best / Balanced / Smallest) and Colour
  (Colour / Grey / Black and white) plus the Fit under a size switch. Small, image resolution, fonts and the Expert compression
  screen (`os_feature_pagetools_impl_expert_*`) move under Advanced. Primary reads "Compress to 1.1 MB".
- **Expenses** (`feature/money/impl/.../LedgerScreen.kt`): 8 chips become one 48dp "All categories" control opening a sheet;
  totals as a Figure; Report, E-invoice, Warranties as three tiles; Read a receipt is the single primary in the job bar.
  Add an entry stays the + icon.
- **Images to PDF** (`feature/convert/impl/.../ImagesToPdfScreen.kt`): picture list as the input, Page size and Margin as segments,
  Quality as the third decision, Orientation (Automatic) under Advanced, "Make PDF" in the job bar with page progress.
- **Components.** `core/ui/OsScreen.kt` (v2, remove `trailing` close usage), new `OsToolScreen.kt`, `OsJobBar.kt`, `OsChoiceRow.kt`;
  delete `OsLargeTitle` use in Settings detail screens; migrate the 6 hand-built headers.
- **Strings.** Add `os_core_ui_job_progress` ("%1$s page %2$d of %3$d"), `os_core_ui_job_cancel`, `os_core_ui_job_retry` ("Try again"),
  `os_core_ui_advanced`, `os_feature_pagetools_impl_compress_run_to` ("Compress to %1$s"), `os_feature_pagetools_impl_quality_label`,
  `os_feature_pagetools_impl_colour_label`, `os_feature_money_impl_category_all_long` ("All categories"),
  `os_feature_money_impl_action_invoice_short` ("E-invoice"). Rename `os_feature_pagetools_impl_busy` usage to the job bar.
- **Risks.** Low. Mostly a migration across ~50 screens; screenshot goldens all change.

### X2 Bold: the workbench (Effort L)

- **What changes.** Every tool puts the document on the desk at the top (paper on `PaperSurface`, large enough to read) and the options
  on a glass sheet below (`GlassSurface`), with the one primary action at the sheet's foot. The result shows on the page: a split
  before/after handle for Compress, the real A4 page with margin guides for Images to PDF, a picture strip below for reordering.
  Working develops the page top to bottom; Done drops it onto the library stack; Failed outlines the page that broke.
- **Components.** New `core/ui/OsWorkbench.kt` (page canvas, sheet with peek and Advanced states), `PagePreviewRenderer` per tool
  (Compress renders a page bitmap at the chosen setting; Images to PDF renders the composed page), reuse `motion/Shared.kt` for the drop.
  Lists such as Expenses keep the X1 frame.
- **Strings.** As X1, plus `os_core_ui_preview_before`, `os_core_ui_preview_after`, `os_core_ui_page_of` ("Page %1$d of %2$d").
- **Risks.** Real preview rendering per setting costs CPU and memory on low-end phones; needs debounce and a cached low-res render.
  Every tool needs its own preview work.

### X3 Wild: tools that read as a sentence (Effort L)

- **What changes.** A tool states itself as one sentence in the wide title face: "Make [Tenancy letter] [smaller], keep it [in colour]
  and under [any size]." Each bracket is a token that opens its answers inline, each answer showing its result size. The answer line
  ("It will be 1.1 MB, down from 4.2 MB") and before/after pages sit under it. Status is the sentence in a new tense ("Making …",
  "Made Tenancy letter 1.1 MB.", "It does not go under 500 KB. The smallest it goes is 640 KB." with "Make it 640 KB").
  Expenses: "In [October] you spent €482.30 on [everything]." with category bars.
- **Components.** `core/ui/OsSentence.kt`, `OsToken.kt`; tokens open the same sheet and segment components.
- **Strings.** One template per tool with positional slots and plurals, for example `os_feature_pagetools_impl_compress_sentence`.
- **Risks.** Translation: word order varies, so templates need movable slots and translator notes. Only fits tools with 2 to 4 choices;
  dense screens (Form designer, PDF structure) keep the X1 frame. Accessibility: each token needs a role and a spoken label.

### O1 Refine: three pages in the app's own paper (Effort S)

- Same three pages and strings. Page 1 art becomes a new `PaperCutArt.KEPT` (a page held inside the phone, one saffron fold) in
  `core/designsystem/.../component/PaperCut.kt`. Page 2 uses `PaperCutArt.CAMERA` and only explains; the permission launcher moves
  from page 2 to "Scan my first page" on page 3. Page 3 uses `PaperCutArt.PAGE`. Titles move to the 24sp Title style.
- Strings: new `os_feature_onboarding_impl_camera_title` text "The camera, only while you scan"; new body for page 2
  ("Nothing is recorded in the background. When you scan your first page, your phone asks once, and you can change it later.");
  `allow_camera`, `not_now` and `camera_on` become unused.
- Risk: still three slides before value.

### O2 Bold: onboarding is the first scan (Effort M)

- No slides. First launch opens the camera route in a first-run mode: an empty page outline, calm guidance words "Hold your phone over
  a page", one line on why the camera is needed, and "Turn on the camera" (system prompt). Live: light-trace edge, auto-capture,
  a "Stays on this phone" chip, modes and secondary chips hidden. After capture, the review saves with a one-time glass note:
  "Saved on this phone. No account, nothing uploaded. It leaves only when you share it." with Keep it / Scan another page.
  "Look around first" opens the empty library.
- Touches `feature/onboarding/impl/.../OnboardingScreen.kt` (reduced to a first-run flag and the promise note), the camera feature's
  chrome (a `firstRun` parameter), the review's save, `core:navigation` start destination.
- Strings: `os_feature_onboarding_impl_first_guidance`, `..._first_why`, `..._turn_on_camera`, `..._saved_promise`, `..._keep_it`,
  `..._scan_another`; reuse `look_around`.
- Risk: someone who denies the camera lands in an empty library; the library empty scene must say how to try again.

## Recommendation

**X1 now, with X2's page-as-hero for the three tools that change a document's look (Compress, Images to PDF, Filters/Page workbench).**
X1 fixes every inconsistency in the critique in one pass and gives all fifty screens the same header, status and action bar. X2 is
the version that feels like OpenScanner, but its preview renderers are real work per tool; adopting it tool by tool on top of the X1
`OsToolScreen` slots keeps the cost bounded. X3 is the most distinctive, but the translation risk is high for a sixty-screen app.

**Onboarding: O2.** It is the shortest path to value and puts each promise where it is true. O1 is the fallback if the camera
team cannot take a first-run mode this milestone.

## Build first

1. Type tokens down to 8 styles and the `OsSpacing` lint (no visual change yet, unblocks everything).
2. `OsScreen` v2 and the back-arrow rule; migrate the 6 hand-built headers and Settings detail screens.
3. `OsJobBar` with real progress; wire Compress, Images to PDF, Merge, Split, Recipes. Fix the false empty states (Crash report, Licences, Diagnostics) in the same pass.
4. `OsToolScreen` on Compress, Images to PDF and Expenses as the reference screens; then the rest.
5. Onboarding (O2 or O1).

## Open questions

1. X2 page previews for the look-changing tools: worth the renderer cost now, or after X1 ships everywhere?
2. O2 hides camera modes on the first scan. Is it fine that a receipt or ID scanned first goes through the plain Document mode?
3. Expert compression as its own screen goes away under Advanced. Keep a Tools hub entry for it, or reach it only from Compress?
