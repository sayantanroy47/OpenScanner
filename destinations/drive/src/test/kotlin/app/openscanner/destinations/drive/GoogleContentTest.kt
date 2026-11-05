// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.engine.office.CsvReader
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The text of a Google Doc and the cells of a Google Sheet, before Drive converts them (FR-SND-014). */
class GoogleContentTest {
    @Test
    fun `text is escaped so that a receipt's markup is shown as written`() {
        assertThat(GoogleDocBody.escape("Tom & Jerry <3 \"quoted\" it's"))
            .isEqualTo("Tom &amp; Jerry &lt;3 &quot;quoted&quot; it&#39;s")
    }

    @Test
    fun `the title and each page are in the body, with a heading for each page`() {
        val html = GoogleDocBody.html(
            title = "Receipt <March>",
            pages = listOf(1 to "Coffee 3.50", 3 to "Total 3.50"),
            pageHeading = { number -> "Page $number" },
        )

        assertThat(html).contains("<title>Receipt &lt;March&gt;</title>")
        assertThat(html).contains("<h1>Receipt &lt;March&gt;</h1>")
        assertThat(html).contains("<h2>Page 1</h2>")
        assertThat(html).contains("<p>Coffee 3.50</p>")
        // A page that had no text is not in the list, so its heading is not in the body either.
        assertThat(html).doesNotContain("<h2>Page 2</h2>")
        assertThat(html).contains("<h2>Page 3</h2>")
        assertThat(html.indexOf("Page 1")).isLessThan(html.indexOf("Page 3"))
    }

    @Test
    fun `a blank line starts a paragraph and a line break inside one is a br`() {
        val html = GoogleDocBody.html(
            title = "Letter",
            pages = listOf(1 to "Dear Sam,\nthank you.\n\nRegards\nPriya"),
            pageHeading = { "Page $it" },
        )

        assertThat(html).contains("<p>Dear Sam,<br>thank you.</p>")
        assertThat(html).contains("<p>Regards<br>Priya</p>")
    }

    @Test
    fun `the text of a line is escaped, and the lines are kept`() {
        val html = GoogleDocBody.html(
            title = "Shop",
            pages = listOf(1 to "Tom & Jerry <3\nVAT 20%"),
            pageHeading = { "Page $it" },
        )

        assertThat(html).contains("<p>Tom &amp; Jerry &lt;3<br>VAT 20%</p>")
        assertThat(html).doesNotContain("Tom & Jerry")
    }

    @Test
    fun `tables go into one sheet with a blank row between them, and read back as the same cells`() {
        val csv = GoogleSheetBody.csv(
            listOf(
                listOf(listOf("Item", "Price"), listOf("Tea", "1.50")),
                listOf(listOf("Total", "1.50")),
            ),
        )

        val rows = CsvReader.parse(csv)
        assertThat(rows).containsExactly(
            listOf("Item", "Price"),
            listOf("Tea", "1.50"),
            listOf("", ""),
            listOf("Total", "1.50"),
        ).inOrder()
    }

    @Test
    fun `a cell with a comma, a quote or a line break is quoted so it stays one cell`() {
        val csv = GoogleSheetBody.csv(listOf(listOf(listOf("Dish, large", "say \"yes\"", "line\nbreak"))))

        assertThat(CsvReader.parse(csv)).containsExactly(listOf("Dish, large", "say \"yes\"", "line\nbreak"))
    }

    @Test
    fun `a cell that would run as a formula in the Sheet goes in as text, and a negative amount stays a number`() {
        // A10b-013: recognised text such as =IMPORTDATA(...) must not become a formula in the person's Google Sheet.
        val csv = GoogleSheetBody.csv(listOf(listOf(listOf("=IMPORTDATA(\"x\")", "@SUM(A1)", "+1 cmd", "-12.50"))))

        assertThat(CsvReader.parse(csv)).containsExactly(listOf("'=IMPORTDATA(\"x\")", "'@SUM(A1)", "'+1 cmd", "-12.50"))
    }

    @Test
    fun `the hash is the SHA-256 of the bytes in lower-case hex`() {
        assertThat(sha256Hex("abc".toByteArray())).isEqualTo(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        )
    }
}
