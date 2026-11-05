// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfPasswordsTest {
    @Test
    fun `a protected file needs a user password`() {
        assertThat(PdfPasswords.problem(userPassword = "", ownerPassword = "")).isEqualTo(PdfPasswords.REASON_EMPTY)
    }

    @Test
    fun `a matching password with no owner password is fine`() {
        assertThat(PdfPasswords.problem(userPassword = "secret", ownerPassword = "", confirmation = "secret")).isNull()
    }

    @Test
    fun `a confirmation that differs from the password is a mismatch`() {
        assertThat(PdfPasswords.problem(userPassword = "secret", ownerPassword = "", confirmation = "secre"))
            .isEqualTo(PdfPasswords.REASON_MISMATCH)
    }

    @Test
    fun `without a confirmation, the confirmation is not checked`() {
        assertThat(PdfPasswords.problem(userPassword = "secret", ownerPassword = "")).isNull()
    }

    @Test
    fun `a password of exactly the writer's limit is accepted`() {
        val limit = "a".repeat(PdfPasswords.MAX_BYTES)

        assertThat(PdfPasswords.problem(limit, ownerPassword = "", confirmation = limit)).isNull()
    }

    @Test
    fun `a password one byte past the limit is refused rather than cut short`() {
        val over = "a".repeat(PdfPasswords.MAX_BYTES + 1)

        assertThat(PdfPasswords.problem(over, ownerPassword = "", confirmation = over)).isEqualTo(PdfPasswords.REASON_TOO_LONG)
    }

    @Test
    fun `the limit counts UTF-8 bytes, so accented characters use up more of it`() {
        // 64 characters of two bytes each is 128 bytes, one past the limit, though it is only 64 characters.
        val accented = "é".repeat(64)

        assertThat(accented.length).isEqualTo(64)
        assertThat(PdfPasswords.problem(accented, ownerPassword = "", confirmation = accented)).isEqualTo(PdfPasswords.REASON_TOO_LONG)
    }

    @Test
    fun `an owner password that is too long is refused too`() {
        val over = "b".repeat(PdfPasswords.MAX_BYTES + 1)

        assertThat(PdfPasswords.problem(userPassword = "secret", ownerPassword = over)).isEqualTo(PdfPasswords.REASON_TOO_LONG)
    }

    @Test
    fun `the owner password defaults to the user password when none is given`() {
        assertThat(PdfPasswords.ownerFor(userPassword = "secret", ownerPassword = "")).isEqualTo("secret")
    }

    @Test
    fun `a given owner password is kept as it is`() {
        assertThat(PdfPasswords.ownerFor(userPassword = "secret", ownerPassword = "owner")).isEqualTo("owner")
    }

    @Test
    fun `a restricted file with no owner password gets a random one, never the user password`() {
        val first = PdfPasswords.ownerFor(userPassword = "secret", ownerPassword = "", restricted = true)
        val second = PdfPasswords.ownerFor(userPassword = "secret", ownerPassword = "", restricted = true)

        assertThat(first).isNotEqualTo("secret")
        assertThat(first).isNotEqualTo(second)
        assertThat(first.toByteArray(Charsets.UTF_8).size).isAtMost(PdfPasswords.MAX_BYTES)
    }

    @Test
    fun `an unrestricted file with no owner password uses the user password, and a given one is kept`() {
        assertThat(PdfPasswords.ownerFor(userPassword = "secret", ownerPassword = "", restricted = false)).isEqualTo("secret")
        assertThat(PdfPasswords.ownerFor(userPassword = "secret", ownerPassword = "owner", restricted = true)).isEqualTo("owner")
    }

    @Test
    fun `the keyed owner is the same for the same key and password, so a retry writes the same owner password`() {
        val key = ByteArray(32) { it.toByte() }

        assertThat(PdfPasswords.keyedOwner(key, "secret")).isEqualTo(PdfPasswords.keyedOwner(key, "secret"))
    }

    @Test
    fun `the keyed owner is never the user password and changes with the key`() {
        val key = ByteArray(32) { it.toByte() }
        val other = ByteArray(32) { (it + 1).toByte() }
        val owner = PdfPasswords.keyedOwner(key, "secret")

        assertThat(owner).isNotEqualTo("secret")
        assertThat(owner).isNotEqualTo(PdfPasswords.keyedOwner(other, "secret"))
        assertThat(owner.toByteArray(Charsets.UTF_8).size).isAtMost(PdfPasswords.MAX_BYTES)
    }

    @Test
    fun `the keyed owner is the digest the send path wrote before the rule moved here`() {
        // HMAC-SHA256 of "owner:" + the user password, under the key, as lowercase hex: the digest the send path computed before the
        // rule moved here, so a retry after the move writes the same owner password as the attempt before it.
        val key = ByteArray(32) { 7 }
        val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply {
            init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        }
        val expected = mac.doFinal("owner:secret".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        assertThat(PdfPasswords.keyedOwner(key, "secret")).isEqualTo(expected)
    }
}
