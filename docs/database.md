# The database

One Room 3 database, `openscanner.db`, owned by `core:database` (ADR-0014). One rather than one per feature
because the library and search query across features, and feature-private state that is never queried with
documents goes into that feature's DataStore instead.

**Current version: 10. Version 2 is the baseline — nothing below it ever shipped** (plan decision D6).

---

## 1. The migration policy

### The rule

**From version 2 on, every schema change ships a `Migration` and a test beside it.** A version never moves
on its own. That is the whole policy; the rest of this section is why.

### Why version 1 is not migrated

Version 1 was built during development and never left a development machine, so there is no install to
migrate. Writing a `Migration(1, 2)` would be writing code with no user, and an unused migration is worse
than none: it looks like it protects something.

`DatabaseFactory.create` therefore passes `fallbackToDestructiveMigrationFrom(1)`, and that entry exists
for exactly one situation — a database left by an earlier build on a developer's machine or an emulator is
recreated rather than failing to open. **No shipped install is below version 2**, so it cannot discard a
user's library.

It is deliberately **not** a bare `fallbackToDestructiveMigration()`. That form would let *every* future
version be dropped without a migration, which turns a forgotten migration from a crash in development into
silent data loss on a user's device.

### What is not tested

`DatabaseBaselineTest` asserts the version and the exact set of droppable versions — the *configuration*
the fallback fires from. It does **not** open a real version 1 database and watch it be recreated, because
preparing one on a device needs `PRAGMA user_version = 1` written through `androidx.sqlite`'s suspending
connection API, and that fixture's own correctness would need checking before it could prove anything.

Two dead ends, recorded so they are not repeated: `androidx.sqlite`'s `SQLiteConnection` has no `exec` (it
prepares statements), and **JDBC is not available on Android** — `DriverManager.getConnection("jdbc:sqlite:…")`
fails with `No suitable driver found`.

So the gap is *the fallback firing*, not its configuration. Closing it is worth doing before version 3
exists, because a wrong `fallbackToDestructiveMigrationFrom` produces "the app will not start after I
pulled", which is exactly the kind of failure that only appears on someone else's machine.

### Why the schema is exported

`core/database/schemas/1.json` and `2.json` are checked in. They are the record a migration is verified
against: `MigrationTestHelper` opens the old schema from the JSON and runs the migration forwards, so a
migration that produces a different schema from the one Room expects fails in a test rather than on a
device.

Version 1's JSON is kept even though version 1 never shipped, because it is what proves the fallback path
is the only thing standing between a version 1 file and a recreated database.

### Why there is no auto-migration here

Room can generate an `AutoMigration` for a column addition or a new table, and that is worth using when it
applies. It does not apply to the search index: an FTS virtual table is not something Room can infer,
because its `CREATE VIRTUAL TABLE` statement names the tokenizer. Getting that wrong produces an index that
silently matches nothing — a search that returns no results rather than an error — which is why version 2's
index is a hand-written entity and why every later change to it must be a hand-written migration.

---

## 1a. Schema versions

| Version | Phase | Change | How |
|---|---|---|---|
| 1 | — | Development only; never shipped | Dropped on open (`FALLBACK_FROM_VERSIONS`) |
| 2 | 1.1 | The baseline: documents, pages, OCR summary, versions, presets, FTS4 index (replaced in 7) | — |
| 10 | 2.1 | `folder` (new: a self-referencing tree, cascade on parent), `tag` (new, unique name), `document_tag` (new, cascade from either end) and `document.folderId` (nullable, no foreign key; the folder repository clears it in the same call that removes a folder). `document.pinned` and `document.color` were already there and need no column | Hand-written `MIGRATION_9_10` in `MigrationOrganize.kt`, because every statement is additive and the index names must match Room's; `MigrationOrganizeTest` (androidTest) |
| 9 | 1.16-03 | `document.asn` and `document.barcode` (nullable): the archive serial number from an `ASN<digits>` label and the first other code read on the document's pages, for finding a document by its paper label and for `{barcode}` in a file name | `AutoMigration(8, 9)`; `MigrationTest.migrate8To9…` |
| 8 | 1.14-03 | `document_fields` (new): what was read off a business card or a passport - documentId, kind (`contact` or `passport`), json, updatedAt - one row per document, deleted with it | `AutoMigration(7, 8)` (a new table); `MigrationTest.migrate7To8…` |
| 7 | 1.10-01 | `page_text` (new) holds each page's searchable text; `ocr_fts` (FTS4) is dropped; the FTS5 word index `page_text_fts` and trigram index `page_text_tri` are external-content tables over `page_text`, kept in step by three triggers (`SearchSchema`) | `AutoMigration(6, 7, spec = Migration6To7)` - the spec creates the FTS5 tables and triggers; a fresh install gets them from the database's `onCreate`. Nothing is copied from `ocr_fts`: the reindex worker rebuilds from each page's `ocr.json`. `MigrationTest.migrate6To7...` |
| 6 | 1.9-02 | `egress_entry` (new): the ledger of every request the app made or was refused - purpose, destination (a digest when refused), outcome, bytes sent and received, time - so it survives a restart | `AutoMigration(5, 6)`; `MigrationTest.migrate5To6...` |
| 5 | 1.7-09 | `barcode_scan` (new): what the barcode mode read - id, text, symbology, scannedAt - so a code can be found again; the person can delete one or clear the log | `AutoMigration(4, 5)` (a new table is the one change Room migrates unaided); `MigrationTest.migrate4To5…` |
| 4 | 1.5-04 | `document.coverThumb`: the first page's thumbnail copied onto the document, so the library list is one query | `AutoMigration(3, 4)`; `refreshCounters` keeps it current |
| 3 | 1.4-07 | `page.qualityFlags`, `page.qualityDismissed` (the capture-time quality check and the user's "keep it") | `AutoMigration(2, 3)`, both columns `DEFAULT 0`; `MigrationTest.migrate2To3…` runs it on the device with rows in both tables |

## 2. The tables

| Table | Entity | What it holds |
|---|---|---|
| `document` | `DocumentEntity` | One row per document, including drafts and trashed ones |
| `page` | `PageEntity` | One row per page; `recipe` is the JSON the model serialises |
| `ocr_result` | `OcrResultEntity` | The OCR record's summary; the words themselves live in `ocr.json` |
| `version` | `VersionEntity` | A snapshot's manifest, so history is reversible |
| `export_preset` | `ExportPresetEntity` | Saved export settings |
| `folder` | `FolderEntity` | The library's folder tree: id, parentId (null at the top), name, colour, createdAt, updatedAt. Written only by `FolderRepository`, which keeps it acyclic and its sibling names unique |
| `tag` | `TagEntity` | A tag's id and name; the name is unique (`index_tag_name`), and the repository compares it without regard to case |
| `document_tag` | `DocumentTagEntity` | Which documents carry which tags; the primary key is the pair, and a row goes with either end |
| `page_text` | `PageTextEntity` | Each page's text, title and document id; the record the indexes are built over |
| `page_text_fts`, `page_text_tri` | `SearchSchema` (raw SQL) | FTS5 virtual tables, external content over `page_text`: words (`porter unicode61 remove_diacritics 2`, `bm25` with the title weighted 4x) and substrings (`trigram`). Created by migration and `onCreate`, because Room cannot verify their tokenizers at build time |

### Two columns that are easy to get wrong

**`document.trashedAt`** is nullable, and `NULL` means "live". A document in the trash still has a row and
still has its files — that is the entire point of a trash — so **any query that decides what to keep must
include trashed documents**. Three bugs of exactly that shape have been found in this repository, the last
in 1.1-15, where the startup reconciliation deleted every trashed document's files. `DocumentDao` now has
`allIdsIncludingTrashed` and no filtered variant, because a query returning "ids to keep" that excludes
trashed documents has no correct caller.

**`page.pageIndex`** rather than `index`, because `index` is reserved in SQLite.

---

## 3. The indexes

| Index | Why |
|---|---|
| `document.trashedAt` | The trash list and the retention purge both filter on it |
| `document.updatedAt` | The library orders by it |
| `document.processingState` | The library shows in-progress documents separately |
| `page(documentId, pageIndex)` unique | A page's position in its document, and it must not repeat |
| `page.documentId` | Every page query filters on it |

---

## 4. Adding a change

1. Change the entity or entities.
2. Bump `OpenScannerDatabase.VERSION`.
3. Write the `Migration` and register it in `DatabaseFactory.create`.
4. Build, which regenerates `schemas/<new version>.json`.
5. Add a `MigrationTestHelper` test that opens the previous version's schema, runs the migration, and
   asserts the result validates.
6. Commit the entity change, the migration, the new schema JSON and the test **together**. A schema JSON
   committed without its migration describes a database no code can produce.

**A migration test belongs in `androidTest`, not the host lane.** The app uses `BundledSQLiteDriver`, and
`sqlite-bundled` ships only a Gradle module and a POM — no jar and no native library — because it is built
for Android ABIs. Under Robolectric it fails with `UnsatisfiedLinkError: no sqliteJni in java.library.path`.
A JDBC-backed alternative would use a different SQLite from the one the app ships, which is the one thing
the test must be about.

**Use plain identifiers for `androidTest` method names.** This project's host tests use backticked names
(`` fun `a page with no text` ``), which Kotlin compiles into synthetic classes whose names contain the
spaces. D8 rejects those:

```
D8: Space characters in SimpleName 'DocumentDaoTrashTest$a trashed document is still a known id$1'
    are not allowed prior to DEX version 040
```

---

## 5. Where things live

| | |
|---|---|
| Entities | `core/database/src/main/kotlin/app/openscanner/core/database/Entities.kt` |
| Search tables | `core/database/…/Entities.kt` (`PageTextEntity`) and `SearchSchema.kt` (the FTS5 tables and triggers) |
| DAOs | `core/database/…/` — one file per DAO |
| Database and factory | `core/database/…/OpenScannerDatabase.kt` |
| Exported schemas | `core/database/schemas/` |
| Instrumented tests | `core/database/src/androidTest/` |
| The repository over the DAOs | `core/data/…/document/DocumentRepository.kt` |

## 6. Search measurements (M1 1.10)

Emulator (API 36, x86_64), `SearchDaoDeviceTest`, a synthetic library of 10,000 pages of about 1 KB each. Logged under
the tag `SearchPerf`.

| | |
|---|---|
| SQLite | 3.50.1 from `sqlite-bundled`, with `ENABLE_FTS5` and the trigram tokenizer |
| Word query, 60 results | 46 ms |
| Prefix query, 60 results | 45 ms |
| Substring query (trigram), Latin or CJK | under 2 ms |
| One- or two-character scan, worst case (term on no page), 5,000 pages | 12 ms |
| Database size for 9.7 MB of text | 26.8 MB (the text once, plus both indexes) |

The plan's guide is 150 ms on an emulator; a device sign-off on a real phone is still open.
