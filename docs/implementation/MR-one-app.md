# Milestone R: One app — implementation plan

| | |
|---|---|
| **Started** | 2026-10-20, on `feature/m2-m6` (M1–M7 built and driven on the emulator, tip 8e7ec665) |
| **Roadmap** | [ROADMAP §10a](../ROADMAP.md#10a-milestone-r-one-app) |
| **Design sources** | [Redesign plan](../design/2026-10-redesign-plan.md), area plans in `design/explorations/2026-10-redesign/plan/`, board mockups in `…/sections/` |
| **Picks** | N2 L2 T2 A2 D2 H2 C1 R2 S2 X2 O2 Y1 Y2 P2 W1 W2 (no Maybe, no No) |

The ROADMAP's "calls where the picks overlap" win over the area plans. The decisions below settle what the ROADMAP left
open, and the open questions at the end of each area plan.

## Decisions

- **D1 · How it is built.** Agents work in the main checkout, each owning disjoint files, and run no Gradle (the owner's
  rule: no parallel builds). The orchestrator owns the shared wiring (`app/**`, `OpenScannerDatabase`, Konsist) and runs one
  serial compile after each wave, then one full build, the host tests, and the emulator rounds at the end.
- **D2 · Schema numbers.** `MIGRATION_25_26` the generic Trash (`trash_item`, R.2); `MIGRATION_26_27` `documents.first_line`
  and `documents.source_app` (R.5); `MIGRATION_27_28` the automation table, converted from rules and recipes (R.7).
  VERSION ends at 28. Everything else (pinned camera modes, recent share targets, the last document view, pending deletes)
  is preferences, not schema.
- **D3 · One Trash, two stores.** Documents keep their `trashedAt` column (already a 30-day Trash). Every other removable
  kind (pages, camera sessions, automations, the automation key, destinations and profiles, barcode history, Home pins,
  language packs) writes a `trash_item` row: kind, the owner's reference, a display title, a small JSON payload, deleted
  at. Each kind has a `TrashKindHandler` (put back, delete forever, label), contributed by the feature that owns the kind.
  The Trash screen lists both stores in one list with filters All, Documents, Pages, Other, each row with kind and days
  left. The purge worker purges both after 30 days. Storage counts Trash.
- **D4 · Undo.** Every delete acts at once and offers Undo for 8 s with a countdown ring. Undo puts the thing back from
  Trash, so a process death during the window leaves it in Trash, never half-deleted. Overwrites (Make smaller in place,
  Replace this document) offer Undo backed by Versions. A pending-delete helper persists its id for the few undoable
  actions that have no Trash home, and settles them on the next start.
- **D5 · Confirms.** Only "Empty Trash" and "Delete forever" confirm things that can come back. Privacy activity and crash
  reports stay outside Trash and confirm with a `ConfirmSheet` that names the thing. Closing the camera with unsaved
  pages asks "Save 4 pages" / "Discard"; the camera's Discard sends the session to Trash with Undo (ROADMAP call).
- **D6 · Words.** The glossary below is the vocabulary. British spelling everywhere, theme names included (the open W1
  question, decided yes: no US translation is planned). Where the area plans disagree: "Save to phone" (R.9's words) is the
  local destination inside Share; "QR and barcode"; "Merge documents"; "Suggestions"; "Move to a folder after sending".
  The Review's one finishing action reads "Save 3 pages" (the glossary's "edits end with Save", R2's one finish); the
  camera's own button stays "Done" because it only leaves capture for the Review.
- **D7 · Dock.** Library · Find · orb · Tools · Settings, labelled "Find" and "Tools". The dock slims to 44 dp on scroll
  and never hides, replacing idea 11's tuck (the owner picked N2 knowing this). Below 360 dp or at large font scales the
  labels drop and the stops keep content descriptions.
- **D8 · Recent share targets** are recorded locally from the app's own shares (the chooser's chosen-component callback),
  never read from the system, and listed in Share's "Where to?". Clearing them is a Settings row.
- **D9 · The document view** opens on the pages (D2's pager) and remembers the grid toggle per install.
- **D10 · Automations** (A2): rules and recipes convert into one `automation` table in `MIGRATION_27_28`; the old tables
  stay for one release, unread, so a downgrade cannot lose them. Recipe JSON export writes the new shape with a format
  version; import reads both the old recipe files and the new shape.
- **D11 · First run** (O2): the first scan uses Document mode with modes hidden; the empty Library says how to turn the
  camera on when it was denied.
- **D12 · Expert compression** is reached from Make smaller › Advanced and by the tool search; it leaves the Tools list.
- **D13 · Settings groups** use S2's five names: Scanning and text, Library and naming, Sending and backup, Privacy and
  security, Look and about. The automation key and app permissions live with A2's "another app asks" trigger under Tools;
  Settings › Library and naming keeps a link row to Automations (ROADMAP call).

## Glossary (W1, with the ROADMAP's calls applied)

| Today | One word | Rule |
|---|---|---|
| Share, Share to an app, Share or send, Send to, Export | **Share** | The one verb for sending a copy out. The button names the result: "Share PDF". |
| Send queue, Transfer | **Sending** | The noun for copies on their way. |
| Save to device | **Save to phone** | A place inside Share, never a separate button. |
| Delete, Move to trash, Trash (verb) | **Delete** | Means "to Trash". The snackbar says "In Trash", with Undo. |
| Delete forever | **Delete forever** | Trash only. The only irreversible delete word. |
| Discard | **Discard changes** | Only for unsaved edits. The camera's Discard names its pages. |
| Remove | **Remove** | Takes something off a list; the thing itself stays or can come back. |
| Clear | **Clear** | Only empties an input. "Clear activity" becomes "Delete activity log". |
| Done (edit, camera, mode) | **Save / Save 4 pages / Done** | Edits end with Save. Done only leaves a mode. |
| QR code, QR and barcode | **QR and barcode** | Everywhere (the owner's mode answer). |
| Merge PDFs, Merge documents | **Merge documents** | |
| Inbox mode | **Move to a folder after sending** | Nothing goes to Trash after sending. |
| Review inbox | **Suggestions** | The Library's strip reads "3 suggestions to review". |
| Model, language pack, pack | **Language pack** | Model names live behind Advanced. |
| Version history, Undo history, Keep versions | **Versions** | The setting is "Keep versions for 30 days". |
| Undone, Taken back, Restore undone | **Undone** | The past of Undo. |
| color, Recognized | **colour, recognised** | British spelling everywhere. |
| `{title}`, `{date}` | **Title, Date chips** | Tokens show as labelled chips, never braces. |
| .osbackup | **OpenScanner backup** | The extension shows only behind Advanced. |
| extra app.openscanner.extra.KEY | **(Advanced)** | The front says "Apps you allow can scan and share with this key". |
| "Sure: 85 %", "3 of 64 bits different", "id card" | **Likely / Very likely, a reason sentence, ID card** | Show the judgement and a reason, not the score. Raw ids map to labels. |

## Waves and packages

| Wave | Package | Phase | Owns |
|---|---|---|---|
| 1 | R1a · Visual foundations | R.1 | `core/designsystem` components (chips, `OsMenu`, `ConfirmSheet`, states kit, dock fade), `core/ui` (`LargeTitle.kt`, `OsScreen.kt`, `OsWorkbench`, `AdvancedRow`), design gallery |
| 1 | R1b · Behaviour foundations | R.1 | `Snackbar.kt` `UndoHost` (8 s ring), `UndoLocal.kt`, pending-delete store, `WorkLedger` in `core/domain/work` |
| 2 | R2 · Nothing lost by accident | R.2 | `trash_item` + DAO + `MIGRATION_25_26`, `TrashKindHandler` SPI, the shared Trash screen, the 22 destructive actions |
| 2 | R3 · One word for one thing | R.3 | string values in every `strings.xml`, the glossary test, raw-id labels, the W2 Advanced table |
| 3 | R4 · Four stops and Find | R.4 | shell dock/rail, `core/navigation` routes, `feature/search`, work chip |
| 3 | R5 · The desk | R.5 | `feature/library`, `firstLine`/`sourceApp` + `MIGRATION_26_27` |
| 3 | R9 · Where to first | R.9 | `feature/sendto/impl` share sheet |
| 3 | R10–12 · Camera, darkroom, first scan | R.10–R.12 | `feature/camera`, `feature/editor`, `feature/onboarding` |
| 3 | R7 · One automation model | R.7 | `feature/rules`, `feature/recipes`, `feature/automation`, `MIGRATION_27_28` |
| 4 | R6–8 · Do more and the pages | R.6, R.8 | `feature/document`, `feature/tools`, document actions in tool modules |
| 4 | R13 · Five rooms | R.13 | `feature/settings`, every settings section |
| 5 | R14 · Workbenches | R.14 | every tool screen, split by module group |
| 6 | R15 · Proof | R.15 | goldens, TalkBack / 200 % font pass, emulator rounds, a fresh critique |

Each package's report and decisions go to `docs/implementation/phases/R.N-<slug>.md`.
