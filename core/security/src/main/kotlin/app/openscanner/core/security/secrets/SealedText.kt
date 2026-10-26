// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import com.google.crypto.tink.Aead
import java.security.GeneralSecurityException
import java.util.Base64

/**
 * Short text kept in a database column, sealed under the app's Tink [Aead] (FR-SEC-005, ADR-0007).
 *
 * A sealed value is [PREFIX] followed by the base64 of the AEAD output, so it can be told apart from text written before
 * sealing existed. The [context] (for a database row, the row's id) is the associated data: a value copied onto another row
 * does not open there. That is the same tamper check [SecretStore] makes for its own entries.
 *
 * [open] returns text that is not sealed as it is. That is for rows written before this class existed; a caller that rewrites
 * them with [seal] (the barcode history does, once, at launch) leaves no plain text behind.
 */
class SealedText(private val aead: Aead) {
    /** The sealed form of [plain], bound to [context]. A new nonce each call, so the same text seals differently each time. */
    fun seal(plain: String, context: String): String =
        PREFIX + Base64.getEncoder().encodeToString(aead.encrypt(plain.encodeToByteArray(), context.encodeToByteArray()))

    /** True when [stored] is a sealed value rather than text written before sealing. */
    fun isSealed(stored: String): Boolean = stored.startsWith(PREFIX)

    /**
     * True when [stored] is a value this class sealed for the row named [context]: it has the prefix and it
     * authenticates under that row.
     *
     * Text written before sealing existed can begin with the prefix too (a barcode whose text starts with "v1:"). That
     * text does not authenticate, so it reads as not sealed and can be sealed now, rather than being skipped and then
     * lost when it is opened.
     */
    fun isSealed(stored: String, context: String): Boolean =
        isSealed(stored) && runCatching { open(stored, context) }.isSuccess

    /**
     * The text behind [stored] for the row named [context].
     *
     * @throws SecretTamperedException when a sealed value does not authenticate under [context]: it was edited, or moved from
     *   another row. The caller must not show a substitute for it.
     */
    fun open(stored: String, context: String): String {
        if (!isSealed(stored)) return stored
        val sealed = try {
            Base64.getDecoder().decode(stored.removePrefix(PREFIX))
        } catch (failure: IllegalArgumentException) {
            throw SecretTamperedException(context, GeneralSecurityException("The sealed text is not base64", failure))
        }
        val plain = try {
            aead.decrypt(sealed, context.encodeToByteArray())
        } catch (failure: GeneralSecurityException) {
            throw SecretTamperedException(context, failure)
        }
        return plain.decodeToString()
    }

    companion object {
        /** Marks a sealed value. Text starting with it is read as sealed; anything else is read as it was written. */
        const val PREFIX = "v1:"
    }
}
