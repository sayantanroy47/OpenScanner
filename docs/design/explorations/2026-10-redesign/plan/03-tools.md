# 03 Tools and automations

Board section: `sections/03-tools.html` (`#s-tools`). Options T1, T2, T3 (where tools live) and A1, A2 (automations).

## Problem and evidence

- **The hub lists 58 tools in 8 groups** (`feature/tools/impl/.../ToolsScreen.kt`, fed by the `ToolDescriptor`
  multibinding in `app/src/main/kotlin/app/openscanner/app/AppGraph.kt`, grouped by `ToolsCatalog.sectionsOf` and the
  `ToolGroup` enum in `core/navigation/.../ToolDescriptor.kt`). Scan alone has 16. "Scan a document" shows twice
  (Recommended and Scan). The subtitle is "Every tool in one place" (screenshots `today/tools.jpg`, `today/tools-more.jpg`).
- **Most tools need a document** (`needsDocument = true`), so the hub opens a "Choose a document" sheet first, even when
  the person came from that document.
- **Two vocabularies.** The document overflow (`feature/document/impl/.../DocumentToolMenu.kt`, built from the
  `DocumentAction` set) uses its own labels: "Merge documents" vs the hub's "Merge PDFs", "Split" vs "Split PDF",
  "Compress" vs "Compress PDF", "Make fillable" vs "Form designer" (`pagetools`, `formdesigner`, `pdfstructure`
  `strings.xml`).
- **Duplicates.** Organize pages is a subset of Page workbench. Four routes make text searchable (Make searchable tool,
  the PDF-structure document action, the recipe step, Recognized text). Four imports (Import photos or files, Import from
  another app, the Library's Import pill, share-in). Read a receipt in Tools and in the Expenses ledger. Nine separate
  "X to PDF" tools that differ only by file type.
- **Dead module.** `feature/signature` (capture, overlay, typed face, date stamp) has no entry point. Fill and sign is
  the live signing path.
- **Three automation systems.** Rules (Settings, `feature/rules`: trigger, conditions, 7 actions incl. Send to 13
  destinations; "Delete rule" has no confirm or undo). Recipes (Tools, `feature/recipes`: 7 chainable steps run on many
  documents). Automation (Settings, `feature/automation`: Tasker, MacroDroid and Automate intents; the key is "Send it in
  the extra app.openscanner.extra.KEY"; "Make a new key" has no confirm).
- Critique: P0 "58 tool rows", P1 "destructive actions follow no policy" (Rules delete, Make a new key), heuristic 2
  (the extra name leaks), heuristic 8 (overload). The design README promised "no Tools drawer in v1.0".

## Options

### T1 Refine: six plain groups, six tools each (Effort M)

**Screens.**
- Tools hub: wide title, search, a **Recent** chip row (replaces Recommended, so nothing is listed twice), then six
  groups: **Scan** (13 modes as a 3x2 tile grid plus "7 more ways to scan"), **Start a PDF** (Images to PDF, Convert a
  file to PDF, Merge PDFs, Import), **Pages** (Organize pages, Split PDF, Edit content, Make fillable, Bookmarks, Page
  labels), **Share and save** (Make smaller, Share or save, PDF to pictures, PDF to document, Make searchable, Send to a
  computer; more: Export library, Copy or correct text), **Sign and protect** (Fill and sign, Password and permissions,
  Remove password, Evidence scan, Check evidence), **Money and records** (Expenses, Read a receipt, Expense report,
  Warranties, IDs and cards, People and things; more: Application kits, Barcode history). A last row opens Automations.
- Make smaller: one screen for Compress PDF and Expert compression. Smallest / Balanced / Sharpest, a size estimate,
  and an **Advanced** disclosure that holds the expert controls (picture resolution, font subsetting, object streams)
  with plain labels.
- Organize pages opens Page workbench in its single-document view; cross-PDF stamping and layout sit under Advanced.
- Convert a file to PDF: one picker; the converter is chosen from the file's type. "From a link" covers Web page.
- Import: one screen with "Photos or files" and "From another scanner app".

**Code.**
- `core/navigation/.../ToolDescriptor.kt`: replace `ToolGroup` (SCAN, ORGANIZE, OPTIMIZE, CONVERT, EDIT, SIGN, SECURE,
  AI) with `SCAN, START, PAGES, SHARE, PROTECT, RECORDS`; add `val folded: Boolean` (behind "more") and
  `val advancedOf: String?` (tool id it lives inside). Drop `recommended`.
- `feature/tools/impl/ToolsCatalog.kt`: `sectionsOf` returns visible and folded lists (cap 6); `recentOf` unchanged.
  `ToolsScreen.kt`: tile grid for SCAN, disclosure row per group, Recent chips. Tests: `ToolsCatalogTest`,
  `ToolDescriptorsTest`, `app/src/test/.../ToolRegistrationTest.kt` (counts change).
- One string per tool, shared by hub and document action: in `feature/pagetools/impl/res/values/strings.xml` point
  `action_merge`, `action_split`, `action_compress` at the tool titles; rename `tool_compress_title` to "Make smaller",
  `formdesigner tool_title` to "Make fillable".
- Merges: `PdfToolContributions.kt` (Organize pages routes to the workbench key with a `mode = SINGLE`),
  `ExpertCompression` screen embedded under the compress screen's Advanced, `convert/impl/FlowTools.kt` (nine
  descriptors become one `ConvertFileTool`; the nine routes stay as internal destinations),
  `migration/impl/MigrationTools.kt` + `tools/impl/ToolsEntries.kt` Import (one descriptor, two choices),
  `money/impl/MoneyTools.kt` ReadReceiptTool and the ledger's read action share one route.
- Signature: wire `feature/signature` into Fill and sign's "Signature" step (draw, type, reuse saved) from
  `viewer/impl/FillSignContributions.kt`.

**Strings.** Added: "Start a PDF", "Pages", "Share and save", "Sign and protect", "Money and records", "%d more ways to
scan", "Recent", "Make smaller", "How small", "Smallest", "Balanced", "Sharpest", "About %s", "Convert a file to PDF",
"From a link", "Copy or correct text". Renamed: "Compress PDF" and "Compress" to "Make smaller", "Merge documents" to
"Merge PDFs", "Split" to "Split PDF", "Form designer" to "Make fillable", "Recognized text" to "Recognised text".
Removed: "Every tool in one place", "Recommended".

**Risks.** Recent ids: keep old ids stable, map merged ids (`pdf.organize` to `pdf.workbench`) in the usage store.
Deep links and shortcuts (`app/src/main/res/xml/shortcuts.xml`) that name a removed descriptor must route to the merged
one.

### T2 Bold: tools live on the document (Effort L)

**Screens.**
- Document: the existing "Do more" control opens a sheet ranked by document type. Top two as tiles, then the other
  applicable tools, then **All tools** (everything that applies, Advanced last). Ranking table is on the board: a receipt
  leads with Read totals and Add to expenses; a PDF form with Fill and sign and Make fillable; a long PDF (20+ pages or
  10+ MB) with Make smaller and Split PDF; an evidence scan with Check evidence; a locked PDF with Remove password.
- Hub ("Make a PDF"): six jobs that need no document (Images to PDF, Convert a file, Import, Merge PDFs, Send to a
  computer, Export library), search across all 58, and Recent that remembers tool and document.
- Scan modes leave the hub for the orb beads and the camera's "More modes" sheet (Camera area). Expenses, Warranties,
  IDs and cards, People and things, Application kits become Library shelves (Library area). Search is the Library's.

**Code.**
- `core/navigation/.../DocumentAction.kt`: add `fun rank(document: Document): Rank` (`TOP`, `NORMAL`, `ADVANCED`,
  `NONE`) next to `isAvailable`; `Document` needs `kind`, `pageCount`, `sizeBytes`, `hasFormFields`, `isEncrypted`,
  `hasTextLayer` (most exist in `core/model`; check `hasFormFields`).
- `feature/document/impl/DocumentToolMenu.kt`: `offerFor` sorts by rank then order and splits into top / rest /
  advanced. Pure, tested on the JVM.
- New `DoMoreSheet` composable in `feature/document/impl` replacing the overflow tool list.
- Every tool that is only in the hub today gains a `DocumentAction` (Read a receipt, Add to expenses, Keep for a
  warranty, PDF to pictures, PDF to document, Check evidence, Edit content).
- `ToolsScreen.kt` becomes the six-job screen plus "All tools" (the T1 grouped list, reused).
- `ShellContributions.kt`: the hub entry point moves (Navigation area decides where).

**Strings.** Added: "Do more", "For a receipt" (one per kind), "All tools", "%d that work on this %s", "Make a PDF",
"Jobs that start from nothing. Tools for one document live on that document.", "Search all %d tools", "Read totals",
"Keep for a warranty". Plus all T1 renames.

**Risks.** Depends on the Camera area taking 8 scan modes and the Library area taking 5 shelves. A wrong ranking hides
nothing (All tools is always there) but costs a tap. Multi-document tools (Merge PDFs) need the selection bar.

### T3 Wild: say what you want (Effort L, builds on T2)

**Screens.** One field, "What do you want to do?". Typing "make invoice smaller" shows how it was read ("Make smaller"
on "invoice"), a best match with tool, document and result in one primary button, then other matches (other invoices, a
folder, the Advanced variant). Empty, it offers the likely next job for recently opened documents (from the T2 ranking)
and the start-from-nothing jobs. "Browse all 58 tools" opens the T1 groups.

**Code.** `ToolDescriptor` and `DocumentAction` gain `val wordsRes: Int` (a string array of words each answers to).
New pure `IntentMatcher` in `feature/tools/impl` that scores tool words and document titles, kinds and folder names
(reuse `ToolsCatalog.matches` and the Library search index). No network, no model.

**Strings.** "What do you want to do?", "Try \"%s\"", "Read as", "on", "Best match", "Also matches", "For what you opened
last", "Or start from nothing", "Browse all %d tools", plus a words array per tool.

**Risks.** Word lists per language; needs a phrase test table (100+ phrasings to expected tool and document). A
confident wrong guess is worse than a list, so the read-back line is required.

### A1 Refine: one Automations screen, three tabs (Effort S)

**Screens.** Automations with tabs **Rules**, **Recipes**, **Other apps**, reached from Settings (one row replaces the
Rules and Automation sections) and from the end of Tools. The top-bar history icon opens one log (rule log and recipe
runs). Rules delete with an undo snackbar. Other apps: the switch, events, the key with "Copy key" and plain help, "Make
a new key" behind a confirm that names the consequence, and an **Advanced** row with the extra's name, output folder
and recognised-text option.

**Code.** New `AutomationsScreen` (host with tabs) in `feature/rules/impl` or a new small `feature/automations`
module; embed `RulesScreens.kt` list, `RecipesScreen.kt`, `AutomationSection.kt`. Remove the two settings section
contributions (`RulesEntries.kt`, `AutomationSection.kt`) and add one; update
`app/src/test/.../SettingsSectionsTest.kt`. Undo: soft-delete in the rules DAO for the snackbar window.

**Strings.** "Automations", "Other apps", "Rules run on their own when a document finishes, top to bottom.", "Your
automation key", "Paste it into the automation app's OpenScanner action. Anyone with it can run these commands.",
"Make a new key?", "Old setups stop working until you paste the new key.", "Rule \"%s\" deleted", "Undo". Move
"Send it in the extra app.openscanner.extra.KEY" under Advanced.

**Risks.** Low. Rules and recipes still look alike and are built differently.

### A2 Bold: when this happens, do these steps (Effort L)

**Screens.** A list of automations written as sentences ("When a receipt is scanned, read its totals, add it to
Expenses and file it in Receipts 2026."). Triggers: a document is scanned / imported / finishes, on a schedule, "I tap
Run" (today's recipes, run on chosen documents), and another app asks (Tasker, MacroDroid, Automate). The editor is a
sentence builder: each changeable word is a chip; conditions read "and it mentions ..."; steps are a numbered list from
one shared step list; Preview on recent documents stays.

**Code.** One stored shape `Automation(trigger, conditions, steps, options)` in `core/domain`, with a Room migration
that converts `rules` and `recipes` rows (`core/database`), and keeps recipe JSON import and export by mapping it to a
manual trigger. Step list = rule actions (Rename, Move, Add tag, Remove tag, Colour, Pin, Send) and recipe steps
(Compress, Rename, Protect, Make searchable, Page numbers, Watermark, Send), Rename and Send shared: 12, plus Read totals
and Add to expenses. `feature/automation` keeps its receiver, guard and key; it becomes the "another app asks" trigger.

**Strings.** "When this happens", "Do these steps", "and it mentions", "When I tap Run", "When %s asks", "Add a step",
"Save automation", "New automation", one sentence template per trigger.

**Risks.** Data migration and the recipe file format version. Sentence templates must work in other languages
(build from ordered parts, never concatenate fragments).

## Recommendation

**T2 with T1's grouping as its "All tools" list, plus A1 now and A2 next.** T2 answers the critique's core finding:
the person already has the document open, so the tools belong there, ranked. T1's six groups and unified labels are the
browse view T2 and T3 need anyway, so T1 work is not thrown away. A1 is small and fixes two unguarded destructive
actions and the leaked extra name at once; A2 is the right end state but carries a data migration, so it follows once
A1 has put the three in one place. T3 is worth a spike after T2 ships, since it reuses T2's ranking.

## Build first

1. Unify labels (one string per tool for hub and document) and merge the duplicates: Make smaller (with Advanced),
   Organize pages into the workbench, one Convert a file, one Import, Read a receipt. Small, safe, and every option
   needs it.
2. `DocumentAction.rank` and the Do more sheet, behind the existing overflow.
3. A1: the Automations host, rule delete undo, key confirm.
4. Shrink the hub once Camera and Library have taken the scan modes and shelves.

## Open questions

1. Where does the slim hub live once tools move to documents: a dock slot, the Library's overflow, or the orb's
   long-press?
2. Should "Money and records" tools (Expenses, Warranties, IDs and cards) become Library shelves, or keep their own
   screen reached from the hub?
3. For A2, may recipe files exported today stop importing into older app versions once the format becomes one
   automation shape?
