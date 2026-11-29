# Redesign plan (October 2026)

Status: **picked 2026-10-20; planned as [Milestone R: One app](../ROADMAP.md#10a-milestone-r-one-app) (v1.7).**
Nothing is built yet.

**The owner's picks:** N2, L2, T2, A2, D2, H2, C1, R2, S2, X2, O2, Y1, Y2, P2, W1, W2 (no Maybe, no No). They are bolder
than the recommended set below in seven places (L2, A2, D2, H2, R2, X2 and P2 instead of L1, A1, D1, H1, R1, X1 and P1),
and they add Y2 and W1. Where picks overlap, the calls in the ROADMAP's Milestone R section win over the area plans.
**The owner's answers:** first line of text shown except on sensitive documents; carousel modes Receipt, ID card,
Document, Book, QR and barcode; Inbox mode becomes "Move to a folder after sending"; plan as a milestone first.

The 2026-10-20 critique scored the app 20/40: the scanning core has a clear voice, but the
50-odd screens around it grew faster than the structure holding them. Three P1 issues: feature sprawl broke the
information architecture (58 tools, 16 settings sections, three automation systems); destructive actions follow no
rule and some lose data unguarded; the Library home buries the documents.

The owner chose: a board of options plus this written plan; two or three options per area, safe to bold; merge and
hide, cut nothing; navigation open to anything; carry Quiet glass through every screen; plan before code.

## Where things are

| What | Path |
|---|---|
| The board (live mockups, Yes/Maybe/No picks) | `explorations/2026-10-redesign-board.html` at tag v1.0.2 (published as a private artifact; picks saved in its `redesign/picks` doc) |
| Board sources: kit, sections, build script | `explorations/2026-10-redesign/` at tag v1.0.2 (`python build.py`; `sh shot.sh NN` renders one area) |
| Per-area plans | `explorations/2026-10-redesign/plan/01-navigation.md` … `08-systems.md` at tag v1.0.2 |

| Area | Options | Plan |
|---|---|---|
| Navigation and structure | N1 one More menu · N2 four stops (Library, Find, Tools, Settings) · N3 the orb is the only door | [01](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/01-navigation.md) |
| Library home | L1 ruthless order · L2 the desk · L3 three piles | [02](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/02-library.md) |
| Tools and automations | T1 six groups · T2 tools live on the document · T3 say what you want · A1 one Automations screen · A2 one model | [03](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/03-tools.md) |
| Document and Share | D1 one bar · D2 the pages are the screen · D3 the reading desk · H1 three choices, one size line · H2 where to? | [04](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/04-document.md) |
| Camera and Review | C1 five modes · C2 the camera picks the mode · C3 bead dial · R1 one finish · R2 the darkroom | [05](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/05-capture.md) |
| Settings | S1 five groups, one page · S2 five rooms with status lines · S3 settings that answer questions | [06](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/06-settings.md) |
| Every screen and onboarding | X1 OsScreen v2 · X2 the workbench · X3 tools as a sentence · O1 paper-cut pages · O2 the first scan | [07](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/07-identity.md) |
| Safety, states and words | Y1 one rule · Y2 nothing deleted at once · Y3 every document has a rewind · P1 states kit · P2 work chip · W1 glossary · W2 glossary plus Advanced | [08](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign/plan/08-systems.md) |

## The recommended set (before the picks; kept for the record)

N2 (with Find matching actions) · L1 (with L2's first line of text and month bar) · T2 (T1's groups as All tools) ·
A1 · D1 · H1 · C1 · R1 · S2 (with S1's opaque bar) · X1 (X2's page-as-hero on look-changing tools) · O2 · Y1 · P1 · W2.

Calls made where the area leads disagreed:

- The slim tools hub is the Tools stop on the dock (N2); its six jobs are T2's.
- Camera Discard gets Undo for 10 s (C1, and Y1's own rule); closing with unsaved pages asks first.
- Expenses and Warranties sit under Tools, Money; IDs and cards in Find, "Show a card".
- Automation apps (Tasker and friends) become the "Other apps" tab of Automations, not a Settings group.
- The Library shows a review strip only while suggestions wait; the Sending list sits in its More menu with a count.
- Expert compression moves under Make smaller, Advanced.
- N2 replaces "the dock tucks into the orb" (idea 11) with a dock that slims and stays. The owner decides; N1 keeps it.

## Build order (superseded by Milestone R's phases R.1–R.15)

1. **Foundations** in `core:designsystem` and `core:ui`: solid collapsed title bar, quiet selected chips, 48dp chips,
   OsScreen v2 and the tool-screen layout, the states kit, the confirm sheet and held-delete undo, the glossary lint
   test, the Advanced row.
2. **Nothing lost by accident**: Y1 across the 22 destructive actions, Discard with Undo, missing loading and failed
   states. Ships on its own.
3. **The shell and the Library**: dock and rail, Find, Library L1 (needs `firstLine` and `sourceApp` plus a migration).
4. **The document and its tools**: D1, Do more ranked by type, the Tools stop, Share H1, Automations A1. Unify tool
   labels first.
5. **Capture**: C1 and R1, then onboarding O2 (needs C1's first-run mode).
6. **Settings and the other screens**: S2 on row-level search; every tool screen onto OsScreen v2.

Later candidates: N3's sheet, L2, T3, A2, D2, H2, C2, R2, X2 everywhere, Y2, P2.

## Open questions for the owner

Answered on 2026-10-20: the dock slims and stays (N2 picked); first line hidden on sensitive documents; the proposed
five modes; "Move to a folder after sending". Still open: British spelling everywhere (W1 assumes yes), and the
remaining questions in each area plan, to settle when its phase starts.
