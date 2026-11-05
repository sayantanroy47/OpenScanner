// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AcrobatSpecialTest {
    @Test
    fun `a zip code is formatted from five digits`() {
        assertThat(AcrobatSpecial.format("12345", AcrobatSpecial.ZIP)).isEqualTo("12345")
        assertThat(AcrobatSpecial.format("1234", AcrobatSpecial.ZIP)).isEqualTo("1234")
        assertThat(AcrobatSpecial.format("12345-6789", AcrobatSpecial.ZIP)).isEqualTo("12345-6789")
    }

    @Test
    fun `a zip code with its extension is written with the dash`() {
        assertThat(AcrobatSpecial.format("123456789", AcrobatSpecial.ZIP_PLUS_FOUR)).isEqualTo("12345-6789")
        assertThat(AcrobatSpecial.format("12345", AcrobatSpecial.ZIP_PLUS_FOUR)).isEqualTo("12345")
        assertThat(AcrobatSpecial.format("1234567", AcrobatSpecial.ZIP_PLUS_FOUR)).isEqualTo("1234567")
    }

    @Test
    fun `a phone number is written in the North American mask`() {
        assertThat(AcrobatSpecial.format("5551234567", AcrobatSpecial.PHONE)).isEqualTo("(555) 123-4567")
        assertThat(AcrobatSpecial.format("555-123-4567", AcrobatSpecial.PHONE)).isEqualTo("(555) 123-4567")
        assertThat(AcrobatSpecial.format("555123456", AcrobatSpecial.PHONE)).isEqualTo("555123456")
    }

    @Test
    fun `a social security number is written with two dashes`() {
        assertThat(AcrobatSpecial.format("123456789", AcrobatSpecial.SSN)).isEqualTo("123-45-6789")
        assertThat(AcrobatSpecial.format("12345", AcrobatSpecial.SSN)).isEqualTo("12345")
    }

    @Test
    fun `text with no digits, or an unknown format, is left as it is`() {
        assertThat(AcrobatSpecial.format("abc", AcrobatSpecial.ZIP)).isEqualTo("abc")
        assertThat(AcrobatSpecial.format("12345", 9)).isEqualTo("12345")
    }

    @Test
    fun `a keystroke allows the mask's digits and punctuation up to the digits it holds`() {
        assertThat(AcrobatSpecial.acceptsKeystroke("", AcrobatSpecial.ZIP)).isTrue()
        assertThat(AcrobatSpecial.acceptsKeystroke("1234", AcrobatSpecial.ZIP)).isTrue()
        assertThat(AcrobatSpecial.acceptsKeystroke("123456", AcrobatSpecial.ZIP)).isFalse()
        assertThat(AcrobatSpecial.acceptsKeystroke("12a", AcrobatSpecial.ZIP)).isFalse()
        assertThat(AcrobatSpecial.acceptsKeystroke("12345-6789", AcrobatSpecial.ZIP_PLUS_FOUR)).isTrue()
        assertThat(AcrobatSpecial.acceptsKeystroke("(555) 1", AcrobatSpecial.PHONE)).isTrue()
        assertThat(AcrobatSpecial.acceptsKeystroke("555-", AcrobatSpecial.SSN)).isTrue()
        assertThat(AcrobatSpecial.acceptsKeystroke("55.", AcrobatSpecial.SSN)).isFalse()
        assertThat(AcrobatSpecial.acceptsKeystroke("1", 7)).isTrue()
        assertThat(AcrobatSpecial.acceptsKeystroke("1a", 7)).isTrue()
    }

    @Test
    fun `a committed special value is empty or has its digits`() {
        assertThat(AcrobatSpecial.isComplete("", AcrobatSpecial.PHONE)).isTrue()
        assertThat(AcrobatSpecial.isComplete("555", AcrobatSpecial.PHONE)).isFalse()
        assertThat(AcrobatSpecial.isComplete("5551234567", AcrobatSpecial.PHONE)).isTrue()
        assertThat(AcrobatSpecial.isComplete("12345", AcrobatSpecial.ZIP_PLUS_FOUR)).isTrue()
        assertThat(AcrobatSpecial.isComplete("123456789", AcrobatSpecial.ZIP_PLUS_FOUR)).isTrue()
        assertThat(AcrobatSpecial.isComplete("12", AcrobatSpecial.SSN)).isFalse()
        assertThat(AcrobatSpecial.isComplete("x", 7)).isTrue()
    }

    @Test
    fun `an unknown special index is allowed while typing and committed, as the date keystrokes allow theirs`() {
        assertThat(AcrobatRunner.keystroke("AFSpecial_Keystroke(9);", "anything")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFSpecial_Keystroke(9);", "anything")).isEqualTo(ScriptOutcome.Ran(true))
    }

    @Test
    fun `the digits of each format are its mask's digits`() {
        assertThat(AcrobatSpecial.digitsOf(AcrobatSpecial.ZIP)).isEqualTo(5)
        assertThat(AcrobatSpecial.digitsOf(AcrobatSpecial.ZIP_PLUS_FOUR)).isEqualTo(9)
        assertThat(AcrobatSpecial.digitsOf(AcrobatSpecial.PHONE)).isEqualTo(10)
        assertThat(AcrobatSpecial.digitsOf(AcrobatSpecial.SSN)).isEqualTo(9)
        assertThat(AcrobatSpecial.digitsOf(4)).isNull()
    }
}
