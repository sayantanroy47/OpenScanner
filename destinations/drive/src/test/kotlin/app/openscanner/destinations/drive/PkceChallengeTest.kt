// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.SecureRandom
import java.security.SecureRandomSpi

/** RFC 7636: the verifier's shape, the S256 transform, and that two sign-ins never share a verifier. */
class PkceChallengeTest {
    @Test
    fun `a generated verifier is 64 characters long`() {
        assertThat(PkceChallenge.generate().verifier).hasLength(64)
    }

    @Test
    fun `a generated verifier uses only the unreserved characters`() {
        repeat(50) {
            val verifier = PkceChallenge.generate().verifier
            assertThat(verifier.all { it in PkceChallenge.UNRESERVED }).isTrue()
        }
    }

    @Test
    fun `the challenge matches RFC 7636 appendix B`() {
        val pkce = PkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")

        assertThat(pkce.challenge).isEqualTo("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
    }

    @Test
    fun `the method is S256`() {
        assertThat(PkceChallenge.generate().method).isEqualTo("S256")
    }

    @Test
    fun `two verifiers differ`() {
        val first = PkceChallenge.generate()
        val second = PkceChallenge.generate()

        assertThat(first.verifier).isNotEqualTo(second.verifier)
        assertThat(first.challenge).isNotEqualTo(second.challenge)
    }

    @Test
    fun `the challenge is unpadded base64url of 43 characters`() {
        val challenge = PkceChallenge.generate().challenge

        assertThat(challenge).hasLength(43)
        assertThat(challenge).doesNotContain("=")
        assertThat(challenge).doesNotContain("+")
        assertThat(challenge).doesNotContain("/")
    }

    @Test
    fun `a seeded generator is deterministic, so the verifier comes only from the random source`() {
        val first = PkceChallenge.generate(seeded(7))
        val second = PkceChallenge.generate(seeded(7))

        assertThat(first.verifier).isEqualTo(second.verifier)
    }

    @Test
    fun `a verifier shorter than 43 characters is refused`() {
        assertThrows(IllegalArgumentException::class.java) { PkceChallenge("a".repeat(42)) }
    }

    @Test
    fun `a verifier longer than 128 characters is refused`() {
        assertThrows(IllegalArgumentException::class.java) { PkceChallenge("a".repeat(129)) }
    }

    @Test
    fun `a verifier with a reserved character is refused`() {
        assertThrows(IllegalArgumentException::class.java) { PkceChallenge("a".repeat(50) + "+") }
    }

    @Test
    fun `random tokens are url safe and differ`() {
        val first = PkceChallenge.randomToken()
        val second = PkceChallenge.randomToken()

        assertThat(first).isNotEqualTo(second)
        assertThat(first.all { it in PkceChallenge.UNRESERVED }).isTrue()
        assertThat(first).hasLength(32)
    }

    /**
     * A [SecureRandom] whose bytes come from a fixed generator, so the same seed gives the same verifier. SHA1PRNG is not used: a
     * `setSeed` on it only supplements the seed, so its output is not guaranteed to repeat.
     */
    private fun seeded(seed: Long): SecureRandom {
        val source = java.util.Random(seed)
        val spi = object : SecureRandomSpi() {
            override fun engineSetSeed(extra: ByteArray) = Unit

            override fun engineNextBytes(bytes: ByteArray) {
                source.nextBytes(bytes)
            }

            override fun engineGenerateSeed(numBytes: Int): ByteArray = ByteArray(numBytes).also(source::nextBytes)
        }
        return object : SecureRandom(spi, null) {}
    }
}
