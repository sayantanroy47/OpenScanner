// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

/**
 * The plain-text store an older build would have written to, read and cleared by the migration.
 *
 * Conscrypt is off here. Robolectric installs Conscrypt as a JCE provider, and on this JDK the first `Cipher` a test uses after
 * that fails inside the JDK's own provider verification (`JarVerifier` cannot check its signatures through Conscrypt's X.509
 * code). The sealing this test performs uses Tink's AES-GCM, so it must run without that provider.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SharedPreferencesSecretSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit(commit = true) { clear() }
    }

    @Test
    fun `reads only the named keys, as bytes`() {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit(commit = true) {
            putString("token", "tok_1")
            putString("other", "keep")
        }
        val values = SharedPreferencesSecretSource(prefs, setOf("token", "missing")).read()
        assertEquals(setOf("token"), values.keys)
        assertArrayEquals("tok_1".encodeToByteArray(), values.getValue("token"))
    }

    @Test
    fun `clear removes the named keys from the disk and leaves the rest`() {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit(commit = true) {
            putString("token", "tok_1")
            putString("other", "keep")
        }
        SharedPreferencesSecretSource(prefs, setOf("token")).clear()
        // A fresh handle reads the file, not the in-memory copy, so this is what a restart would see.
        val reopened = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        assertFalse(reopened.contains("token"))
        assertEquals("keep", reopened.getString("other", null))
    }

    @Test
    fun `the migration moves a plain-text secret out of the preferences file for good`() = runBlocking {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit(commit = true) { putString("legacy.token", "tok_old_plaintext") }
        val secrets = SecretStore(TestAead.create(), java.io.File(folder.root, "secrets.json"))

        PlaintextMigration(secrets, listOf(SharedPreferencesSecretSource(prefs, setOf("legacy.token")))).runOnce()

        assertArrayEquals("tok_old_plaintext".encodeToByteArray(), secrets.get("legacy.token"))
        assertTrue(!context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("legacy.token"))
    }

    private companion object {
        const val FILE = "legacy_secrets_test"
    }
}
