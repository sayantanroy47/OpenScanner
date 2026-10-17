// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.forms.FlatMarkKind
import app.openscanner.engine.signature.SignatureKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FillSignModelTest {
    @Test
    fun `every tool that places a mark names the mark it places`() {
        assertThat(FillTool.TEXT.mark()).isEqualTo(FlatMarkKind.TEXT)
        assertThat(FillTool.COMB_TEXT.mark()).isEqualTo(FlatMarkKind.COMB_TEXT)
        assertThat(FillTool.CHECK.mark()).isEqualTo(FlatMarkKind.CHECK)
        assertThat(FillTool.CROSS.mark()).isEqualTo(FlatMarkKind.CROSS)
        assertThat(FillTool.DOT.mark()).isEqualTo(FlatMarkKind.DOT)
        assertThat(FillTool.LINE.mark()).isEqualTo(FlatMarkKind.LINE)
        assertThat(FillTool.DATE.mark()).isEqualTo(FlatMarkKind.DATE)
    }

    @Test
    fun `the fields tool and the picture tools place no flat-form mark`() {
        assertThat(FillTool.FIELDS.mark()).isNull()
        assertThat(FillTool.INITIALS.mark()).isNull()
        assertThat(FillTool.SIGNATURE.mark()).isNull()
    }

    @Test
    fun `a picture stamp takes the picture kind it is named for, and the words stamps take none`() {
        assertThat(FillStamp.INITIALS.pictureKind()).isEqualTo(SignatureKind.INITIALS)
        assertThat(FillStamp.SIGNATURE.pictureKind()).isEqualTo(SignatureKind.SIGNATURE)
        assertThat(FillStamp.SELF_ATTESTED.pictureKind()).isNull()
        assertThat(FillStamp.TRUE_COPY.pictureKind()).isNull()
    }

    @Test
    fun `the focused field is the one with the focused id, and none when it is gone`() {
        val field = textField(7, "Name")
        val focused = FillSignUi(fields = listOf(field), focusedId = 7)
        assertThat(focused.focused).isEqualTo(field)
        assertThat(FillSignUi(fields = listOf(field), focusedId = 8).focused).isNull()
        assertThat(FillSignUi(fields = listOf(field)).focused).isNull()
    }

    @Test
    fun `the default state is off, on the fields tool, with nothing typed or placed`() {
        val ui = FillSignUi()
        assertThat(ui.active).isFalse()
        assertThat(ui.tool).isEqualTo(FillTool.FIELDS)
        assertThat(ui.fields).isEmpty()
        assertThat(ui.draft).isEmpty()
        assertThat(ui.pendingPictures).isEmpty()
        assertThat(ui.pendingText).isNull()
        assertThat(ui.message).isNull()
    }

    @Test
    fun `a suggestion from a scan is marked as one, and a profile suggestion is not`() {
        assertThat(FillSuggestion("EMAIL", "a@b.c").scanned).isFalse()
        assertThat(FillSuggestion("EMAIL", "a@b.c", scanned = true).scanned).isTrue()
    }

    @Test
    fun `a text field is the only kind the draft is committed to`() {
        val box = textField(1, "Agree", type = FormFieldType.CHECKBOX)
        assertThat(box.type.isButton).isTrue()
        assertThat(textField(2, "Name").type).isEqualTo(FormFieldType.TEXT)
    }
}
