// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The vault's envelope and its failure rules, host-side (FR-SND-006).
 *
 * The Keystore cipher needs a device, so the cipher here is a software AES-256-GCM with the same algorithm and the same IV and tag
 * sizes. Everything the vault itself decides (the stored form, the fresh IV, what reads as absent, what does not open) is tested
 * exactly as it runs on the phone.
 */
class EnvelopeSecretVaultTest {
    /** The preferences file, as a map. */
    private class MapStore : TextStore {
        val values = linkedMapOf<String, String>()

        override fun get(name: String): String? = values[name]

        override fun put(name: String, value: String) {
            values[name] = value
        }

        override fun remove(name: String) {
            values.remove(name)
        }
    }

    /** A real AES-256-GCM cipher under a key this test holds, standing in for the Keystore's key. */
    private class SoftwareAesGcm(private val key: SecretKey = newKey()) : SecretCipher {
        override fun seal(plain: ByteArray, associatedData: ByteArray): SealedValue {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            return SealedValue(cipher.iv, cipher.doFinal(plain))
        }

        override fun open(sealed: SealedValue, associatedData: ByteArray): ByteArray? = try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed.iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            cipher.doFinal(sealed.ciphertext)
        } catch (failure: GeneralSecurityException) {
            null
        }

        companion object {
            const val TRANSFORMATION = "AES/GCM/NoPadding"
            const val TAG_BITS = 128

            fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }

    private val store = MapStore()
    private val key = SoftwareAesGcm.newKey()
    private val vault = EnvelopeSecretVault(store, SoftwareAesGcm(key))

    @Test
    fun `a value written reads back as it was written`() {
        vault.write("drive.refresh_token", "1//abc-refresh")
        assertEquals("1//abc-refresh", vault.read("drive.refresh_token"))
    }

    @Test
    fun `non-ASCII text survives the round trip`() {
        vault.write("account", "Zoë, 文書 ✓")
        assertEquals("Zoë, 文書 ✓", vault.read("account"))
    }

    @Test
    fun `a name that was never written reads as absent`() {
        assertNull(vault.read("never-written"))
    }

    @Test
    fun `a deleted value reads as absent, and leaves nothing behind`() {
        vault.write("token", "secret")
        vault.delete("token")
        assertNull(vault.read("token"))
        assertEquals(emptyMap<String, String>(), store.values)
    }

    @Test
    fun `deleting a name that is not there is not an error`() {
        vault.delete("never-written")
        assertNull(vault.read("never-written"))
    }

    @Test
    fun `writing again replaces the value`() {
        vault.write("token", "first")
        vault.write("token", "second")
        assertEquals("second", vault.read("token"))
    }

    @Test
    fun `every write uses a fresh IV, so the same value never stores the same bytes`() {
        vault.write("a", "same value")
        vault.write("b", "same value")
        assertNotEquals(store.values.getValue("a"), store.values.getValue("b"))
    }

    @Test
    fun `the stored form is the IV and the ciphertext, each in base64, joined by a colon`() {
        vault.write("token", "x")
        val parts = store.values.getValue("token").split(":")
        assertEquals(2, parts.size)
        assertEquals(SecretEnvelope.IV_BYTES, Base64.getDecoder().decode(parts[0]).size)
        assertTrue(Base64.getDecoder().decode(parts[1]).isNotEmpty())
    }

    @Test
    fun `a value sealed under another key does not open, and reads as absent`() {
        vault.write("token", "secret")
        val otherKeyVault = EnvelopeSecretVault(store, SoftwareAesGcm(SoftwareAesGcm.newKey()))
        assertNull(otherKeyVault.read("token"))
    }

    @Test
    fun `a value copied under another name does not open there`() {
        vault.write("destination.drive", "1//refresh")
        store.values["destination.dropbox"] = store.values.getValue("destination.drive")
        assertNull(vault.read("destination.dropbox"))
        assertEquals("1//refresh", vault.read("destination.drive"))
    }

    @Test
    fun `a value sealed before names were bound still reads, and is sealed again under its name`() {
        val legacy = SoftwareAesGcm(key)
        store.values["token"] = SecretEnvelope.format(legacy.seal("old-token".toByteArray(), ByteArray(0)))
        assertEquals("old-token", vault.read("token"))
        assertNull(SoftwareAesGcm(key).open(SecretEnvelope.parse(store.values.getValue("token"))!!, ByteArray(0)))
        assertEquals("old-token", vault.read("token"))
    }

    @Test
    fun `a value altered in storage does not authenticate, and reads as absent`() {
        vault.write("token", "secret")
        val parts = store.values.getValue("token").split(":")
        val ciphertext = Base64.getDecoder().decode(parts[1])
        ciphertext[0] = (ciphertext[0].toInt() xor 0x01).toByte()
        store.values["token"] = parts[0] + ":" + Base64.getEncoder().encodeToString(ciphertext)
        assertNull(vault.read("token"))
    }

    @Test
    fun `an entry in any other form reads as absent rather than crashing the app`() {
        val malformed = listOf(
            "not-a-value",
            "a:b:c",
            ":",
            "!!!:???",
            Base64.getEncoder().encodeToString(ByteArray(8)) + ":" + Base64.getEncoder().encodeToString(ByteArray(16)),
            Base64.getEncoder().encodeToString(ByteArray(SecretEnvelope.IV_BYTES)) + ":",
        )
        for (entry in malformed) {
            store.values["entry"] = entry
            assertNull("entry '$entry' should read as absent", vault.read("entry"))
        }
    }

    @Test
    fun `the envelope round-trips a sealed value exactly`() {
        val sealed = SealedValue(ByteArray(SecretEnvelope.IV_BYTES) { it.toByte() }, byteArrayOf(1, 2, 3))
        val parsed = SecretEnvelope.parse(SecretEnvelope.format(sealed))
        assertNotNull(parsed)
        assertEquals(sealed.iv.toList(), parsed!!.iv.toList())
        assertEquals(sealed.ciphertext.toList(), parsed.ciphertext.toList())
    }

    @Test
    fun `an envelope with an IV of the wrong length is refused`() {
        val wrongIv = Base64.getEncoder().encodeToString(ByteArray(8)) + ":" + Base64.getEncoder().encodeToString(byteArrayOf(9))
        assertNull(SecretEnvelope.parse(wrongIv))
    }
}
