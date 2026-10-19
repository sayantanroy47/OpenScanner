// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/**
 * The receipt and the invoice the emulator test reads (M6 6.2), word for word and box for box as PP-OCRv5 recorded them on the
 * device. The recogniser gives a printed row as separate pieces (`Subtotal` and `14.00`, `TOTAL`, `EUR` and the amount), and
 * the reader used to take each piece as a line of its own, so it never saw a label beside its amount.
 *
 * The receipt photo's total runs off the right edge of the paper, and the recogniser read only its first digits (`14`): that
 * read has to stay flagged, because its numbers do not add up.
 */
class RecordedReceiptsTest {
    private val today = LocalDate.of(2026, 10, 18)
    private val de = Locale.forLanguageTag("en-DE")

    private fun w(text: String, left: Float, top: Float, right: Float, bottom: Float) = OcrWord(
        text = text,
        corners = listOf(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom)),
        confidence = 0.95f,
    )

    private fun line(block: Int, vararg words: OcrWord) = OcrLine(words.toList(), blockIndex = block)

    private fun read(lines: List<OcrLine>): FinancialRead {
        val page = ExtractionPage("p0", 0, OcrPageResult("p0", lines, "en", "paddleocr", "pp-ocrv5-mobile-3"))
        return ReceiptReader.read(listOf(page), de, today)
    }

    private fun FinancialRead.check(rule: CheckRule): Boolean = checks.first { it.rule == rule }.passed

    @Test
    fun the_cafe_receipt_is_read_with_its_vendor_items_subtotal_and_tax() {
        val read = read(receipt)

        assertThat(read.vendor?.value).isEqualTo("GREEN LEAF CAFE")
        assertThat(read.date?.value).isEqualTo("2026-10-14")
        assertThat(read.currency?.value).isEqualTo("EUR")
        assertThat(read.subtotal?.minor).isEqualTo(1400L)
        assertThat(read.tax?.minor).isEqualTo(98L)
        assertThat(read.lines.map { it.description }).containsExactly("Cappuccino", "Croissant", "Orange juice").inOrder()
        assertThat(read.lines.map { it.quantityText }).containsExactly("2", "1", "1").inOrder()
        assertThat(read.lines.map { it.unitMinor }).containsExactly(350L, 280L, 420L).inOrder()
        assertThat(read.check(CheckRule.LINES_SUM)).isTrue()
    }

    @Test
    fun the_cut_off_total_is_read_as_printed_and_the_read_is_flagged() {
        val read = read(receipt)

        assertThat(read.total?.literal).isEqualTo("14")
        assertThat(read.check(CheckRule.TOTAL_ADDS_UP)).isFalse()
        assertThat(read.flagged).isTrue()
    }

    @Test
    fun the_same_receipt_with_its_whole_total_on_the_paper_adds_up() {
        val whole = receipt.map { line ->
            if (line.words.map { it.text } != listOf("14")) line else line(4, w("14.98", 0.6950f, 0.6630f, 0.8100f, 0.7040f))
        }

        val read = read(whole)

        assertThat(read.total?.minor).isEqualTo(1498L)
        assertThat(read.check(CheckRule.TOTAL_ADDS_UP)).isTrue()
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun the_invoice_is_read_with_its_date_total_tax_and_items() {
        val read = read(invoice)

        assertThat(read.vendor?.value).isEqualTo("ACME Office Supplies GmbH")
        assertThat(read.date?.value).isEqualTo("2026-10-05")
        assertThat(read.currency?.value).isEqualTo("EUR")
        assertThat(read.total?.minor).isEqualTo(18124L)
        assertThat(read.subtotal?.minor).isEqualTo(15230L)
        assertThat(read.tax?.minor).isEqualTo(2894L)
        assertThat(read.lines.map { it.description })
            .containsExactly("Printer paper A4 (box)", "Toner cartridge black", "Ballpoint pens (pack of 10)").inOrder()
        assertThat(read.lines.map { it.amountMinor }).containsExactly(4980L, 8900L, 1350L).inOrder()
        assertThat(read.check(CheckRule.LINES_SUM)).isTrue()
        assertThat(read.check(CheckRule.TOTAL_ADDS_UP)).isTrue()
        assertThat(read.flagged).isFalse()
    }

    @Test
    fun pieces_of_one_printed_row_are_joined_left_to_right_and_rows_stay_apart() {
        val rows = rowsOf(OcrPageResult("p0", receipt, "en", "paddleocr", "1")).lines.map { it.text }

        assertThat(rows).containsAtLeast(
            "GREEN LEAF CAFE",
            "Cappuccino 2 x 3.50 7.00",
            "Subtotal 14.00",
            "VAT 7% 0.98",
            "TOTAL EUR 14",
            "Paid by card",
        ).inOrder()
    }

    private val receipt = listOf(
        line(0, w("GREEN", 0.1441f, 0.0718f, 0.2665f, 0.1082f), w("LEAF", 0.3186f, 0.0713f, 0.4235f, 0.1076f)),
        line(0, w("CAFE", 0.4792f, 0.0708f, 0.5809f, 0.1087f)),
        line(
            0,
            w("12", 0.1343f, 0.1206f, 0.1647f, 0.1512f),
            w("Market", 0.2027f, 0.1206f, 0.3169f, 0.1512f),
            w("Street,", 0.3549f, 0.1206f, 0.4995f, 0.1512f),
            w("Berlin", 0.5299f, 0.1206f, 0.6440f, 0.1512f),
        ),
        line(0, w("VAT", 0.1407f, 0.1701f, 0.1856f, 0.2003f), w("DE123456789", 0.2230f, 0.1701f, 0.4472f, 0.2003f)),
        line(
            1,
            w("Date", 0.1337f, 0.2668f, 0.2066f, 0.2997f),
            w("2026-10-14", 0.2468f, 0.2672f, 0.4490f, 0.3005f),
            w("13:42", 0.5053f, 0.2681f, 0.6024f, 0.3011f),
        ),
        line(2, w("Cappuccino", 0.1345f, 0.3669f, 0.3370f, 0.4035f)),
        line(2, w("Croissant", 0.1354f, 0.4163f, 0.3159f, 0.4493f)),
        line(2, w("Orange", 0.1349f, 0.4656f, 0.2589f, 0.5008f), w("juice", 0.2943f, 0.4656f, 0.3917f, 0.5008f)),
        line(
            3,
            w("2", 0.4848f, 0.3668f, 0.4933f, 0.4012f),
            w("x", 0.5274f, 0.3668f, 0.5359f, 0.4012f),
            w("3.50", 0.5785f, 0.3668f, 0.6467f, 0.4012f),
        ),
        line(3, w("7.00", 0.7272f, 0.3660f, 0.8006f, 0.4036f)),
        line(
            3,
            w("1", 0.4846f, 0.4163f, 0.4936f, 0.4524f),
            w("x", 0.5296f, 0.4163f, 0.5385f, 0.4524f),
            w("2.80", 0.5745f, 0.4163f, 0.6465f, 0.4524f),
        ),
        line(3, w("2.80", 0.7272f, 0.4160f, 0.8006f, 0.4536f)),
        line(
            3,
            w("1", 0.4848f, 0.4652f, 0.4933f, 0.4996f),
            w("x", 0.5274f, 0.4652f, 0.5359f, 0.4996f),
            w("4.20", 0.5785f, 0.4652f, 0.6467f, 0.4996f),
        ),
        line(3, w("4.20", 0.7239f, 0.4650f, 0.8096f, 0.5029f)),
        line(4, w("Subtotal", 0.1331f, 0.5641f, 0.2940f, 0.5968f)),
        line(4, w("14.00", 0.7049f, 0.5637f, 0.8013f, 0.5996f)),
        line(4, w("VAT", 0.1391f, 0.6124f, 0.1921f, 0.6483f), w("7%", 0.2265f, 0.6119f, 0.2533f, 0.6477f)),
        line(4, w("0.98", 0.7255f, 0.6122f, 0.8104f, 0.6487f)),
        line(4, w("TOTAL", 0.1459f, 0.6634f, 0.2731f, 0.7022f)),
        line(4, w("EUR", 0.3241f, 0.6645f, 0.3958f, 0.7011f)),
        line(4, w("14", 0.9491f, 0.6629f, 0.9873f, 0.7043f)),
        line(
            5,
            w("Paid", 0.1327f, 0.7601f, 0.2130f, 0.7954f),
            w("by", 0.2488f, 0.7601f, 0.2755f, 0.7954f),
            w("card", 0.3202f, 0.7601f, 0.3916f, 0.7954f),
        ),
        line(5, w("Thank", 0.1340f, 0.8095f, 0.2303f, 0.8444f), w("you!", 0.2653f, 0.8095f, 0.3441f, 0.8444f)),
    )

    private val invoice = listOf(
        line(
            0,
            w("ACME", 0.0921f, 0.0657f, 0.1783f, 0.0945f),
            w("Office", 0.2091f, 0.0657f, 0.2892f, 0.0945f),
            w("Supplies", 0.3138f, 0.0657f, 0.4431f, 0.0945f),
            w("GmbH", 0.4739f, 0.0657f, 0.5540f, 0.0945f),
        ),
        line(
            0,
            w("Lindenweg", 0.0849f, 0.1072f, 0.1797f, 0.1303f),
            w("12,", 0.1897f, 0.1072f, 0.2147f, 0.1303f),
            w("80331", 0.2197f, 0.1072f, 0.2746f, 0.1303f),
            w("Muenchen", 0.2846f, 0.1072f, 0.3695f, 0.1303f),
            w("VAT", 0.3895f, 0.1072f, 0.4194f, 0.1303f),
            w("DE811234567", 0.4344f, 0.1072f, 0.5543f, 0.1303f),
        ),
        line(
            1,
            w("INVOICE", 0.0866f, 0.1633f, 0.2101f, 0.1884f),
            w("INV-2026-0815", 0.2421f, 0.1638f, 0.4568f, 0.1893f),
        ),
        line(
            1,
            w("Invoice", 0.0848f, 0.2033f, 0.1442f, 0.2264f),
            w("date:", 0.1591f, 0.2033f, 0.2037f, 0.2264f),
            w("2026-10-05", 0.2136f, 0.2033f, 0.3126f, 0.2264f),
            w("Due", 0.3572f, 0.2033f, 0.3869f, 0.2264f),
            w("date:", 0.4018f, 0.2033f, 0.4414f, 0.2264f),
            w("2026-11-04", 0.4513f, 0.2033f, 0.5503f, 0.2264f),
        ),
        line(2, w("Item", 0.0810f, 0.2571f, 0.1165f, 0.2807f)),
        line(2, w("Qty", 0.2841f, 0.2576f, 0.3070f, 0.2799f)),
        line(2, w("Price", 0.3474f, 0.2585f, 0.3915f, 0.2790f)),
        line(2, w("Amount", 0.4341f, 0.2580f, 0.5091f, 0.2795f)),
        line(
            2,
            w("Printer", 0.0836f, 0.2843f, 0.1410f, 0.3088f),
            w("paper", 0.1510f, 0.2848f, 0.2032f, 0.3094f),
            w("A4", 0.2132f, 0.2854f, 0.2343f, 0.3096f),
            w("(box)", 0.2444f, 0.2856f, 0.2914f, 0.3101f),
        ),
        line(2, w("2", 0.3445f, 0.2951f, 0.3682f, 0.2979f)),
        line(2, w("24.90", 0.3934f, 0.2854f, 0.4382f, 0.3075f)),
        line(2, w("49.80", 0.4850f, 0.2851f, 0.5362f, 0.3086f)),
        line(
            2,
            w("Toner", 0.0841f, 0.3137f, 0.1382f, 0.3363f),
            w("cartridge", 0.1480f, 0.3137f, 0.2218f, 0.3363f),
            w("black", 0.2366f, 0.3137f, 0.2808f, 0.3363f),
        ),
        line(2, w("89.00", 0.3898f, 0.3139f, 0.4393f, 0.3345f)),
        line(2, w("89.00", 0.4820f, 0.3132f, 0.5341f, 0.3368f)),
        line(
            2,
            w("Ballpoint", 0.0839f, 0.3409f, 0.1623f, 0.3638f),
            w("pens", 0.1721f, 0.3409f, 0.2113f, 0.3638f),
            w("(pack", 0.2211f, 0.3409f, 0.2700f, 0.3638f),
            w("of", 0.2798f, 0.3409f, 0.2945f, 0.3638f),
            w("10)", 0.3043f, 0.3409f, 0.3337f, 0.3638f),
            w("3", 0.3631f, 0.3409f, 0.3680f, 0.3638f),
        ),
        line(2, w("4.50", 0.4143f, 0.3405f, 0.4497f, 0.3634f)),
        line(2, w("13.50", 0.4924f, 0.3403f, 0.5449f, 0.3653f)),
        line(3, w("Subtotal", 0.0871f, 0.3948f, 0.1604f, 0.4162f)),
        line(3, w("152.30", 0.4030f, 0.3935f, 0.4598f, 0.4175f)),
        line(3, w("VAT", 0.0871f, 0.4216f, 0.1167f, 0.4448f), w("19%", 0.1314f, 0.4216f, 0.1610f, 0.4448f)),
        line(3, w("28.94", 0.4255f, 0.4219f, 0.4767f, 0.4453f)),
        line(3, w("TOTAL", 0.0891f, 0.4509f, 0.1620f, 0.4749f), w("EUR", 0.1828f, 0.4509f, 0.2244f, 0.4749f)),
        line(3, w("181.24", 0.5197f, 0.4498f, 0.5851f, 0.4760f)),
        line(
            4,
            w("Pay", 0.0838f, 0.5089f, 0.1137f, 0.5320f),
            w("to", 0.1236f, 0.5088f, 0.1386f, 0.5320f),
            w("IBAN", 0.1485f, 0.5088f, 0.1934f, 0.5319f),
            w("DE89", 0.2083f, 0.5087f, 0.2532f, 0.5318f),
            w("3704", 0.2681f, 0.5086f, 0.3030f, 0.5317f),
            w("0044", 0.3179f, 0.5085f, 0.3578f, 0.5317f),
            w("0532", 0.3727f, 0.5084f, 0.4126f, 0.5316f),
            w("0130", 0.4225f, 0.5084f, 0.4624f, 0.5315f),
            w("00", 0.4773f, 0.5083f, 0.4923f, 0.5314f),
            w("BIC", 0.5122f, 0.5082f, 0.5421f, 0.5314f),
            w("COBADEFFXXX", 0.5570f, 0.5080f, 0.7016f, 0.5313f),
        ),
    )
}
