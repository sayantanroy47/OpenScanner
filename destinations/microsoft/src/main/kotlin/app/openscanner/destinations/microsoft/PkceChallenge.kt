// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Proof Key for Code Exchange, RFC 7636 (FR-SND-009).
 *
 * The app has no client secret it could keep: an APK is readable by anyone. PKCE replaces the secret with a one-time
 * [verifier]
 * that never leaves the device until the code exchange, and sends only its SHA-256 [challenge] with the authorization
 * request.
 * Microsoft's public-client flow is this flow; the same class is in `destinations/drive`, which this module may not
 * depend on.
 */
internal class PkceChallenge(val verifier: String) {
    init {
        require(verifier.length in MIN_LENGTH..MAX_LENGTH) { "A code verifier is 43 to 128 characters" }
        require(verifier.all { it in UNRESERVED }) { "A code verifier uses only RFC 7636's unreserved characters" }
    }

    /** `base64url(SHA-256(verifier))` without padding. */
    val challenge: String = challengeFor(verifier)

    val method: String get() = METHOD

    companion object {
        const val METHOD = "S256"
        const val LENGTH = 64
        private const val MIN_LENGTH = 43
        private const val MAX_LENGTH = 128

        /** RFC 7636 section 4.1: `ALPHA / DIGIT / "-" / "." / "_" / "~"`. */
        const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

        /** A fresh verifier of [LENGTH] characters, each drawn uniformly from [UNRESERVED]. */
        fun generate(random: SecureRandom = SecureRandom()): PkceChallenge {
            // 66 characters do not divide 256, so a byte modulo 66 would favour the first ones; nextInt(bound) does
            // not.
            val verifier = buildString(LENGTH) {
                repeat(LENGTH) { append(UNRESERVED[random.nextInt(UNRESERVED.length)]) }
            }
            return PkceChallenge(verifier)
        }

        fun challengeFor(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        /** A random value of [bytes] bytes as unpadded base64url: the `state` parameter and multipart boundaries. */
        fun randomToken(random: SecureRandom = SecureRandom(), bytes: Int = 24): String {
            val raw = ByteArray(bytes).also(random::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        }
    }
}
