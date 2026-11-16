// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormDataCodecTest {
    private fun fdf(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun `an FDF file written with text, names and lists reads back to the same entries`() {
        val entries = listOf(
            FormDataEntry("given", listOf("Ada")),
            FormDataEntry("agree", listOf("Yes"), isName = true),
            FormDataEntry("colours", listOf("Red", "Blue")),
            FormDataEntry("empty", emptyList()),
        )
        val read = FdfFormat.read(FdfFormat.write(entries))
        assertThat(read.map { it.name }).containsExactly("given", "agree", "colours", "empty").inOrder()
        assertThat(read[0].values).containsExactly("Ada")
        assertThat(read[1].values).containsExactly("Yes")
        assertThat(read[1].isName).isTrue()
        assertThat(read[2].values).containsExactly("Red", "Blue").inOrder()
        assertThat(read[3].values).containsExactly("")
    }

    @Test
    fun `an FDF file carries the binary comment line and the header a reader expects`() {
        val bytes = FdfFormat.write(listOf(FormDataEntry("a", listOf("b"))))
        val text = String(bytes, Charsets.ISO_8859_1)
        assertThat(text).startsWith("%FDF-1.2")
        assertThat(text).contains("/Fields [")
        assertThat(text).endsWith("%%EOF\n")
        assertThat(bytes[9]).isEqualTo('%'.code.toByte())
        assertThat(bytes[10]).isEqualTo(0xE2.toByte())
    }

    @Test
    fun `parentheses and backslashes in a value are escaped and come back intact`() {
        val value = "f(1) \\ done"
        val read = FdfFormat.read(FdfFormat.write(listOf(FormDataEntry("note", listOf(value)))))
        assertThat(read.single().values).containsExactly(value)
    }

    @Test
    fun `a value with non-ASCII text is written as UTF-16 with a byte-order mark and comes back intact`() {
        val value = "Zoë 東京"
        val bytes = FdfFormat.write(listOf(FormDataEntry("city", listOf(value))))
        val text = String(bytes, Charsets.ISO_8859_1)
        assertThat(text).contains("<FEFF")
        assertThat(FdfFormat.read(bytes).single().values).containsExactly(value)
    }

    @Test
    fun `a field name with a space or a delimiter is escaped as a name`() {
        assertThat(FdfFormat.name("a b/c")).isEqualTo("/a#20b#2Fc")
        assertThat(FdfFormat.name("Yes")).isEqualTo("/Yes")
    }

    @Test
    fun `fields under a parent take the parent's name before theirs`() {
        val text = "%FDF-1.2\n1 0 obj\n<< /FDF << /Fields [ << /T (address) /Kids [ << /T (street) /V (Main St) >> ] >> ] >> >>\nendobj\n"
        val read = FdfFormat.read(fdf(text))
        assertThat(read.map { it.name }).containsExactly("address.street")
        assertThat(read.single().values).containsExactly("Main St")
    }

    @Test
    fun `a field with no value is listed by the reader only when it has one`() {
        val text = "%FDF-1.2\n<< /FDF << /Fields [ << /T (a) >> << /T (b) /V (x) >> ] >> >>"
        assertThat(FdfFormat.read(fdf(text)).map { it.name }).containsExactly("b")
    }

    @Test
    fun `a hex string with an odd number of digits and comments in the file are read`() {
        val text = "%FDF-1.2\n%comment here\n<< /FDF << /Fields [ << /T <61> /V <414> >> ] >> >>"
        val read = FdfFormat.read(fdf(text))
        assertThat(read.single().name).isEqualTo("a")
        assertThat(read.single().values).containsExactly("A@")
    }

    @Test
    fun `octal and named escapes in a literal string are decoded`() {
        val text = "%FDF-1.2\n<< /FDF << /Fields [ << /T (k) /V (tab\\there \\101\\n) >> ] >> >>"
        assertThat(FdfFormat.read(fdf(text)).single().values).containsExactly("tab\there A\n")
    }

    @Test
    fun `a file with no fields is refused, and a truncated one too`() {
        val failure = runCatching { FdfFormat.read(fdf("%FDF-1.2\nnothing here")) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
        val truncated = runCatching { FdfFormat.read(fdf("%FDF-1.2 << /Fields [ << /T (a) /V (b)")) }.exceptionOrNull()
        assertThat(truncated).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `an XFDF document written with values reads back to the same entries`() {
        val entries = listOf(
            FormDataEntry("given", listOf("Ada & <Lovelace>")),
            FormDataEntry("colours", listOf("Red", "Blue")),
        )
        val read = XfdfFormat.read(XfdfFormat.write(entries))
        assertThat(read).isEqualTo(entries)
    }

    @Test
    fun `XFDF escapes quotes and apostrophes in names and values`() {
        val entries = listOf(FormDataEntry("say \"hi\" it's", listOf("\"quoted\" & 'single'")))
        assertThat(XfdfFormat.read(XfdfFormat.write(entries))).isEqualTo(entries)
    }

    @Test
    fun `a nested XFDF field takes its parent's name`() {
        val xml = """<?xml version="1.0"?><xfdf xmlns="http://ns.adobe.com/xfdf/"><fields>
            <field name="address"><field name="street"><value>Main St</value></field></field>
            </fields></xfdf>"""
        assertThat(XfdfFormat.read(xml.toByteArray()).single()).isEqualTo(FormDataEntry("address.street", listOf("Main St")))
    }

    @Test
    fun `an XFDF document with a DOCTYPE is refused, so no entity is expanded`() {
        @Suppress("ktlint:standard:max-line-length")
        val xml = """<?xml version="1.0"?><!DOCTYPE xfdf [<!ENTITY x "boom">]><xfdf><fields><field name="a"><value>&x;</value></field></fields></xfdf>"""
        val failure = runCatching { XfdfFormat.read(xml.toByteArray()) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `a document that is not XFDF is refused`() {
        val failure = runCatching { XfdfFormat.read("<html/>".toByteArray()) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
        val broken = runCatching { XfdfFormat.read("not xml at all".toByteArray()) }.exceptionOrNull()
        assertThat(broken).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `an XFDF document with a DOCTYPE is refused even when it is UTF-16LE with no byte-order mark`() {
        val xml = "<!DOCTYPE xfdf [<!ENTITY x \"boom\">]><xfdf><fields><field name=\"a\"><value>&x;</value></field></fields></xfdf>"
        val failure = runCatching { XfdfFormat.read(xml.toByteArray(Charsets.UTF_16LE)) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `an XFDF document with fields nested deeper than the reader follows is refused, not left to overflow the stack`() {
        val nested = "<field name=\"f\">".repeat(200) + "<value>x</value>" + "</field>".repeat(200)
        val xml = "<?xml version=\"1.0\"?><xfdf><fields>$nested</fields></xfdf>"
        val failure = runCatching { FormDataFiles.read(xml.toByteArray()) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `a control character XML cannot hold is left out of an XFDF value, and a carriage return survives`() {
        val entries = listOf(FormDataEntry("note", listOf("a\r\nb\u0001c\td")))
        val read = XfdfFormat.read(XfdfFormat.write(entries))
        assertThat(read).isEqualTo(listOf(FormDataEntry("note", listOf("a\r\nbc\td"))))
    }

    @Test
    fun `an FDF file nested deeper than the reader follows is refused, not left to overflow the stack`() {
        val text = "%FDF-1.2\n<< /FDF << /Fields " + "[".repeat(100_000)
        val failure = runCatching { FdfFormat.read(fdf(text)) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `a file of either format is read by its content, past a byte-order mark and white space`() {
        val xfdf = "<?xml version=\"1.0\"?><xfdf><fields><field name=\"Name\"><value>Grace</value></field></fields></xfdf>"
        val withMark = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + xfdf.toByteArray(Charsets.UTF_8)
        assertThat(FormDataFiles.read(withMark)).isEqualTo(listOf(FormDataEntry("Name", listOf("Grace"))))
        val fdfText = "\n  %FDF-1.2\n<< /FDF << /Fields [ << /T (Name) /V (Ada) >> ] >> >>"
        assertThat(FormDataFiles.read(fdf(fdfText))).isEqualTo(listOf(FormDataEntry("Name", listOf("Ada"))))
        val failure = runCatching { FormDataFiles.read(ByteArray(3) { 0x20 }) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(FormDataException::class.java)
    }

    @Test
    fun `a PDF string reads as UTF-8, or as Latin-1 when it is not UTF-8`() {
        assertThat(pdfText("é".toByteArray(Charsets.UTF_8))).isEqualTo("é")
        assertThat(pdfText(byteArrayOf(0xE9.toByte()))).isEqualTo("é")
        assertThat(pdfText(byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x00, 0x41))).isEqualTo("A")
    }
}
