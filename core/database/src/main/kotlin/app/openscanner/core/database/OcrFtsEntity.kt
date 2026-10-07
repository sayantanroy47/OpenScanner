// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Fts4
import androidx.room3.FtsOptions
import androidx.room3.PrimaryKey

/**
 * The word index (FR-SRCH-001, ARD 11).
 *
 * An FTS table with a stemming unicode tokenizer, so "invoices" matches "invoice". It is the index that
 * makes a search fast and ranked, and it is deliberately a table of its own: the documents table is the
 * record and this is a derived view, which is what lets a corrupted index be dropped and rebuilt
 * without touching a single document.
 *
 * **FTS4, and why.** The plan asks for FTS5 word and trigram tables. The bundled SQLite the app runs on
 * does have FTS5, and `tokenize=trigram` would answer substring queries as an index lookup. Room,
 * however, verifies every DAO query against a SQLite it compiles itself at *build* time, and that one
 * has neither: an `@Fts5` entity with the trigram tokenizer fails code generation with
 * `unknown tokenizer`. So the index is FTS4 with tokenizers both SQLites agree on, and substring
 * matching is done in Kotlin over a bounded candidate set instead - `SearchProvider` explains why that
 * is a bounded cost rather than a table scan.
 *
 * This is a recorded deviation with a name rather than a silent downgrade: FTS5 plus the trigram
 * tokenizer returns when Room's build-time verifier can see them, and the queries that change are the
 * two search queries in `SearchDao`.
 */
@Entity(tableName = "ocr_fts")
@Fts4(tokenizer = FtsOptions.TOKENIZER_PORTER, tokenizerArgs = ["unicode61"])
data class OcrFtsEntity(
    /**
     * FTS tables need a rowid, and Room requires it to be named `rowid` and typed `Int`.
     *
     * It is derived from the page id rather than counted, so re-indexing a page replaces its row
     * instead of adding a second one. That is what makes indexing idempotent, which in turn is what
     * makes a rebuild safe to run at any time.
     */
    @PrimaryKey
    @ColumnInfo(name = "rowid")
    val rowId: Int,
    @ColumnInfo(name = "pageId")
    val pageId: String,
    @ColumnInfo(name = "documentId")
    val documentId: String,
    /** The page's recognised text. FTS indexes it; nothing reads it back verbatim. */
    @ColumnInfo(name = "text")
    val text: String,
    /**
     * The document's title.
     *
     * In the index rather than only in the documents table so a title match ranks alongside a body
     * match without a join - and so the result list can be drawn from the index alone.
     */
    @ColumnInfo(name = "title")
    val title: String,
)
