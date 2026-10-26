---
target: all the pages in the app
total_score: 27
max_score: 40
na_heuristics: 
p0_count: 1
p1_count: 3
target_identity: "file:B:\\Github Projects\\OpenScanner\\OpenScanner\\app\\src\\main\\kotlin\\app\\openscanner\\app\\shell\\OpenScannerShell.kt"
target_fingerprint: "sha256:824ba0c97adf33985bbbae35bf8a6538abd405536c4cd08b3cbb23ae9d1915f3"
target_path: "B:\\Github Projects\\OpenScanner\\OpenScanner\\app\\src\\main\\kotlin\\app\\openscanner\\app\\shell\\OpenScannerShell.kt"
timestamp: 2026-10-26T16-42-49Z
slug: openscanner-app-shell-openscannershell-kt-61a75625
---
Method: design review only (detector not applicable, native platform)

Evidence: the R8 release APK (foss x86_64, built 2026-10-21 23:02, current with the source) driven live on the OpenScanner_Dev emulator (720x1600, light and dark, 200 % font), about 45 screens and states, plus code reads to confirm three findings. Not driven: PDF and page viewers, Table, Verify, Form designer, PDF structure, ID photo, Barcode history, expense editor and ledger, Inbox, Sending, profile and automation editors, recipe run, lock screen, scan-for-result, migration import, crash report, and the page tools blocked by P0 #1.

## Design Health Score

| # | Heuristic | Score | Key Issue |
|---|-----------|-------|-----------|
| 1 | Visibility of System Status | 3 | Undo, "Document in Trash", "Saved 3 pages", size estimate all work; the document header still says "saved 4:58 PM" after a 5:07 save; the empty Library's "camera is off" notice sits under the dock |
| 2 | Match System / Real World | 3 | Glossary mostly landed ("Likely", "QR and barcode", "Save to phone"); leaks remain: "Imported 2026-10-26 16:57" names, "ru, uk, be, bg", "205 kB / 2.1 MB", "Auto (Whiteboard)" on a letter, "Scanned: From a file" |
| 3 | User Control and Freedom | 3 | Trash with Put back, 30 days left, camera close names its pages; but system Back in Crop exits the whole Review |
| 4 | Consistency and Standards | 2 | Five header layouts (Back on the right in Storage, Diagnostics, Licences, Backup); four date formats; three different errors for one cause; "Done" then "Save 3 pages" then "Keep it" |
| 5 | Error Prevention | 2 | Do more offers Fill and sign, Edit content and Make smaller on scanned documents where they cannot work; Backup's button is live before a passphrase exists |
| 6 | Recognition Rather Than Recall | 3 | Settings and tool search with breadcrumbs, labelled dock; colour labels are words with no swatch; four identical "Change" links in Share |
| 7 | Flexibility and Efficiency | 3 | Tool search, automations, orb modes, multi-select |
| 8 | Aesthetic and Minimalist Design | 3 | Settings and Tools are far calmer; Library spends half the screen before the first document; meta subtitles describe the IA instead of the job |
| 9 | Error Recovery | 2 | Error copy is well written, but the false "This document's file is missing" tells a user their file is gone and points to an empty Versions |
| 10 | Help and Documentation | 3 | Reasons on suggestions, inline explanations, "Also try dark, languages or sound" |
| **Total** | | **27/40** | **Acceptable, top of the band** |

## Design Specificity Verdict

LLM assessment: Milestone R did what the last critique asked. The IA is now authored: four stops and an orb, a Do more sheet on the document, Tools reduced to "start from nothing", Settings as five rooms whose cards report live state, one Trash with kinds and days left, Suggestions that show the crop they read from. The voice is still the product's best asset. The visual identity has not followed the IA outward: past the Library, camera and Review, screens are stacked rounded cards with generic icons reused across unrelated meanings (the paper plane is Share, Email, Share with a computer and Copy library to a folder; the pages icon is Library, Photos, Images to PDF, Table and Report; the pencil is Fill and sign and Edit content). Colour labels are named but never shown. The craft floor (insets, clipping, header pattern) has slipped in a way the 2026-10-19 build did not show.

Deterministic scan: not applicable (native platform).

## Overall Impression

A real step up, from 20 to 27. The structure is now right and the remaining problems are mostly execution: one broken tool family, a cluster of window-inset and clipping bugs, and drift in headers, dates and finish words. The biggest opportunity is a single polish pass on the shared scaffolds (top bar, sheet, workbench, dock padding), because most visual defects come from four components, not forty screens.

## What's Working

- Settings rebuilt as five rooms whose cards report state ("Nothing has left this phone. · App lock is off"), with search that lands on the setting and shows a breadcrumb.
- One destructive policy, applied: delete goes to Trash with Undo; Trash shows kind and days left with Put back and Delete forever; closing the camera says "Discarding puts it in Trash for 30 days."
- Suggestions earn trust: the source crop, a reason sentence and "Likely" instead of a score.

## Priority Issues

**[P0] PDF tools are offered on scanned documents and fail with a false "file is missing"**
- Why it matters: Do more lists Fill and sign and Edit content first, and All tools offers Make smaller; on both documents tested (a camera scan and an import) all three failed, with three different messages ("This document's file is missing ... Look in Versions", "This document has no PDF file.", "This PDF could not be opened / The file for this document is missing."). DocumentRepository.pdfFile only returns a file for PDF-kind documents, so this hits every scan. Signing a scanned form is a core job, and the error tells the user their file is lost.
- Fix: build the PDF from the pages on demand before opening a PDF tool (or gate by DocumentKind until then), and route every "no PDF" case through one honest message.
- Suggested command: /impeccable harden

**[P1] Window insets and clipping broken on shared scaffolds**
- Why it matters: in every Settings room and Settings search, Back and Search sit on top of the status bar clock and battery. The document's Text / Details / To do sheet is drawn behind the navigation bar. Content sits under the dock with no bottom padding: the Settings footer, and the empty Library's "The camera is off ... Open settings" notice, which is the only way out for a user who skipped the camera. Find's section headings start at x = 0. Clipped text: Find's empty title, Images to PDF's "No…", Crop's "Cancel".
- Fix: fix it once in the shared top bar (statusBars inset), the sheet (navigationBars inset) and a dock-height content padding token, then re-record goldens.
- Suggested command: /impeccable polish

**[P1] Accessibility regressions in the new components**
- Why it matters: when the dock slims on scroll its four stops have an empty content description (checked in the accessibility tree), so TalkBack reads unlabelled buttons, against D7. In dark theme the workbench empty-state text is near-white on a white page (Merge, Images to PDF), so the instructions disappear. At 200 % font the Settings two-column grid breaks words ("Auto-capt / ure", "recognitio / n"); Application kits chips break "Identi / ty check".
- Fix: keep the labels as content descriptions in the slim dock; give the empty page an ink colour pinned to the paper, not the theme; drop to one column and use flowing chip rows at large font scales.
- Suggested command: /impeccable audit

**[P1] Consistency drift: headers, dates, names and finish words**
- Why it matters: five header layouts (inline back; back centred against a title block in Trash and Automations; Back on the right in Storage, Diagnostics, Licences and Backup; giant titles on Library and Settings but not Tools and Find; status-bar collision). One document header shows "Imported 2026-10-26 16:57" and "saved 4:58 PM"; elsewhere "Scan 26 Oct 17:11", "Oct 26, 2026, 4:57 PM", "2026-10-01 to 2026-10-31". Documents keep timestamp names although Suggestions found "Northwind Insurance AG" / "Policy renewal notice" and Settings says names come from date, issuer and title.
- Fix: one top-bar component with Back leading; one date formatter from the locale (24-hour follows the phone); apply the naming pattern on save.
- Suggested command: /impeccable polish, then /impeccable clarify

**[P2] Flow seams in scan, review and share**
- Why it matters: system Back in Crop skips the Review and lands on the Document. "Save 1 page" in the camera close sheet opens the Review rather than saving. Finishing takes Done, then "Save 3 pages", then a "Keep it" card over a "Saved 3 pages" snackbar. Share says "Share to Save to phone", lists Save to phone twice, and hides Notion behind the footer buttons. Backup puts "Back up now" above the passphrase and shows "At least 8 characters" in red before typing.
- Fix: Back cancels the crop; the close sheet's Save saves; one finish step with one confirmation; name the share button by the result; order Backup as passphrase, then action; validate on blur.
- Suggested command: /impeccable distill

## Persona Red Flags

**Jordan (first-timer)** imports an insurance letter. The document title truncates to "Imported 2…". Edit shows "Auto (Whiteboard)" and a Retake button for a page that never came from the camera. Do more, Fill and sign: "This document's file is missing." Jordan believes the letter is gone.

**Sam (TalkBack, large text)** scrolls Tools; the dock becomes four unlabelled buttons. In a Settings room, the Back target overlaps the system clock. In dark theme, Merge's only instruction is invisible. At 200 %, Settings cards read "recognitio n".

**Riley (stress tester)** presses Back in Crop and loses the Review. Saves at 5:07; the header still says "saved 4:58 PM". All tools says "six groups" and shows seven plus Advanced. Expenses shows a "Total" heading with no total. Settings says names come from issuer and title; no document is ever renamed.

## Minor Observations

- Library: "October 2026" and "Today" stack as two same-weight headings; only two documents above the fold at 720x1600; a search icon duplicates Find; "Newest" (sort) looks like a filter chip; the imported letter's thumbnail is cropped on the left.
- Library menu: "Show as a list" sits under the Folders heading.
- Import: asks how to keep PDFs before files are chosen; the done screen has no thumbnail; Done and X both close.
- Document: "Searchable text" status looks like a button; Details colour labels have no swatches; "Scanned: From a file".
- Review: page dots, not the page strip in docs/design/README.md; a stray page sliver at the left edge of the save summary.
- Crop: "Include more" is an unlabelled "+"; title "Adjust edges" against a button called "Crop".
- Camera: "Find a page" is pale text with a glow, low contrast on bright scenes; the mode strip and the dark dock show blocky dark rectangles behind the glass (check on a device); the level control is an unlabelled glyph.
- Camera settings: "Two sides" is styled like a section heading; "Turn the stack" and "Sheet by sheet" are not explained.
- Share: four "Change" links with no object; the personal-numbers note refers to a "Share PDF" button that is not on that screen.
- Find: "Save as smart folder" sits above the answer and results.
- Tools / All tools: subtitles describe the IA ("Every tool, in six groups. Advanced is last.") instead of helping choose.
- Expenses: a header "+", "Add an entry" and "Read a receipt" (two saffron buttons, against "one accent per screen").
- Kits: "205 kB / 1.0 MB / 2.1 MB" presets read like a units bug; language packs list "ru, uk, be, bg".
- Storage promises "empty what can be made again" and offers no action.
- Look and about: Ink, "true black", previews as a white phone.
- Settings home: "Named by Date, issuer" (capital D).
- Two ANRs on the emulator when the app came back from the background: RenderThread was compiling GL programs over the emulator pipe. Likely emulator-specific; check resume on the owner's phone.

## Questions to Consider

- What if a scan simply were a PDF the moment a PDF tool asks for one, so the document kind never reaches the user?
- Do Library and Find need separate search entries, or should the Library title bar give that space to documents?
- What would one top bar, one sheet and one workbench, used everywhere, remove from the next fifty screens' worth of bugs?
