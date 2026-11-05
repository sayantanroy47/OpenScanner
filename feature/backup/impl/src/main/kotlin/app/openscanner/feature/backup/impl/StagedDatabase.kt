// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File

/**
 * The staged database, made ready to replace the library's (FR-SND-013).
 *
 * It is opened with the bundled SQLite, the same build Room uses, so the FTS5 tables and their triggers are understood. Two
 * things happen before the restore is offered:
 *
 * 1. `PRAGMA quick_check` must say `ok`: a database that SQLite itself finds damaged is not put in place of a good one.
 * 2. The database stores absolute paths to page files. When the backup was made under another files directory (another phone
 *    user, a work profile, a debug build's package), every text value that starts with the old directory is rebased onto this
 *    one, in every ordinary table. Virtual and shadow tables (the search indexes) hold no paths and are left alone.
 */
object StagedDatabase {
    /** False when SQLite cannot open [file] or finds it damaged. */
    fun isHealthy(file: File): Boolean = runCatching {
        open(file).use { connection ->
            connection.prepare("PRAGMA quick_check").use { statement ->
                statement.step() && statement.getText(0) == "ok"
            }
        }
    }.getOrDefault(false)

    /** The id of every document row in [file], trashed or not. Read from the staged copy, which is not opened by Room. */
    fun documentIds(file: File): Set<String> = open(file).use { connection ->
        connection.prepare("SELECT id FROM document").use { statement ->
            val ids = HashSet<String>()
            while (statement.step()) ids += statement.getText(0)
            ids
        }
    }

    /**
     * Rewrites every path under [fromRoot] to the same path under [toRoot]. Nothing is done when the two are the same.
     * Returns the number of values changed.
     */
    fun rebase(file: File, fromRoot: String, toRoot: String): Int {
        val from = fromRoot.trimEnd('/') + "/"
        val to = toRoot.trimEnd('/') + "/"
        if (from == to) return 0
        var changed = 0
        open(file).use { connection ->
            connection.execSQL("BEGIN IMMEDIATE")
            try {
                textColumns(connection).forEach { (table, column) ->
                    val sql = "UPDATE \"${table.quoted()}\" SET \"${column.quoted()}\" = ? || substr(\"${column.quoted()}\", ?) " +
                        "WHERE substr(\"${column.quoted()}\", 1, ?) = ?"
                    connection.prepare(sql).use { statement ->
                        statement.bindText(1, to)
                        statement.bindLong(2, from.length.toLong() + 1)
                        statement.bindLong(3, from.length.toLong())
                        statement.bindText(4, from)
                        statement.step()
                    }
                    connection.prepare("SELECT changes()").use { statement ->
                        if (statement.step()) changed += statement.getLong(0).toInt()
                    }
                }
                connection.execSQL("COMMIT")
            } catch (failure: Throwable) {
                runCatching { connection.execSQL("ROLLBACK") }
                throw failure
            }
        }
        return changed
    }

    /**
     * Empties, from a backup's copy of the database, the rows whose contents stay on this phone, then compacts the copy.
     *
     * The barcode history's text is sealed under a key in this phone's Keystore, which no other phone has and a reinstall does
     * not keep. A signature's picture is sealed in the secret store under its row's id, and a backup does not carry it either
     * (`BackupArchive` says so). A row left in would restore to a signature with no picture, or a history no one can read, so
     * the rows go whole, as the restore preview says. The compaction removes their sealed text from the copy's free pages too.
     */
    fun emptySealedRows(file: File) {
        open(file).use { connection ->
            connection.execSQL("DELETE FROM barcode_scan")
            // Placements point at an asset, so they go first; the asset rows then have nothing left to cascade into.
            connection.execSQL("DELETE FROM signature_placement")
            connection.execSQL("DELETE FROM signature_asset")
            connection.execSQL("VACUUM")
        }
    }

    /** Every TEXT column of every ordinary table: the only places a path can be. */
    private fun textColumns(connection: SQLiteConnection): List<Pair<String, String>> {
        val tables = mutableListOf<String>()
        connection.prepare("SELECT name FROM pragma_table_list WHERE schema = 'main' AND type = 'table' AND name NOT LIKE 'sqlite_%'")
            .use { statement -> while (statement.step()) tables += statement.getText(0) }
        val columns = mutableListOf<Pair<String, String>>()
        tables.forEach { table ->
            connection.prepare("SELECT name, type FROM pragma_table_info(?)").use { statement ->
                statement.bindText(1, table)
                while (statement.step()) {
                    if (statement.getText(1).uppercase().contains("TEXT")) columns += table to statement.getText(0)
                }
            }
        }
        return columns
    }

    private fun open(file: File): SQLiteConnection = BundledSQLiteDriver().open(file.absolutePath)

    private fun String.quoted(): String = replace("\"", "\"\"")
}
