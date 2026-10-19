# Milestone 7: Connected — implementation plan

| | |
|---|---|
| **Started** | 2026-10-19, on `feature/m2-m6` (M1–M6 merged and driven on the emulator) |
| **Roadmap** | [ROADMAP §10](../ROADMAP.md#10-milestone-7-connected) |
| **Requirements** | FR-SND-008, 009, 013–017 · FR-LIB-018, 019 · FR-WFL-004 · FR-INT-003–006 · FR-SEC-014 |
| **Not in this milestone** | Phase 7.2 *Self-hosted* (FR-SND-010, 011, 012), deferred by the owner on 2026-10-19 |

## Decisions

- **D1 · Sign-ins that need a registered client are built, tested and hidden until the client exists.** OneDrive,
  SharePoint, OneNote, Dropbox, Box, Google Docs and Google Sheets use OAuth 2.0 with PKCE through the system browser, the way
  Drive does (phase 2.4, spike S6). Their client ids are owner-provided Gradle properties (`openscanner.microsoftClientId`,
  `openscanner.dropboxAppKey`, `openscanner.boxClientId` + `openscanner.boxClientSecret`; Google reuses
  `openscanner.driveClientId`). Empty means `isOffered()` is false, so nothing in the UI shows the service. This follows the
  owner's 2026-10-18 rule for Drive ("hide UI until supplied"). Each service is contract-tested against a loopback server.
- **D2 · Services that need no registered client work now.** Notion takes an internal-integration token and a parent page.
  Slack takes a bot token (`files:write`, `chat:write`) and a channel id; an incoming webhook cannot carry a file. The person
  pastes these, and they are stored in the `SecretVault`. A destination that needs more than the file (a Markdown note, a
  Notion page, a Google Doc) reads the document by `UploadRequest.documentId`.
- **D3 · Evernote is not built.** Its API needs an OAuth 1.0a consumer key from Evernote, and new keys are issued only on
  request. It moves to 15.1 (more destinations).
- **D4 · Profiles are rows, and they are sent as ids.** A destination profile is a row in `destination_profile`
  (`MIGRATION_24_25`, schema 25). It is sent as the destination id `profile:<id>` (`DestinationIds.profile`), so the queue,
  the share sheet and a rule's *Send to* need no second path. The queue resolves the id to the profile's destination and its
  options (subfolder, format, naming template, compression preset, password, conflict policy). A profile's password is a
  vault secret, never a column.
- **D5 · Conflicts are the destination's job.** `UploadRequest.conflict` is `KEEP_BOTH`, `REPLACE` or `SKIP`. A retry of the
  same content is never a conflict: it is recognised by hash, as before.
- **D6 · `DestinationPolicy` is the single gate for managed configuration and the offline build.** The share sheet, the
  settings, the Sending list, the queue and the rule planner all ask it. A destination it refuses is treated like one that
  is not offered.
- **D7 · A backup is the database file plus the files, encrypted with a passphrase.** The format is `.osbackup`: a ZIP of
  `manifest.json`, the checkpointed Room database and the app's document files. It is sealed with AES-256-GCM in 1 MiB
  segments (STREAM construction, segment counter and last-segment flag in the nonce), under a key derived with
  PBKDF2-HMAC-SHA256 (600,000 iterations, random 16-byte salt). Keystore-bound secrets (sign-ins, the app lock) are
  device-bound, so they are left out, and the restore says so. A restore replaces the database and the files, then restarts
  the app. An older schema migrates on open, and a newer one is refused. Scheduled backups keep their passphrase in the
  `SecretVault` and go to any upload destination or chosen folder through the upload queue.
- **D8 · Migration import is name-based, not format-based.** CamScanner, Adobe Scan, Genius Scan and Lens all export plain
  PDFs and JPEGs, in a folder or a ZIP. The importer walks a chosen tree or ZIP. It turns each PDF into a PDF document and
  each folder of images into one scanned document. It takes the title and date from the exporter's own file-name pattern,
  falling back to the file's modified time. It runs in a foreground worker in batches, and OCR follows through the normal
  pipeline.
- **D9 · The LAN server lives in `core:security`.** It is the only module allowed sockets (LayeringTest). It binds to the
  Wi-Fi address only, serves only peers on the same subnet, asks for a 6-digit PIN with a lockout, expires after 10 minutes
  idle, and is stopped by the screen that started it (`DisposableEffect` / `onStop`). Every request it serves is recorded in
  the egress ledger under `LOCAL_TRANSFER`.
- **D10 · Automation is opt-in and keyed.** Commands (scan, export, upload, query) are accepted only while *Automation* is on
  in Settings. The caller must also hold `app.openscanner.permission.AUTOMATE` (a dangerous permission the person grants)
  or pass the automation key the person copied from Settings, which is compared in constant time. Events (*scan finished*,
  *OCR done*) are sent only to the packages the person picked. OCR text is included only if they allow it.
- **D11 · AppFunctions waits.** The AppFunctions Jetpack library is alpha and API 36 only. The "Scan a document" voice action
  uses App Actions (`shortcuts.xml` capability) and the static shortcut. Library titles go to platform AppSearch on API 31+.
  AppFunctions moves to 13.2 (command bar).
- **D12 · `fossOffline` is a third flavour.** It removes `INTERNET` with `tools:node="remove"`, sets `BuildConfig.OFFLINE`
  (egress consent pinned to `None`, `DestinationPolicy` limited to `LOCAL_ONLY_IDS`, and pack download UI hidden in favour
  of sideload), and has a manifest gate task that fails if any merged manifest still asks for `INTERNET`.
- **D13 · Managed configuration is read through `RestrictionsManager`** (`app_restrictions.xml`). Its keys are
  `allowed_destinations`, `disable_cloud`, `disable_ai`, `force_app_lock`, `force_secure_screen`, `disable_wifi_transfer`,
  `default_email_recipient` and `allow_audit_export`. Preset servers and KeyChain client certificates go with 7.2, which is
  deferred, because only self-hosted servers use them. It is tested with an in-tree device-owner tool, `tools/test-dpc`
  (built like `tools/scan-caller`), so no TestDPC APK is downloaded.

## Phase map and owners

| Work package | Phase | Owns (new or edited) |
|---|---|---|
| A · Profiles | 7.1 (FR-SND-008) | `core/model` profile model, `core/database` entity + DAO + `MIGRATION_24_25`, `core/data` repository, `feature/sendto/impl` (share chips, settings editor, queue resolution, policy filtering), `feature/rules/impl` *Send to* picker, conflict policy in `destinations/folder` |
| B · Microsoft | 7.1 + 7.4 (FR-SND-009, 014) | `destinations/microsoft` (OneDrive, SharePoint, OneNote) |
| C · Dropbox and Box | 7.1 (FR-SND-009) | `destinations/dropbox`, `destinations/box` |
| D · Backup | 7.3 (FR-SND-013) | `feature/backup/impl` |
| E · Migration and open export | 7.3 (FR-LIB-018, 019) | `feature/migration/impl` |
| F · Apps | 7.4 (FR-SND-014, 015) | `destinations/notion`, `destinations/slack`, `destinations/obsidian` |
| J · Google apps, contacts and calendar | 7.4 (FR-SND-014, 017) | Google Docs and Sheets plus the conflict policy inside `destinations/drive`; vCard/ICS writers and their actions in `feature/document/impl` |
| G · Local transfer | 7.4 (FR-SND-016) | `core/security/.../lan/`, `feature/transfer/impl` |
| H · Automation and system | 7.5 (FR-WFL-004, FR-INT-003, 006) | `feature/automation/impl`, `feature/provider/impl`, `gradle/libs.versions.toml` (AppSearch only), `docs/integrations/automation.md` |
| I · Enterprise and offline | 7.6 (FR-INT-004, 005, FR-SEC-014) | `core/enterprise` (new core module), `build-logic` flavour, `app/src/fossOffline/`, `tools/test-dpc` |

The orchestrator does the shared wiring: `AppContainer`, `AppGraph`, `ShellContributions`, `OpenScannerApplication`, the
app manifest, worker registration, `LayeringTest` and the phase docs.

## Status

See [STATE.md §0d](STATE.md) once the milestone is built and driven.
