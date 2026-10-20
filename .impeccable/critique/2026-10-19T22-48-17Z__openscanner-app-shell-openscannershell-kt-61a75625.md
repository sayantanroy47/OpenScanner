---
target: all screens and interfaces of the app
total_score: 20
max_score: 40
na_heuristics: 
p0_count: 0
p1_count: 3
target_identity: "file:B:\\Github Projects\\OpenScanner\\OpenScanner\\app\\src\\main\\kotlin\\app\\openscanner\\app\\shell\\OpenScannerShell.kt"
target_fingerprint: "sha256:b62ee24d6d52e9730f475dd97da4904d28dd1174a466f2603afcc9f9b4d162d9"
target_path: "B:\\Github Projects\\OpenScanner\\OpenScanner\\app\\src\\main\\kotlin\\app\\openscanner\\app\\shell\\OpenScannerShell.kt"
timestamp: 2026-10-19T22-48-17Z
slug: openscanner-app-shell-openscannershell-kt-61a75625
---
Method: design review only (detector not applicable, native platform)

Evidence: live emulator captures (Library, Sort sheet, Tools hub, Settings), committed Roborazzi goldens (camera, review, crop, document, selection bar, search, share, onboarding, settings), and a code inventory of all 28 feature modules (about 165 Compose files).

## Design Health Score

| # | Heuristic | Score | Key Issue |
|---|-----------|-------|-----------|
| 1 | Visibility of System Status | 2 | Undo snackbars are good, but Library, Document, Timeline, Storage, Diagnostics and Transfer show nothing while loading; Crash report and Licences flash a false "empty"; only Recipes has a progress bar |
| 2 | Match System / Real World | 2 | Strong plain copy at the core, but jargon and raw data leak: "primary:Download/bad.pdf", raw enum ids ("id card"), {date} tokens, "extra app.openscanner.extra.KEY", ASN, hOCR, ALTO, FDF/XFDF, IRN, "Sure: 85 %" |
| 3 | User Control and Freedom | 2 | Trash "Delete forever", camera "Discard", unfinished-scan discard, Rules delete and "Make a new key" have neither a confirm nor an undo; the Review inbox has no back control |
| 4 | Consistency and Standards | 1 | Three scaffolds, four screen-title sizes, X vs back arrow, confirm vs undo vs nothing, Share/Send/Export, Delete/Trash/Remove, "Done" meaning three things, colour/color |
| 5 | Error Prevention | 2 | Overwrite-in-place actions (Expert compression, Page workbench "Replace this document") rely on a hidden version snapshot; Inbox mode trashes originals unconfirmed |
| 6 | Recognition Rather Than Recall | 2 | Settings has 16 flat sections and no search (searchKeywords are declared and never read); the document selection bar hides Delete off-screen; the dock tucks away on scroll |
| 7 | Flexibility and Efficiency | 3 | Orb long-press modes, recent tools, recipes, rules, automation intents, bulk selection: rich, arguably too rich |
| 8 | Aesthetic and Minimalist Design | 2 | The core look is distinctive, but most screens are overloaded: 7 controls before the first document, 58 tools, about 130 settings controls, 14 share formats |
| 9 | Error Recovery | 2 | Good plain errors in places ("The export failed. Check that there is free space and try again."), but the viewer failure has only Back, Diagnostics goes blank on a read failure, Copy key and Add field fail silently |
| 10 | Help and Documentation | 2 | Lots of inline helper text, often too long (ID-photo guide 172 chars, MRZ error); no glossary or contextual help for the jargon; "separator sheet" is only explained in the camera |
| **Total** | | **20/40** | **Acceptable, at the floor** |

## Design Specificity Verdict

LLM assessment: The core loop is authored. The Library's wide Mona Sans title, the saffron glass orb, the paper texture, the leaning page stacks, the light-trace edge and the "Just scanned" eyebrow could only belong to this product. Past the core loop, that identity disappears. Tools, Settings, Money, Convert, Recipes, Rules, Shelves, PDF structure and Form designer are generic stacks of titled rows inside rounded cards, with hand-rolled headers, and could ship in any utility app unchanged. The product promised "no Tools drawer in v1.0" (docs/design/README.md), and it now has a 58-row Tools hub and 16 settings sections. The design system was sized for six screens and the app has about sixty. The onboarding shield is a category reflex (a security-app badge), not the Fold or paper-cut vocabulary used elsewhere.

Deterministic scan: not applicable (native platform).

## Overall Impression

The scanning core has a real point of view and good bones: plain-language copy, undo in the main flows, one accent, and motion that settles to a resting state. The problem is not taste. Feature growth has outrun the information architecture, and every new module added rows instead of being folded into the places where users already are. The biggest opportunity is a structural redesign, not a reskin: make tools contextual to the document in hand, collapse Settings into five groups with search, and let the Library show documents first.

## What's Working

- **Voice.** "Your scans stay on your phone", "Nothing leaves your phone except through the app you pick" and the password-gate copy are honest, specific and calm. This is the product's strongest asset; protect it.
- **Undo-first core.** Trash, page delete, restore, rename and filter changes in Library, Document and Review all offer undo instead of nagging dialogs.
- **Signature details at the core.** The orb as shutter, the light-trace edge, the cover-opens transition and the wide collapsing titles give the main loop a memorable identity, and every one of them degrades correctly under reduce motion.

## Priority Issues

**[P1] Feature sprawl has broken the information architecture**
- Why it matters: 58 tool rows in 8 groups (Scan alone has 16; "Scan a document" is listed twice), 16 flat settings sections with about 130 controls, three overlapping automation systems (Rules, Recipes, Automation), four "Import" entry points, four routes to make text searchable, Organize pages beside its superset Page workbench, and a whole Signature module with no entry point. Users cannot form a mental map, and power features drown the everyday ones.
- Fix: Make tools contextual: a document's "Do more" sheet ranked by document type (PDF, receipt, ID, book), with the hub reduced to roughly 10 start-from-nothing tasks plus search. Regroup Settings into five groups (Scanning and text; Library and naming; Sending and backup; Privacy and security; Look and about) and wire the existing searchKeywords to a search field. Merge Rules, Recipes and Automation into one "Automations" area with tabs. Fold Organize pages into the workbench, and delete or wire the Signature module.
- Suggested command: /impeccable distill (then /impeccable shape for the new IA)

**[P1] Destructive actions follow no policy, and some lose data unguarded**
- Why it matters: some deletes undo (Library, Document), some confirm (Search, folders, Person, Kit), and several do neither: Trash "Delete forever", camera "Discard" (deletes the whole session), unfinished-scan discard (purges), Rules delete, Automation "Make a new key", Crash report delete, Privacy ledger "Clear", pack "Remove", Form designer and Organize pages "Discard". Users cannot predict which tap is safe.
- Fix: one rule app-wide. Reversible actions get an undo snackbar; irreversible ones get a confirm that names the consequence; never neither. Add the missing loading states and progress bars in the same pass.
- Suggested command: /impeccable harden

**[P1] The Library home buries the library**
- Why it matters: seen live on a 720x1600 screen, Trash/Import/Tools pills, the count line, search, a gap, a 4-control toolbar ("Date modified" wraps onto two lines; "+" has no label), a huge "Just scanned" card and an "Opened from other apps" list showing raw URIs ("primary:Download/bad.pdf") all come before any of the 43 documents. When scrolled, the collapsed glass title bar is so transparent that rows read through "Library" and "Settings". List thumbnails are tiny and mostly white, which contradicts "documents are the hero". Repeated "rental-form" titles carry no distinguishing detail.
- Fix: redesign the home. Title plus search only at the top; move Trash and Import into an overflow menu and Tools onto the dock or into the document context. A compact "Just scanned" strip instead of the half-screen card. Outside files in their own section or behind a chip, with display names only. Raise the collapsed bar's opacity (or use a solid paper bar) so text never collides. Make the stack thumbnails big enough to read the page.
- Suggested command: /impeccable layout

**[P2] The design system has split into dialects**
- Why it matters: OsScreen (28sp title), OsLargeTitle (42sp), hand-rolled headlineSmall headers (Migration, History, Convert, Recipes, PDF structure, the Tools hub); X on the right vs a back arrow on the left for the same kind of screen; three text-field implementations; four section-heading implementations; 36dp chips used as primary choices; Color.Gray in the document grid (breaks dark mode); raw dp instead of OsSpacing. The Backup notice text sits flush against its card edge, and the sort sheet runs under the navigation bar (both seen live).
- Fix: one detail-screen scaffold and one header spec; a back arrow for navigation and X only for modal sheets; one text field; chips at 48dp touch height; spacing tokens enforced.
- Suggested command: /impeccable polish (after /impeccable audit)

**[P2] Vocabulary drift and jargon leaks**
- Why it matters: Share / Send / Export / Save to device / Share or send; Delete / Trash / Move to trash / Discard / Remove; "Done" for finishing an edit, a camera session and a mode; "QR code" (orb) vs "QR and barcode" (camera); "Merge PDFs" vs "Merge documents"; "Inbox mode" (Destinations) vs "Review inbox" (Suggestions); model / language pack / pack. Developer text reaches users: {title} tokens, "extra app.openscanner.extra.KEY", ".osbackup", hash bits ("3 of 64 bits different"), raw enum ids.
- Fix: a 30-word product glossary (Share for outbound, Sending for the queue, Trash for documents, Delete forever only in Trash, Scan for capture) applied to every string, with jargon explained inline or hidden behind "Advanced".
- Suggested command: /impeccable clarify

## Redesign candidates (beyond fixes)

1. **Library home**: documents first; see P1 above.
2. **Tools hub → contextual actions**: the document's "Do more" sheet ranked by type; a slim hub for start-from-nothing jobs (Images to PDF, Import, Convert a file).
3. **Settings**: five groups, search, and actions (Back up now, Open storage, Rule log, Sending list, printing labels) moved out of the settings list onto their own screens.
4. **Share sheet**: 14 format chips, size, range, PII check and More options all sit above the primary. Show PDF / Images / Text with a "More formats" disclosure; the golden shows the second chip row colliding with "Save to device".
5. **Camera chrome**: 15 modes in a carousel (cut off at "WI" in the golden) plus about 10 secondary chips in one scrolling row. Keep 5 modes on the carousel with a "More modes" sheet; group secondary controls into a settings sheet; raise 44dp controls to 48dp.
6. **Document screen**: top bar mixes the text buttons "Details" and "Edit" with icons; the Edit action appears three times and Delete three times; the selection bar's Delete is off-screen. Use icon top bar plus one overflow, and keep Delete always visible in selection.
7. **Automations**: Rules, Recipes and Automation become one area with tabs.
8. **Onboarding art**: replace the security shield with the product's own paper-cut page and orb.

## Persona Red Flags

**Jordan (first-timer)**: opens Tools to "make a PDF smaller" and faces 58 rows; must choose between "Compress PDF" and "Expert compression" (which offers "Subset fonts" and "Object streams"). In Settings, Scanning has "ASN labels", "Auto-capture window", "Keep session open" and "Hands-free page wait", three timers they cannot tell apart. Taps "Delete forever" in Trash and the document is gone with no confirm.

**Casey (one-handed, interrupted)**: the Library primary content starts below the thumb's comfortable reach after scrolling past the header; Trash/Import/Tools sit in the top corner. The camera's Torch and Close are 44dp at the top. Taps "Discard" in the camera's secondary row by accident and loses the whole session with no undo. The dock tucks away while scrolling, so returning to Settings means scrolling back up first.

**Sam (screen reader, keyboard)**: Diagnostics, Crash report and Licences announce their X as "Back"; the Review inbox has no back control at all. 36dp chips everywhere (lock timeouts, naming, formats, backup schedule). Annotate colour swatches have no confirmed labels. Loading states are silent: the Library, Document and Timeline say nothing while they load, and Crash report announces "No crash report" before the file is read.

## Minor Observations

- Splash is dark while the app runs light: a flash on every cold start. Cold start took about 14 s and the app hit "not responding" twice on the 2 GB AVD; check on a real mid-range phone before blaming the emulator.
- "00:11" on a document line reads as a duration, not a time of day.
- The dock-tucked orb sits over content rows (Settings "Restore from a backup", Library rows) with no scrim.
- Selected chips (Sort sheet, Search scope) are solid black slabs: heavier than anything else on screen.
- The Document dock's "Share" is a muted brown while Review's "Save page" is bright saffron: two accent tones for primaries.
- The Trash intro line and its empty state are the same sentence.
- "Privacy" and "Privacy & security" are adjacent separate sections; language packs are managed in both Privacy and Text recognition.
- Text recognition shows a hardcoded "1"; Privacy formats bytes by hand.
- DesignGalleryRoute is registered with no caller; confirm it does not ship.

## Questions to Consider

- What if the Library showed only documents, and everything else (import, trash, outside files, tools) lived one tap away?
- Which ten tools do 90% of people use? Does anything else need to be in a hub at all, or only on the document it applies to?
- Does a privacy-first scanner need three automation systems, or one good one?
- What would Settings look like if it had to fit on two screens?
- If the core loop is the brand, why do the other 50 screens not speak it?
