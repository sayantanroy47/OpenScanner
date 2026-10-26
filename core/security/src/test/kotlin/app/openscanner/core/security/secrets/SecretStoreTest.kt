// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SecretStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun storeFile(): File = File(folder.root, "secrets.json")

    private val plaintext = "tok_live_9f83a1c0d_SECRET".encodeToByteArray()

    @Test
    fun `a value round-trips through the store`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("oauth.token", plaintext)
        assertArrayEquals(plaintext, store.get("oauth.token"))
    }

    @Test
    fun `an absent name reads as null`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        assertNull(store.get("nothing.here"))
    }

    @Test
    fun `contains tells presence without decrypting`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        assertFalse(store.contains("k"))
        store.put("k", plaintext)
        assertTrue(store.contains("k"))
    }

    @Test
    fun `names lists the entries and never their values`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("a", plaintext)
        store.put("b", plaintext)
        assertEquals(setOf("a", "b"), store.names())
    }

    @Test
    fun `a second put replaces the first value`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("k", plaintext)
        store.put("k", "second".encodeToByteArray())
        assertArrayEquals("second".encodeToByteArray(), store.get("k"))
        assertEquals(setOf("k"), store.names())
    }

    @Test
    fun `remove deletes the entry, and removing an absent one does nothing`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("k", plaintext)
        store.remove("k")
        assertNull(store.get("k"))
        store.remove("never.there")
        assertEquals(emptySet<String>(), store.names())
    }

    @Test
    fun `values survive a new store instance on the same file`() = runBlocking {
        val aead = TestAead.create()
        SecretStore(aead, storeFile()).put("k", plaintext)
        assertArrayEquals(plaintext, SecretStore(aead, storeFile()).get("k"))
    }

    @Test
    fun `the file never holds the plaintext`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("k", plaintext)
        val onDisk = storeFile().readBytes()
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("tok_live_9f83a1c0d_SECRET"))
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("9f83a1c0d"))
    }

    @Test
    fun `a ciphertext edited on disk fails authentication`() = runBlocking {
        val aead = TestAead.create()
        val store = SecretStore(aead, storeFile())
        store.put("k", plaintext)
        // The value is base64 inside a JSON string; flip one character in the middle of it.
        val text = storeFile().readText()
        val start = text.indexOf(':') + 2
        val index = start + 20
        val flipped = if (text[index] == 'A') 'B' else 'A'
        storeFile().writeText(text.substring(0, index) + flipped + text.substring(index + 1))
        val failure = assertThrows(SecretTamperedException::class.java) {
            runBlocking { SecretStore(aead, storeFile()).get("k") }
        }
        assertEquals("k", failure.name)
    }

    // Block bodies: JUnit requires a void test method, and `assertThrows` returns the exception it caught, so an expression body
    // that ends with it would return a value.
    @Test
    fun `a ciphertext moved under another name fails authentication`() {
        runBlocking {
            val aead = TestAead.create()
            val store = SecretStore(aead, storeFile())
            store.put("pin", plaintext)
            store.put("other", "x".encodeToByteArray())
            // Copy the sealed value of "pin" over the entry for "other": the name is the associated data, so it must not open.
            val json = storeFile().readText()
            val pinValue = Regex("\"pin\":\"([^\"]+)\"").find(json)!!.groupValues[1]
            val swapped = json.replace(Regex("\"other\":\"[^\"]+\""), "\"other\":\"$pinValue\"")
            storeFile().writeText(swapped)
            assertThrows(SecretTamperedException::class.java) {
                runBlocking { SecretStore(aead, storeFile()).get("other") }
            }
        }
    }

    @Test
    fun `a store written under another key cannot be read`() {
        runBlocking {
            SecretStore(TestAead.create(), storeFile()).put("k", plaintext)
            assertThrows(SecretTamperedException::class.java) {
                runBlocking { SecretStore(TestAead.create(), storeFile()).get("k") }
            }
        }
    }

    @Test
    fun `an unreadable file is an IO failure, not an empty store`() {
        storeFile().writeText("not json at all {")
        assertThrows(IOException::class.java) {
            runBlocking { SecretStore(TestAead.create(), storeFile()).contains("k") }
        }
    }

    @Test
    fun `an empty file reads as an empty store`() = runBlocking {
        storeFile().writeText("")
        assertEquals(emptySet<String>(), SecretStore(TestAead.create(), storeFile()).names())
    }

    @Test
    fun `no staging file is left behind after a write`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("a", plaintext)
        store.put("b", plaintext)
        store.remove("a")
        assertFalse(File(folder.root, "secrets.json.tmp").exists())
    }

    @Test
    fun `an empty value and a large value both round-trip`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        store.put("empty", ByteArray(0))
        val big = ByteArray(1_000_000) { (it % 251).toByte() }
        store.put("big", big)
        assertArrayEquals(ByteArray(0), store.get("empty"))
        assertArrayEquals(big, store.get("big"))
    }

    @Test
    fun `a store file in a directory that does not exist yet is created with it`() = runBlocking {
        val nested = File(folder.root, "no_backup/deeper/secrets.json")
        SecretStore(TestAead.create(), nested).put("k", plaintext)
        assertTrue(nested.exists())
    }

    @Test
    fun `a damaged file may contain a name it still mentions, and fails closed for it`() = runBlocking {
        val store = SecretStore(TestAead.create(), storeFile())
        assertFalse(store.mayContain("app_lock.pin"))
        storeFile().writeText("{\"app_lock.pin\": \"trunc")
        assertTrue(store.mayContain("app_lock.pin"))
        assertFalse(store.mayContain("other.name"))
    }
}
