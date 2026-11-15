// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.ContactPhone
import app.openscanner.core.domain.extract.PhoneLabel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The vCard 3.0 a business card becomes, read back by line: escaping, folding, and the properties each field lands in (FR-SND-017). */
class VCardWriterTest {
    private val card = ContactDraft(
        name = "Priya Raman",
        title = "Senior Product Manager",
        company = "Northwind Technologies",
        phones = listOf(
            ContactPhone("+91 98765 43210", PhoneLabel.MOBILE),
            ContactPhone("+91 80 4123 4567", PhoneLabel.WORK),
            ContactPhone("+91 80 4123 4568", PhoneLabel.FAX),
            ContactPhone("+91 80 4123 4569", PhoneLabel.HOME),
        ),
        emails = listOf("priya.raman@northwind.example", "p.raman@home.example"),
        websites = listOf("https://northwind.example"),
        address = "14 MG Road, Indiranagar, Bengaluru 560038",
    )

    /** The unfolded lines of [vcard]: a continuation (a line starting with a space) is joined to the one before it. */
    private fun unfolded(vcard: String): List<String> {
        val out = mutableListOf<String>()
        vcard.split("\r\n").dropLast(1).forEach { physical ->
            if (physical.startsWith(" ") && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + physical.substring(1)
            } else {
                out += physical
            }
        }
        return out
    }

    @Test
    fun `a card is a vCard 3-0 with CRLF line endings, from BEGIN to END`() {
        val vcard = VCardWriter.write(card)

        assertThat(vcard).startsWith("BEGIN:VCARD\r\nVERSION:3.0\r\n")
        assertThat(vcard).endsWith("END:VCARD\r\n")
        assertThat(vcard.replace("\r\n", "")).doesNotContain("\n")
    }

    @Test
    fun `the name is split for N and kept as written for FN`() {
        val lines = unfolded(VCardWriter.write(card))

        assertThat(lines).contains("N:Raman;Priya;;;")
        assertThat(lines).contains("FN:Priya Raman")
    }

    @Test
    fun `a name of one word is a family name with no given name`() {
        assertThat(VCardWriter.splitName("Cher")).isEqualTo("" to "Cher")
        assertThat(VCardWriter.splitName("  Dr. Anil   Kumar Rao ")).isEqualTo("Dr. Anil Kumar" to "Rao")
    }

    @Test
    fun `the company and the title are ORG and TITLE`() {
        val lines = unfolded(VCardWriter.write(card))

        assertThat(lines).contains("ORG:Northwind Technologies")
        assertThat(lines).contains("TITLE:Senior Product Manager")
    }

    @Test
    fun `every number is a TEL with the type its label gives, and none is dropped`() {
        val lines = unfolded(VCardWriter.write(card))

        assertThat(lines).contains("TEL;TYPE=CELL:+91 98765 43210")
        assertThat(lines).contains("TEL;TYPE=WORK:+91 80 4123 4567")
        assertThat(lines).contains("TEL;TYPE=WORK,FAX:+91 80 4123 4568")
        assertThat(lines).contains("TEL;TYPE=HOME:+91 80 4123 4569")
        assertThat(lines.count { it.startsWith("TEL;") }).isEqualTo(4)
    }

    @Test
    fun `every e-mail address and web address is its own property`() {
        val lines = unfolded(VCardWriter.write(card))

        assertThat(lines).contains("EMAIL;TYPE=WORK:priya.raman@northwind.example")
        assertThat(lines).contains("EMAIL;TYPE=WORK:p.raman@home.example")
        assertThat(lines).contains("URL:https://northwind.example")
    }

    @Test
    fun `the address is the street of an ADR with the other six fields empty`() {
        val lines = unfolded(VCardWriter.write(card))

        assertThat(lines).contains("ADR;TYPE=WORK:;;14 MG Road\\, Indiranagar\\, Bengaluru 560038;;;;")
    }

    @Test
    fun `a field that is empty is left out, not written blank`() {
        val lines = unfolded(VCardWriter.write(ContactDraft(name = "Jane Doe")))

        assertThat(lines.none { it.startsWith("ORG:") }).isTrue()
        assertThat(lines.none { it.startsWith("TEL") }).isTrue()
        assertThat(lines.none { it.startsWith("ADR") }).isTrue()
        assertThat(lines).contains("FN:Jane Doe")
    }

    @Test
    fun `a card with no name takes its company as the full name`() {
        val lines = unfolded(VCardWriter.write(ContactDraft(company = "Northwind")))

        assertThat(lines).contains("FN:Northwind")
    }

    @Test
    fun `a card of numbers only takes its first number as FN, so it always has a name`() {
        val lines = unfolded(
            VCardWriter.write(
                ContactDraft(phones = listOf(ContactPhone("+91 98765 43210", PhoneLabel.MOBILE))),
            ),
        )

        assertThat(lines).contains("FN:+91 98765 43210")
        assertThat(lines).contains("N:;;;;")
    }

    @Test
    fun `a card with no name and no company takes its first e-mail address as FN`() {
        val lines = unfolded(VCardWriter.write(ContactDraft(emails = listOf("ann@example.com", "a2@example.com"))))

        assertThat(lines).contains("FN:ann@example.com")
    }

    @Test
    fun `FN takes the name before the company, and the company before any number`() {
        assertThat(VCardWriter.displayName(ContactDraft(name = "Priya Raman", company = "Northwind"))).isEqualTo("Priya Raman")
        assertThat(VCardWriter.displayName(ContactDraft(company = "Northwind", emails = listOf("a@b.example"))))
            .isEqualTo("Northwind")
    }

    @Test
    fun `a note is written when there is one`() {
        assertThat(unfolded(VCardWriter.write(card, note = "Scanned with OpenScanner")))
            .contains("NOTE:Scanned with OpenScanner")
        assertThat(unfolded(VCardWriter.write(card)).none { it.startsWith("NOTE") }).isTrue()
    }

    @Test
    fun `commas, semicolons, backslashes and line breaks in a value are escaped`() {
        val lines = unfolded(
            VCardWriter.write(
                ContactDraft(
                    name = "Ann; Lee",
                    title = "Head, Sales \\ Ops",
                    company = "Acme\nCo",
                ),
            ),
        )

        assertThat(lines).contains("N:Lee;Ann\\;;;;")
        assertThat(lines).contains("TITLE:Head\\, Sales \\\\ Ops")
        assertThat(lines).contains("ORG:Acme\\nCo")
    }

    @Test
    fun `a line over 75 octets is folded, and the unfolded text is the same`() {
        val long = "https://northwind.example/" + "a".repeat(120)
        val vcard = VCardWriter.write(ContactDraft(name = "Priya Raman", websites = listOf(long)))

        val physical = vcard.split("\r\n").filter { it.isNotEmpty() }
        val urlPieces = physical.dropWhile { !it.startsWith("URL:") }.takeWhile { it.startsWith("URL:") || it.startsWith(" ") }
        assertThat(urlPieces.size).isGreaterThan(1)
        assertThat(urlPieces.all { it.toByteArray(Charsets.UTF_8).size <= 75 }).isTrue()
        assertThat(unfolded(vcard)).contains("URL:$long")
    }

    @Test
    fun `a folded line never splits a multi-byte character`() {
        // Each of these is three octets in UTF-8, so a fold at a fixed count would cut one in half.
        val name = "Ω".repeat(40)
        val vcard = VCardWriter.write(ContactDraft(name = name))

        vcard.split("\r\n").filter { it.isNotEmpty() }.forEach { physical ->
            assertThat(physical.toByteArray(Charsets.UTF_8).size).isAtMost(75)
            assertThat(physical.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8)).isEqualTo(physical)
        }
        assertThat(unfolded(vcard)).contains("FN:$name")
    }

    @Test
    fun `the same card writes the same file`() {
        assertThat(VCardWriter.write(card)).isEqualTo(VCardWriter.write(card))
    }
}
