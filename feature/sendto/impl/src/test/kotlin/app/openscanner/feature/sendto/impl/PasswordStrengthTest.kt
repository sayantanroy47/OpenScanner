// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import org.junit.Assert.assertEquals
import org.junit.Test

/** The hint under the share sheet's one-off password (A10b-103): length first, kinds of character only on top of it. */
class PasswordStrengthTest {
    @Test
    fun `short passwords and short runs of digits are weak`() {
        assertEquals(PasswordStrength.WEAK, PasswordStrength.of(""))
        assertEquals(PasswordStrength.WEAK, PasswordStrength.of("Ab1!x"))
        assertEquals(PasswordStrength.WEAK, PasswordStrength.of("12345678901"))
    }

    @Test
    fun `eight letters of one kind are fair, and three kinds make them strong`() {
        assertEquals(PasswordStrength.FAIR, PasswordStrength.of("lighthouse"))
        assertEquals(PasswordStrength.FAIR, PasswordStrength.of("123456789012"))
        assertEquals(PasswordStrength.STRONG, PasswordStrength.of("Lighthou5e"))
    }

    @Test
    fun `twelve characters of two kinds are strong`() {
        assertEquals(PasswordStrength.STRONG, PasswordStrength.of("blue harbour lamp"))
        assertEquals(PasswordStrength.STRONG, PasswordStrength.of("harbourlamp7"))
    }
}
