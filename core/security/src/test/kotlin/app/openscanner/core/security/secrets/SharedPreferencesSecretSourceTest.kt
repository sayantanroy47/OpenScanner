// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import android.content.Context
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

/** The plain-text store an older build would have written to, read and cleared by the migration. */
@RunWith(RobolectricTestRunner::class)
class SharedPreferencesSecretSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `reads only the named keys, as bytes`() {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit().putString("token", "tok_1").putString("other", "keep").commit()
        val values = SharedPreferencesSecretSource(prefs, setOf("token", "missing")).read()
        assertEquals(setOf("token"), values.keys)
        assertArrayEquals("tok_1".encodeToByteArray(), values.getValue("token"))
    }

    @Test
    fun `clear removes the named keys from the disk and leaves the rest`() {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit().putString("token", "tok_1").putString("other", "keep").commit()
        SharedPreferencesSecretSource(prefs, setOf("token")).clear()
        // A fresh handle reads the file, not the in-memory copy, so this is what a restart would see.
        val reopened = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        assertFalse(reopened.contains("token"))
        assertEquals("keep", reopened.getString("other", null))
    }

    @Test
    fun `the migration moves a plain-text secret out of the preferences file for good`() = runBlocking {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit().putString("legacy.token", "tok_old_plaintext").commit()
        val secrets = SecretStore(TestAead.create(), java.io.File(folder.root, "secrets.json"))

        PlaintextMigration(secrets, listOf(SharedPreferencesSecretSource(prefs, setOf("legacy.token")))).runOnce()

        assertArrayEquals("tok_old_plaintext".encodeToByteArray(), secrets.get("legacy.token"))
        assertTrue(!context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains("legacy.token"))
    }

    private companion object {
        const val FILE = "legacy_secrets_test"
    }
}
