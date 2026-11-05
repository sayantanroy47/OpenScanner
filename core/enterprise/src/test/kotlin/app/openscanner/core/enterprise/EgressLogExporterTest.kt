// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.ByteArrayOutputStream

class EgressLogExporterTest {
    private val header = "at,purpose,outcome,destination,bytes_sent,bytes_received,error\r\n"

    private fun entry(
        destination: String = "drive.googleapis.com",
        at: Long = 0L,
        errorKey: String? = null,
        outcome: EgressOutcome = EgressOutcome.ALLOWED,
    ) = EgressEntry(
        purpose = EgressPurpose.DESTINATION_UPLOAD,
        destination = destination,
        outcome = outcome,
        bytesSent = 1024,
        bytesReceived = 64,
        at = at,
        errorKey = errorKey,
    )

    @Test
    fun `an empty ledger is the header row alone`() {
        assertThat(EgressLogExporter.csv(emptyList())).isEqualTo(header)
    }

    @Test
    fun `a row holds the ledger fields in column order, with the time in ISO 8601`() {
        val csv = EgressLogExporter.csv(listOf(entry()))

        assertThat(csv).isEqualTo(header + "1970-01-01T00:00:00Z,DESTINATION_UPLOAD,ALLOWED,drive.googleapis.com,1024,64,\r\n")
    }

    @Test
    fun `an error key fills the last column`() {
        val csv = EgressLogExporter.csv(listOf(entry(outcome = EgressOutcome.FAILED, errorKey = "error_egress_failed")))

        assertThat(csv.lines()[1]).endsWith(",FAILED,drive.googleapis.com,1024,64,error_egress_failed")
    }

    @Test
    fun `a plain field is written as it is`() {
        assertThat(EgressLogExporter.escape("drive.googleapis.com")).isEqualTo("drive.googleapis.com")
        assertThat(EgressLogExporter.escape("")).isEqualTo("")
    }

    @Test
    fun `a field with a comma is wrapped in quotes`() {
        assertThat(EgressLogExporter.escape("a,b")).isEqualTo("\"a,b\"")
    }

    @Test
    fun `an inner double quote is doubled and the field is wrapped`() {
        assertThat(EgressLogExporter.escape("say \"no\"")).isEqualTo("\"say \"\"no\"\"\"")
    }

    @Test
    fun `a line break or a carriage return inside a field is wrapped in quotes`() {
        assertThat(EgressLogExporter.escape("x\ny")).isEqualTo("\"x\ny\"")
        assertThat(EgressLogExporter.escape("x\ry")).isEqualTo("\"x\ry\"")
    }

    @Test
    fun `a field with a comma and a quote is wrapped once with both escaped`() {
        assertThat(EgressLogExporter.escape("\"a\",b")).isEqualTo("\"\"\"a\"\",b\"")
    }

    @Test
    fun `a destination with a comma does not shift the columns after it`() {
        val csv = EgressLogExporter.csv(listOf(entry(destination = "host,with,commas")))

        assertThat(csv.lines()[1]).startsWith("1970-01-01T00:00:00Z,DESTINATION_UPLOAD,ALLOWED,\"host,with,commas\",1024,64,")
    }

    @Test
    fun `every record, the header too, ends with CRLF`() {
        val csv = EgressLogExporter.csv(listOf(entry(), entry(at = 1000L)))

        assertThat(csv.split("\r\n").dropLast(1)).hasSize(3)
        assertThat(csv).endsWith("\r\n")
        assertThat(csv.replace("\r\n", "")).doesNotContain("\n")
    }

    @Test
    fun `writeTo writes the whole ledger, newest first as the ledger returns it`() = runTest {
        val ledger = InMemoryEgressAuditLog()
        ledger.record(entry(destination = "first", at = 1000L))
        ledger.record(entry(destination = "second", at = 2000L))
        val output = ByteArrayOutputStream()

        EgressLogExporter(ledger).writeTo(output)

        val lines = output.toString(Charsets.UTF_8.name()).split("\r\n").dropLast(1)
        assertThat(lines).hasSize(3)
        assertThat(lines[1]).contains(",second,")
        assertThat(lines[2]).contains(",first,")
    }

    @Test
    fun `a destination or error that a spreadsheet would run as a formula is written as text`() {
        val csv = EgressLogExporter.csv(listOf(entry(destination = "=1+1", errorKey = "+cmd")))

        assertThat(csv.lines()[1]).contains(",'=1+1,")
        assertThat(csv.lines()[1]).endsWith(",'+cmd")
    }

    @Test
    fun `an ordinary destination is not changed by the formula guard`() {
        assertThat(EgressLogExporter.safeCell("drive.googleapis.com")).isEqualTo("drive.googleapis.com")
        assertThat(EgressLogExporter.safeCell("")).isEqualTo("")
    }

    @Test
    fun `the file name and MIME type are the CSV ones`() {
        assertThat(EgressLogExporter.FILE_NAME).endsWith(".csv")
        assertThat(EgressLogExporter.MIME_TYPE).isEqualTo("text/csv")
    }
}
