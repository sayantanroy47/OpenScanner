# 0010. Room 3 with FTS5 on the bundled SQLite, and typed DataStore

- Status: Accepted
- Date: 2026-10-06
- Related: ARD §7.6 Search, ARD §7.7 Settings, ARD §17 Build; PRD FR-OCR-007, FR-LIB-007

## Context
v1.0 needs full-text search over titles and OCR text that is diacritic-insensitive, matches partial words
and CJK, and answers in under 150 ms on 10 k pages (FR-OCR-007, FR-LIB-007). The ARD planned Room 2.x on
the bundled SQLite driver, with FTS5 tables written in raw SQL.

Room 3.0 went stable on 1 Jul 2026 and is at 3.0.3. It lives in a new `androidx.room3` package, is
KSP-only and coroutine-only, requires an `SQLiteDriver`, and adds a first-class `@Fts5` annotation with a
`TOKENIZER_TRIGRAM` constant. `androidx.sqlite:sqlite-bundled` 2.7.1 provides `BundledSQLiteDriver`
(with `@FastNative` JNI since 2.6.2). On androidx-main the bundled SQLite is 3.53.4, compiled with FTS5
and without ICU.

For settings, Proto DataStore needs the protobuf Gradle plugin and runtime. Typed DataStore with a
kotlinx.serialization serializer gives the same guarantees without them.

## Decision
- Use **Room 3.0.3** (`androidx.room3`) with **`BundledSQLiteDriver`** from `sqlite-bundled` **2.7.1**
  on every API level, so search behaves the same everywhere.
- Search uses **two `@Fts5` tables**:
  - a word table with `unicode61 remove_diacritics 2` and prefix indexes, ranked with `bm25()`, for word
    and prefix search;
  - a substring table with the `trigram` tokenizer, for partial-word and CJK matching.
- One- and two-character CJK queries fall back to a `LIKE` scan, because trigram can't match fewer than
  three characters. If that is too slow, a custom tokenizer is loaded through
  `BundledSQLiteDriver.addExtension` (Signal's AGPL FTS5 tokenizer is license-compatible).
- A test asserts `sqlite_version()` and `pragma compile_options` (FTS5 present) for the released
  `sqlite-bundled` artifact, because its SQLite version isn't documented.
- Semantic search (v1.1+) loads `sqlite-vec` through the same `addExtension` hook.
- Settings use **typed DataStore 1.2.1** with a kotlinx.serialization serializer. Proto DataStore is not
  used.
- KSP2 runs only in `core:database`.
- **Fallback:** if Room 3 fails spike S5 (for example a minSdk above 26), use Room 2.x on the same
  bundled driver with FTS5 tables in raw SQL.

## Consequences
- + FTS5 becomes a supported, compile-time-checked Room feature instead of hand-written SQL.
- + One SQLite version on all devices; no protobuf plugin or runtime.
- − Room 3 is three months old. No public example wires `BundledSQLiteDriver` into Room 3 via
  `setDriver()`, and Room 3's minSdk isn't documented. Spike S5 checks both.
- − The bundled SQLite adds native code to every ABI (measured in spike S8).
- − The vault database (SQLCipher, v1.1+, ADR-0007) will need a driver that works with Room 3. That is
  decided when the vault is designed.

## Alternatives considered
- **Room 2.x with raw FTS5 SQL:** works, but the FTS tables and queries are unchecked strings. Kept as the
  fallback.
- **Framework SQLite:** the SQLite version and FTS5 availability vary by API level and OEM.
- **SQLDelight:** a good library, but Room is Google-supported and now has FTS5 annotations.
- **Proto DataStore:** same guarantees as typed DataStore, plus a protobuf plugin and runtime.
