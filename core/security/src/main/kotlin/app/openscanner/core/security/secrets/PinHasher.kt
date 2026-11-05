// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The app PIN, kept as a salted, slow hash and never as the digits (FR-SEC-004).
 *
 * **Algorithm: PBKDF2-HMAC-SHA256 with 600 000 iterations** (the OWASP guidance for this PRF). Argon2id is what ADR-0007
 * names for password-derived keys, but the only FOSS Argon2 on the JVM is Bouncy Castle, and bundling its whole provider
 * to hash a four-to-eight digit number would add several megabytes to every build for no gain against an attacker who
 * already holds the hash. PBKDF2 is in the platform, so no dependency is added. The choice is recorded in the phase doc.
 *
 * OWASP lists Argon2id first. New PINs move to it when the backup format v2 brings an Argon2 implementation (A11b-009): the record
 * names its algorithm, so that move needs no change to the stored PINs.
 *
 * The record is self-describing, so the iteration count can be raised later without invalidating existing PINs:
 * `pbkdf2-sha256:<iterations>:<salt, base64>:<hash, base64>`.
 *
 * @param iterations the work factor for new records. Verification uses the count stored in the record.
 */
class PinHasher(
    private val iterations: Int = DEFAULT_ITERATIONS,
    private val random: SecureRandom = SecureRandom(),
) {
    init {
        require(iterations >= MIN_ITERATIONS) { "A PIN hash needs at least $MIN_ITERATIONS iterations" }
    }

    /** A new record for [pin], with a fresh random salt. Two calls with one PIN give two different records. */
    fun hash(pin: String): String {
        require(PinPolicy.isValid(pin)) { "A PIN is ${PinPolicy.MIN_LENGTH} to ${PinPolicy.MAX_LENGTH} digits" }
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val digest = derive(pin, salt, iterations)
        return listOf(ALGORITHM, iterations.toString(), encode(salt), encode(digest)).joinToString(SEPARATOR)
    }

    /**
     * True when [pin] matches [record]. A malformed record verifies nothing rather than throwing, so a damaged entry
     * behaves as a wrong PIN.
     */
    fun verify(pin: String, record: String): Boolean {
        val parts = record.split(SEPARATOR)
        if (parts.size != 4 || parts[0] != ALGORITHM) return false
        val count = parts[1].toIntOrNull() ?: return false
        if (count < MIN_ITERATIONS || count > MAX_ITERATIONS) return false
        val salt = decodeOrNull(parts[2]) ?: return false
        val expected = decodeOrNull(parts[3]) ?: return false
        if (expected.isEmpty()) return false
        val actual = derive(pin, salt, count)
        // MessageDigest.isEqual compares every byte whatever the first difference is, so the time taken does not show how
        // much of the hash matched.
        return MessageDigest.isEqual(actual, expected)
    }

    private fun derive(pin: String, salt: ByteArray, count: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, count, HASH_BITS)
        try {
            return SecretKeyFactory.getInstance(ALGORITHM_JCA).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decodeOrNull(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        /** The OWASP work factor for PBKDF2-HMAC-SHA256 (2023 guidance, still the floor in 2026). */
        const val DEFAULT_ITERATIONS = 600_000

        /** The lowest count a record may carry. Tests use it to keep the suite quick; the app never writes below the default. */
        const val MIN_ITERATIONS = 1_000

        /** The highest count a record may carry, so a hostile or corrupt record cannot pin the CPU. */
        const val MAX_ITERATIONS = 10_000_000

        const val SALT_BYTES = 16
        const val HASH_BITS = 256

        private const val ALGORITHM = "pbkdf2-sha256"
        private const val ALGORITHM_JCA = "PBKDF2WithHmacSHA256"
        private const val SEPARATOR = ":"
    }
}

/** What a PIN may look like: four to eight ASCII digits. Short enough to type on a lock screen, long enough to slow guessing. */
object PinPolicy {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8

    fun isValid(pin: String): Boolean =
        pin.length in MIN_LENGTH..MAX_LENGTH && pin.all { it in '0'..'9' }
}
