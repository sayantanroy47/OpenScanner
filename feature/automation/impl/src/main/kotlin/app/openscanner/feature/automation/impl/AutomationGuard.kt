// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** How a caller got past the guard (M7 7.5, decision D10). */
enum class AuthPath {
    /** The system checked that the caller holds `${applicationId}.permission.AUTOMATE` before it delivered the request. */
    PERMISSION,

    /** The caller sent the automation key, and it matched the stored one. */
    KEY,
}

/** What the guard decided about one request. */
sealed interface GuardDecision {
    /** Automation is off in Settings. Nothing is run and nothing is answered. */
    data object Disabled : GuardDecision

    /** Automation is on, but the caller has neither the permission nor the right key. Nothing is run and nothing is answered. */
    data object Refused : GuardDecision

    /** The caller may send the request, through [path]. */
    data class Allowed(val path: AuthPath) : GuardDecision
}

/**
 * The gate every automation request passes first (M7 7.5, FR-WFL-004, decision D10).
 *
 * A refused request gets no answer at all, so a caller cannot tell a wrong key from a switch that is off. The key is compared in
 * constant time: both values are hashed with SHA-256 first, so the comparison takes the same time whatever the key's length.
 */
object AutomationGuard {
    /**
     * Decides one request.
     *
     * @param enabled the Automation switch in Settings.
     * @param permissionEnforced true when the system delivered the request to a component that requires the permission.
     * @param suppliedKey the key the request carried, or null when it carried none.
     * @param storedKey the automation key in the vault, or null when none has been made.
     */
    fun decide(enabled: Boolean, permissionEnforced: Boolean, suppliedKey: String?, storedKey: String?): GuardDecision {
        if (!enabled) return GuardDecision.Disabled
        if (permissionEnforced) return GuardDecision.Allowed(AuthPath.PERMISSION)
        if (suppliedKey.isNullOrEmpty() || storedKey.isNullOrEmpty()) return GuardDecision.Refused
        return if (sameSecret(suppliedKey, storedKey)) {
            GuardDecision.Allowed(AuthPath.KEY)
        } else {
            GuardDecision.Refused
        }
    }

    /** True when [a] and [b] are the same text, compared without a shortcut on the first difference. */
    fun sameSecret(a: String, b: String): Boolean {
        val digest = MessageDigest.getInstance(SHA_256)
        val left = digest.digest(a.toByteArray(Charsets.UTF_8))
        val right = digest.digest(b.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(left, right)
    }

    private const val SHA_256 = "SHA-256"
}

/** The automation key: 32 random bytes, written as unpadded base64url (43 characters), kept in the `SecretVault`. */
object AutomationKey {
    /** The name the key is stored under in the vault. */
    const val VAULT_NAME = "automation.key"

    /** The key's length in random bytes. */
    const val BYTES = 32

    /** A new key. Passing a [random] lets a test fix it. */
    fun generate(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** True when [key] is a key [generate] could have made. A stored value that is not one is treated as no key. */
    fun isWellFormed(key: String): Boolean {
        if (key.length != ENCODED_LENGTH) return false
        return runCatching { Base64.getUrlDecoder().decode(key).size == BYTES }.getOrDefault(false)
    }

    private const val ENCODED_LENGTH = 43
}
