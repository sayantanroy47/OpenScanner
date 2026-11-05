// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressEntry
import java.io.OutputStream
import java.time.Instant

/**
 * Writes the egress ledger as a CSV file (FR-INT-004, `allow_audit_export`).
 *
 * The ledger is the record of every request the app made or refused (NFR-PRIV-001). An administrator who allows its export gets it as a
 * file they can open in a spreadsheet or hand to an auditor. The format is RFC 4180: UTF-8, CRLF line endings, a header row, and a field
 * that holds a comma, a double quote or a line break is wrapped in double quotes with each inner quote doubled.
 *
 * The export is local. It writes to the file the person chose through the system's save dialog, and nothing leaves the device, so it is
 * allowed in an offline build.
 *
 * @property auditLog the ledger to read. It is read whole: the ledger keeps a bounded number of rows (see the app's ledger), so one read
 *   is the whole record.
 */
class EgressLogExporter(private val auditLog: EgressAuditLog) {

    /**
     * Writes every ledger row to [output] as CSV. The caller owns [output] and closes it.
     *
     * This blocks while it writes, so it is called from an IO dispatcher.
     */
    suspend fun writeTo(output: OutputStream) {
        val entries = auditLog.entries(limit = Int.MAX_VALUE)
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write(csv(entries))
        writer.flush()
    }

    companion object {
        /** The header row. Its names are the contract a spreadsheet or an auditor reads, so they are not translated. */
        val COLUMNS: List<String> = listOf("at", "purpose", "outcome", "destination", "bytes_sent", "bytes_received", "error")

        /** The file name the save dialog suggests. */
        const val FILE_NAME = "openscanner-network-log.csv"

        /** The MIME type the save dialog asks for. */
        const val MIME_TYPE = "text/csv"

        /** The whole CSV document for [entries], in the order given, with the header row first. */
        fun csv(entries: List<EgressEntry>): String {
            val out = StringBuilder()
            out.append(record(COLUMNS))
            entries.forEach { entry -> out.append(record(fieldsOf(entry))) }
            return out.toString()
        }

        /** One CSV record: its fields escaped, joined by commas, and ended by CRLF. */
        internal fun record(fields: List<String>): String = fields.joinToString(separator = ",", postfix = "\r\n") { escape(it) }

        /**
         * One field, as RFC 4180 writes it: wrapped in double quotes when it holds a comma, a double quote, a CR or an LF, with each inner
         * double quote doubled. Any other field is written as it is.
         */
        internal fun escape(field: String): String {
            val needsQuotes = field.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
            return if (needsQuotes) "\"" + field.replace("\"", "\"\"") + "\"" else field
        }

        /** The fields of one ledger row, in [COLUMNS] order. A row with no error has an empty last field. */
        internal fun fieldsOf(entry: EgressEntry): List<String> = listOf(
            Instant.ofEpochMilli(entry.at).toString(),
            entry.purpose.name,
            entry.outcome.name,
            safeCell(entry.destination),
            entry.bytesSent.toString(),
            entry.bytesReceived.toString(),
            safeCell(entry.errorKey.orEmpty()),
        )

        /** Characters that make a spreadsheet read a cell as a formula (OWASP, CSV injection). */
        private const val FORMULA_STARTS = "=+-@\t\r"

        /**
         * A text cell that starts with one of [FORMULA_STARTS] gets a leading apostrophe, so a spreadsheet shows it as text rather than
         * running it. Destinations and error keys are the app's own, so this is a guard against a value the app did not expect.
         */
        internal fun safeCell(value: String): String = if (value.isNotEmpty() && value[0] in FORMULA_STARTS) "'$value" else value
    }
}
