// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.form.DrawnBoxKind
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The designer's additions to the widget layout: a field's default value, and the drawn boxes a page reports (M4 4.2). */
class PdfFormDesignCodecTest {
    private fun textRow(name: String, defaultValue: String): Array<Any?> {
        val c = PdfFormCodec
        val row = arrayOfNulls<Any?>(c.STRIDE)
        row[c.ID] = 7
        row[c.TYPE] = 7
        row[c.RECT] = floatArrayOf(10f, 20f, 110f, 40f)
        row[c.NAME] = name.toByteArray(Charsets.UTF_8)
        row[c.VALUE] = ByteArray(0)
        row[c.OPTIONS] = arrayOf<Any?>()
        row[c.EXPORTS] = arrayOf<Any?>()
        row[c.SELECTED] = arrayOf<Any?>()
        row[c.FLAGS] = 0
        row[c.MAX_LEN] = 0
        row[c.TOOLTIP] = ByteArray(0)
        row[c.SCRIPTS] = arrayOfNulls<ByteArray>(4)
        row[c.CHECKED] = false
        row[c.ON_STATE] = ByteArray(0)
        row[c.SIGNED] = false
        row[c.HAS_APPEARANCE] = true
        row[c.DEFAULT] = defaultValue.toByteArray(Charsets.UTF_8)
        return row
    }

    @Test
    fun `a field's default value is read from its own slot`() {
        val field = PdfFormCodec.decode(textRow("Colour", "Blue"), page = 0).single()
        assertThat(field.defaultValue).isEqualTo("Blue")
        assertThat(field.value).isEmpty()
    }

    @Test
    fun `a field with no default value has an empty one`() {
        val field = PdfFormCodec.decode(textRow("Colour", ""), page = 0).single()
        assertThat(field.defaultValue).isEmpty()
    }

    @Test
    fun `the record of a drawn box is a kind and a box, and a partial record at the end is ignored`() {
        val values = floatArrayOf(
            0f, 10f, 20f, 110f, 40f,
            1f, 5f, 60f, 105f, 61f,
            0f, 1f, 2f,
        )
        val boxes = PdfFormCodec.drawnBoxes(values)
        assertThat(boxes).hasSize(2)
        assertThat(boxes[0].kind).isEqualTo(DrawnBoxKind.RECTANGLE)
        assertThat(boxes[0].rect).isEqualTo(PdfRect(10f, 20f, 110f, 40f))
        assertThat(boxes[1].kind).isEqualTo(DrawnBoxKind.LINE)
        assertThat(boxes[1].rect).isEqualTo(PdfRect(5f, 60f, 105f, 61f))
    }

    @Test
    fun `a page that draws nothing reports no boxes`() {
        assertThat(PdfFormCodec.drawnBoxes(FloatArray(0))).isEmpty()
    }
}
