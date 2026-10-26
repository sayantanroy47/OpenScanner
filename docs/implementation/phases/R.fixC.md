# Phase R.fixC: the emulator round's words, titles, search and privacy rows

Fixes from the emulator round on Make smaller, Remove password, Split, the Automations and Expenses screens, Settings search and
Privacy, the Tools stop and the Look swatches. Owner: fixer FixC. Milestone R, after R.13 and R.14 (see
[MR-one-app](../MR-one-app.md)). Glossary words: [MR-one-app](../MR-one-app.md#glossary). No Gradle run: the orchestrator compiles.

## What changed, by finding

1. **Make smaller "before" label.** The screen passed a whole label ("Before · %1$s") into the before/after figure, which the preview
   wraps again as "Before · …", so it read "Before · Before KB" while the size was unknown. The screen now passes only the size
   (`CompressScreen.kt`: `beforeFigure` is null until `originalBytes > 0`, and `afterFigure` is the size alone). The preview draws
   "Before" alone until the size is known, and "Before · 4.2 MB" after. The two unused strings (`compress_before`, `compress_after`)
   are removed.
2. **Titles and tiles break mid-word.**
   - Expenses tile labels (`LedgerScreen.kt`, `LedgerTile`): `BasicText` on `labelLarge` with `TextAutoSize` (steps down 1 sp to
     `TILE_MIN_SIZE`, 11 sp) and one line that ends with an ellipsis past the smallest step, so "Warranties" never breaks across lines.
   - Automations title (`AutomationsScreen.kt`): the screen's `titleStyle = displaySmall` is dropped, so it uses the detail-screen
     `headlineMedium`. The shared `OsScreen` title is not in this package's ownership; its single-line shrink is wiring (below).
3. **Settings search: a synonym matched a whole room's path.** "OCR" maps to "text", and the room "Scanning and text" put that word in
   the path of every camera row. `SettingsSearch.scoreOf` now lets the typed word match a row's name, keywords or path, and a synonym
   match a row's name or keywords only. A test (`SettingsSearchTest`) asserts that "OCR" returns only the text recognition row, and a
   second that a synonym never matches a page name.
4. **Tools search misses link rows.** The stop's search covered tools only. `ToolsScreen.kt` now also searches two link rows that are
   not tools, Automations ("Your automations") and Suggestions, and shows them in the results under the tools with their icons. The
   Money and records entries are tools in the RECORDS group, so "money" and "records" already find them. `ToolsCatalogTest` asserts
   "auto", "automations" and "sugg" find the link rows and "auto" does not find Suggestions.
5. **Raw ids on the Privacy activity.** A ledger row showed `destination · outcome` ("lan:127.0.0.1 · sent"). The row now shows the
   purpose in plain words as its title and "place · outcome" as its subtitle. The place is "Your computer, over Wi-Fi" for a LAN peer
   and "A server on the internet" otherwise. The address (or the digest of a blocked request) sits in a details line that opens when
   the row is tapped (`PrivacySection.kt`, `LedgerRow`). The mapping is `LedgerLabels.kt` (pure, `LedgerLabelsTest`).
   - **Page numbers footer** (`PageWorkbenchScreen.kt`, `NumberOptions`): the footer is a `TemplateTokenField` with labelled chips
     (Page number, Page count, Title, Date) and a `TemplateTokenChips` row to insert them, as R13b did for naming. The label reads
     "Footer text" (the example moved out of it).
6. **Automation delete snackbar clipped.** An automation with no name is named by its sentence, which runs long. The snackbar shows
   `snackbarName(name)` (`AutomationsViewModels.kt`): the name whole when it is 28 characters or fewer, else its first words cut at a
   space with an ellipsis. It is used by the list's delete and by the editor's delete. The message keeps its form, `"<name>" is in Trash`, with Undo
   (`SnackbarNameTest`). The glossary's word for the snackbar is "In Trash", so the lead's example "Automation deleted" was not used.
7. **Split primary reads "Split".** The count was already named ("Split into %1$d parts", plural) when the preview had one. The "Split"
   label appeared when no count was known (an empty range or an empty size), and the button was enabled. Now the label reads "Split
   into parts" in that state, and the button is disabled until the choice names parts (`SplitScreen.kt`, `canRun`).
8. **Remove password on an unprotected PDF.** Checked in code: the primary is already disabled unless the file reports `encrypted`
   (`canRemove`), and the options sheet says "This document has no password, so there is nothing to remove." Nothing changed here.
   Note for the owner: the engine's `encrypted` flag is true for a file with restrictions and no open password, so such a file shows
   "Has a password" and an enabled "Remove the password and restrictions". That is a copy with restrictions removed, not a missing
   password; the wording is a follow-up, not changed in this pass.
9. **Settings search path duplicates.** The inner section "Privacy & security" under the room "Privacy and security" is renamed
   "Lock and screenshots" (`feature/applock` `os_feature_applock_impl_section_title`), wherever the section's title shows.
10. **Other apps: two "Advanced" headings.** The Advanced section wrapped `AdvancedRow` (which titles itself "Advanced") in a section
    frame with the same title. The frame is dropped; the row stands alone with the room's 18 dp side inset, as the Settings room does.
11. **Automation row menu.** "Run earlier" and "Run later" are now "Move up" and "Move down". The menu item labels are the TalkBack
    labels, so both are covered.
12. **Look swatches.** The Ink family's paper is pure black, so its phone drew as a bare orb on the dark card. Each swatch now sits
    on the same raised card with the outline (`AppearanceSection.kt`), so all four previews read as phones.

## Design decisions

- The ledger's details line is a tap, not a second line always on screen: the primary surface names what happened, and the address
  is one tap away (the lead's "details/Advanced line").
- A synonym is a guess at a word; a page name is a fact about where a row sits. Only the typed word may match a page name.
- Split does not invent a count: with none known it says "Split into parts" and waits.
- The unlock flow is left as it was; the follow-up above is recorded rather than guessed at.

## Wiring for the orchestrator

These are outside this package's ownership (`core/ui`, `core/designsystem`) and are not made here.

1. **`core/ui/src/main/kotlin/app/openscanner/core/ui/OsScreen.kt`**, `OsScreen`: the title is a `Text` with no line limit, so a long
   title breaks inside a word when the trailing actions take the width (the Automations title, at 200 % text). Replace the title
   `Text` with a single line that steps down, and add the imports `androidx.compose.foundation.text.BasicText`,
   `androidx.compose.foundation.text.TextAutoSize`, `androidx.compose.ui.text.style.TextOverflow`, `androidx.compose.ui.unit.sp`:

   ```kotlin
   BasicText(
       text = title,
       style = titleStyle.copy(color = OsTheme.colors.ink),
       maxLines = 1,
       overflow = TextOverflow.Ellipsis,
       autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = titleStyle.fontSize, stepSize = 1.sp),
       modifier = Modifier.semantics { heading() },
   )
   ```

## Tests written or updated

- `feature/settings/impl/src/test/.../SettingsSearchTest.kt`: "OCR" returns only the text recognition row; a synonym never matches a
  page name.
- `feature/settings/impl/src/test/.../LedgerLabelsTest.kt` (new): place and address for a LAN peer, a host and a blocked digest; every
  purpose has its own label; the LAN transfer's words.
- `feature/tools/impl/src/test/.../ToolsCatalogTest.kt`: the Automations and Suggestions link rows are found by their words.
- `feature/rules/impl/src/test/.../SnackbarNameTest.kt` (new): short names whole, long ones cut at a word with an ellipsis, a single
  long word, no dangling space, empty stays empty.

Not covered by a host test: the Split label (a Compose string choice, checked by `SplitScreenshotTest` when the screenshot run is made),
the tile autosize, the swatch card, and the Look tile's layout.

## Not delivered, and why

- **Automations title at 200 % text** is a `core/ui` change (wiring above); the screen's own title is now `headlineMedium`.
- **Remove password wording** for owner-restricted files (see 8).
- **Split label** with no count reads "Split into parts" and is disabled, rather than a count; there is no count to show until a
  range or a size is typed.

## Symbols checked

`PdfTextField`, `TemplateTokenField`, `TemplateTokenChips`, `TemplateTokenChoice` (`core/ui`, package `app.openscanner.core.ui`),
`OsListRow`, `AdvancedRow`, `EgressPurpose.entries` (eight values), `EgressEntry.destination`, `OsBeforeAfter`'s `beforeFigure`
and `afterFigure` (String?), `ToolsCatalog.matches`, `LinkRow`, `ImageVector`, `TrashedAutomation`.
