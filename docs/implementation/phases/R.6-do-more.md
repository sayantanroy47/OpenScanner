# Phase R.6 Do more: tools live on the document

Roadmap: [ROADMAP §10a, row R.6](../../ROADMAP.md#10a-milestone-r-one-app). Pick T2 (tools live on the document), with T1's
six groups for "All tools" and the merges. Calls: the Tools stop is six jobs plus Automations, Money and records, Suggestions and
a search over all tools; Expenses and Warranties under Tools; IDs and cards in Find; "Merge documents". Plan:
[MR-one-app.md](../MR-one-app.md) D12; board `sections/03-tools.html` (T2, T1, and the ranking table).

## What was built

- **Ranking table** (`core:navigation`, `DoMoreRanking.kt`): one pure table keyed by action id. A document's shape comes from
  fields it already has: receipt (type or source mode), evidence scan, ID card or passport, long (20 pages or 10 MB), PDF, other
  scan. The shape decides which two actions are TOP and which are folded under Advanced (Expert compression, Bookmarks and Page
  labels, always).
- **`DocumentAction.rank`** (`core:navigation`): `NONE` when the action does not apply, otherwise the table's rank. An action
  names no rank of its own. `Rank` is `TOP, NORMAL, ADVANCED, NONE`.
- **`ToolDescriptor`** (`core:navigation`): groups are now `SCAN, START, PAGES, SHARE, PROTECT, RECORDS`; `folded` and
  `advancedOf` added; `recommended` dropped.
- **Do more sheet** (`feature/document/impl`): `DocumentToolMenu.rankedOfferFor` (pure) and `doMoreFor` give a `DoMoreOffer`
  (top, rest, advanced). `DoMoreSheet` shows the two top tiles, the rows, "All tools" with its count, and Advanced last (it opens
  in place). `toolsFor` and `offerFor` are unchanged.
- **Document actions for hub-only tools**: Read totals, Add to expenses (`feature/money`), Check evidence
  (`feature/tools`), Add to IDs and cards (`feature/shelves`, identity papers only), PDF to pictures and PDF to document
  (`feature/convert`, PDFs only). The PDF toolkit actions now apply to any document, as their hub tools already did; the
  board's scan rows name them.
- **Merges**: Organize pages folded into Page workbench (the descriptor and action are gone; the recent-list id maps to the
  workbench via `ToolsCatalog.canonicalId`). Make smaller is the one label for Compress; Expert compression is the Advanced
  row under it and leaves the lists. Split PDF, Merge documents, Make fillable, Recognised text becomes Copy or correct text
  (folded). Scan modes stay in the scan group of All tools and leave the Tools stop. Import keeps one tile; "From another
  scanner app" is an advanced tool of Import. Fill and sign and Edit content apply to every document.
- **Tools stop** (`feature/tools/impl`, `ToolsScreen.kt`): the five jobs (Images to PDF, Import, Merge documents, Send to a
  computer, Export library), search over every tool, Recent, Money and records, Suggestions (`InboxRoute`), and All tools
  (`AllToolsRoute`). The document chooser stays for tools that need a document.
- **All tools** (`AllToolsScreen`, route `AllToolsRoute(documentId)`): T1's six groups, each with its folded tools, and
  Advanced last. Opened from a document, the tools that need a document open on it without the chooser.
- **Words**: one label per tool, shared by hub and document; glossary words throughout ("Share", "Make smaller",
  "Merge documents", "Copy or correct text"). Retired group headings and `Recommended` removed.

## Design decisions

1. **One ranking table, not per-action overrides.** It is tested on the JVM in one place (`DoMoreRankingTest`), and a new
   action gets a rank by its id.
2. **PDF tools apply to every document.** The old comment said "PDF only". The hub already routed any document into these
   tools, and the board's ranking names them for scans, so the sheet offers them there too. Device sign-off needed.
3. **No form-field or encryption flag.** A document has none, so "a PDF with form fields" is read as "a PDF" (Fill and sign and
   Make fillable lead), and "a locked PDF" is not detected (Remove password is an ordinary row).
4. **Find-only IDs and cards.** The calls give it to Find, so `ToolsCatalog.FIND_ONLY_IDS` keeps it out of the lists; search
   over all tools still reaches it through the Find tab.
5. **Advanced tools are not listed in a group.** They sit under their tool (`advancedOf`) and are found by search and by All
   tools' Advanced section.

## Try it

- Open a receipt, tap Do more: Read totals and Add to expenses are the two tiles; All tools shows the count; Advanced opens in
  place.
- Open a long PDF: Make smaller and Split PDF are the tiles.
- Open the Tools stop: five jobs, search "scan" (finds the scan modes), Recent, Money and records, Suggestions, All tools.
- All tools from a document: a tool that needs a document opens on that document with no chooser.

## Not delivered

- **Convert a file as one picker.** The nine FlowTools stay as separate START tools, folded. A picker that reads the file's
  type needs a screen that takes a picked file, which `FlowToPdfScreen` does not.
- **Keep for a warranty.** `WarrantyRoute` takes no document id, so the action has nowhere to go yet.
- **Signature in Fill and sign.** `feature/signature`'s sheets are `internal` to its impl module; wiring needs a public seam in
  `feature/signature` and a change to the viewer's fill-sign model, neither of which this package owns.
- **Recent remembers the document.** Recent stores tool ids only.
- **PDF to pictures and PDF to document from a document** open their screen without the document: those routes take no id.
- **Automations row** on the Tools stop: needs R7's `AutomationsRoute` (see wiring).
- **Transfer (Send to a computer) as a document action**: its hub entry is gated by `TransferPolicy`, so a document action
  would need the same gate.
