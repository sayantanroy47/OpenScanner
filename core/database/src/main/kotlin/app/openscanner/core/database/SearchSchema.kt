// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.DeleteTable
import androidx.room3.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * The FTS5 half of the search schema (M1 1.10-01).
 *
 * Room owns `page_text` and exports its schema. It cannot own a virtual table whose tokenizer it cannot verify at build
 * time, so the two indexes and the triggers that keep them in step are created here, by the same statements on a fresh
 * install ([create], from the database's `onCreate`) and on an upgrade ([Migration6To7]).
 *
 * - `page_text_fts` is the **word** index: `porter unicode61 remove_diacritics 2`, so "invoices" finds "invoice" and
 *   "resume" finds "résumé". Ranked with `bm25()`, the title weighted four times the body.
 * - `page_text_tri` is the **substring** index: the trigram tokenizer, which turns `LIKE '%1234%'` into an index lookup.
 *   It is what finds a number inside a longer one, and any run of three or more characters of a language with no spaces.
 *
 * Both are *external content* over `page_text`, so the text is stored once. The triggers are the standard FTS5 pattern:
 * an insert adds the row, a delete removes it by replaying the old values with the `'delete'` command, and an update is
 * the two.
 */
object SearchSchema {
    const val TABLE_WORDS: String = "page_text_fts"
    const val TABLE_TRIGRAMS: String = "page_text_tri"

    val statements: List<String> = buildList {
        add(virtual(TABLE_WORDS, "porter unicode61 remove_diacritics 2"))
        add(virtual(TABLE_TRIGRAMS, "trigram"))
        add(
            """
            CREATE TRIGGER IF NOT EXISTS page_text_after_insert AFTER INSERT ON page_text BEGIN
              INSERT INTO $TABLE_WORDS(rowid, title, text) VALUES (new.id, new.title, new.text);
              INSERT INTO $TABLE_TRIGRAMS(rowid, title, text) VALUES (new.id, new.title, new.text);
            END
            """.trimIndent(),
        )
        add(
            """
            CREATE TRIGGER IF NOT EXISTS page_text_after_delete AFTER DELETE ON page_text BEGIN
              INSERT INTO $TABLE_WORDS($TABLE_WORDS, rowid, title, text) VALUES ('delete', old.id, old.title, old.text);
              INSERT INTO $TABLE_TRIGRAMS($TABLE_TRIGRAMS, rowid, title, text)
                VALUES ('delete', old.id, old.title, old.text);
            END
            """.trimIndent(),
        )
        add(
            """
            CREATE TRIGGER IF NOT EXISTS page_text_after_update AFTER UPDATE ON page_text BEGIN
              INSERT INTO $TABLE_WORDS($TABLE_WORDS, rowid, title, text) VALUES ('delete', old.id, old.title, old.text);
              INSERT INTO $TABLE_TRIGRAMS($TABLE_TRIGRAMS, rowid, title, text)
                VALUES ('delete', old.id, old.title, old.text);
              INSERT INTO $TABLE_WORDS(rowid, title, text) VALUES (new.id, new.title, new.text);
              INSERT INTO $TABLE_TRIGRAMS(rowid, title, text) VALUES (new.id, new.title, new.text);
            END
            """.trimIndent(),
        )
    }

    private fun virtual(name: String, tokenizer: String): String =
        "CREATE VIRTUAL TABLE IF NOT EXISTS $name USING fts5(title, text, content='page_text', content_rowid='id', " +
            "tokenize='$tokenizer')"

    /** Creates the indexes and triggers; safe to run again. */
    suspend fun create(connection: SQLiteConnection) {
        statements.forEach { connection.execSQL(it) }
    }
}

/**
 * 6 -> 7: `page_text` arrives (Room makes it) and `ocr_fts` goes (`@DeleteTable`); this adds the FTS5 indexes.
 *
 * Nothing is copied from the old index. It was a derived view, and the reindex worker rebuilds the new one from each
 * page's `ocr.json`, resuming where it stopped if the app is closed first.
 */
@DeleteTable(tableName = "ocr_fts")
class Migration6To7 : AutoMigrationSpec {
    override suspend fun onPostMigrate(connection: SQLiteConnection) {
        SearchSchema.create(connection)
    }
}
