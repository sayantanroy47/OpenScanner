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
     * Empties, from a backup's copy of the database, the rows whose contents stay on this phone, then compacts the copy. The
     * fallback when this phone's sealed contents cannot be opened for the backup ([openSealedRows] is the usual way, R12b-010).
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

    /**
     * Every text value in [file] that is a path under [root]: the library files the database names (R12b-011). A backup that cannot
     * read one of these files must not be kept, since its database would list a page or a PDF it does not carry.
     */
    fun referencedPaths(file: File, root: String): Set<String> {
        val prefix = root.trimEnd('/') + "/"
        val found = HashSet<String>()
        open(file).use { connection ->
            textColumns(connection).forEach { (table, column) ->
                val sql = "SELECT \"${column.quoted()}\" FROM \"${table.quoted()}\" WHERE substr(\"${column.quoted()}\", 1, ?) = ?"
                connection.prepare(sql).use { statement ->
                    statement.bindLong(1, prefix.length.toLong())
                    statement.bindText(2, prefix)
                    while (statement.step()) found += statement.getText(0)
                }
            }
        }
        return found
    }

    /** The barcode history rows of [file], as (id, stored text). */
    fun barcodeRows(file: File): List<Pair<String, String>> = open(file).use { connection ->
        connection.prepare("SELECT id, text FROM barcode_scan").use { statement ->
            val rows = ArrayList<Pair<String, String>>()
            while (statement.step()) rows += statement.getText(0) to statement.getText(1)
            rows
        }
    }

    /** The id of every signature library entry in [file]. */
    fun signatureAssetIds(file: File): List<String> = open(file).use { connection ->
        connection.prepare("SELECT id FROM signature_asset").use { statement ->
            val ids = ArrayList<String>()
            while (statement.step()) ids += statement.getText(0)
            ids
        }
    }

    /**
     * Makes a backup's copy carry its sealed rows in the form the sealed archive keeps them (R12b-010): each barcode row's text is
     * replaced by [barcodes]' opened text, and a row whose text did not open (null) goes; each signature entry in [assetsWithout]
     * (its picture could not be read) goes with its placements. The copy is then compacted, so the sealed text left in its free pages
     * goes too. Runs in one transaction.
     */
    fun openSealedRows(file: File, barcodes: Map<String, String?>, assetsWithout: Collection<String>) {
        open(file).use { connection ->
            connection.execSQL("BEGIN IMMEDIATE")
            try {
                barcodes.forEach { (id, text) ->
                    if (text == null) {
                        connection.prepare("DELETE FROM barcode_scan WHERE id = ?").use {
                            it.bindText(1, id)
                            it.step()
                        }
                    } else {
                        connection.prepare("UPDATE barcode_scan SET text = ? WHERE id = ?").use {
                            it.bindText(1, text)
                            it.bindText(2, id)
                            it.step()
                        }
                    }
                }
                deleteAssets(connection, assetsWithout)
                connection.execSQL("COMMIT")
            } catch (failure: Throwable) {
                runCatching { connection.execSQL("ROLLBACK") }
                throw failure
            }
            connection.execSQL("VACUUM")
        }
    }

    /**
     * Seals again, under this phone's key, the barcode rows of a restored [file] whose text is in the clear (R12b-010): [seal] turns
     * a row's text and id into the stored form, [isSealed] says a row needs nothing. Signature entries in [assetsWithout], whose
     * picture could not be put in this phone's secret store, go with their placements. Run before Room opens the database.
     */
    fun sealRestoredRows(
        file: File,
        isSealed: (text: String, id: String) -> Boolean,
        seal: (text: String, id: String) -> String,
        assetsWithout: Collection<String>,
    ) {
        val rows = barcodeRows(file).filterNot { (id, text) -> isSealed(text, id) }
        open(file).use { connection ->
            connection.execSQL("BEGIN IMMEDIATE")
            try {
                rows.forEach { (id, text) ->
                    connection.prepare("UPDATE barcode_scan SET text = ? WHERE id = ?").use {
                        it.bindText(1, seal(text, id))
                        it.bindText(2, id)
                        it.step()
                    }
                }
                deleteAssets(connection, assetsWithout)
                connection.execSQL("COMMIT")
            } catch (failure: Throwable) {
                runCatching { connection.execSQL("ROLLBACK") }
                throw failure
            }
        }
    }

    private fun deleteAssets(connection: SQLiteConnection, ids: Collection<String>) {
        ids.forEach { id ->
            connection.prepare("DELETE FROM signature_placement WHERE assetId = ?").use {
                it.bindText(1, id)
                it.step()
            }
            connection.prepare("DELETE FROM signature_asset WHERE id = ?").use {
                it.bindText(1, id)
                it.step()
            }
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
