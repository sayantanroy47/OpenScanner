// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassphraseHintTest {
    @Test
    fun `a passphrase not started is never a problem, even after the field was left`() {
        assertFalse(passphraseHintIsProblem(PassphraseStrength.TOO_SHORT, typed = false, leftFirst = true, secondTyped = false))
    }

    @Test
    fun `a short passphrase still being typed in the first field is a hint, not a problem`() {
        assertFalse(passphraseHintIsProblem(PassphraseStrength.TOO_SHORT, typed = true, leftFirst = false, secondTyped = false))
        assertFalse(passphraseHintIsProblem(PassphraseStrength.WEAK, typed = true, leftFirst = false, secondTyped = false))
    }

    @Test
    fun `leaving the first field makes an unmet rule a problem`() {
        assertTrue(passphraseHintIsProblem(PassphraseStrength.TOO_SHORT, typed = true, leftFirst = true, secondTyped = false))
        assertTrue(passphraseHintIsProblem(PassphraseStrength.WEAK, typed = true, leftFirst = true, secondTyped = false))
    }

    @Test
    fun `starting the second passphrase makes an unmet rule a problem`() {
        assertTrue(passphraseHintIsProblem(PassphraseStrength.TOO_SHORT, typed = true, leftFirst = false, secondTyped = true))
    }

    @Test
    fun `a fair or strong passphrase is never a problem`() {
        assertFalse(passphraseHintIsProblem(PassphraseStrength.FAIR, typed = true, leftFirst = true, secondTyped = true))
        assertFalse(passphraseHintIsProblem(PassphraseStrength.STRONG, typed = true, leftFirst = true, secondTyped = true))
    }
}
