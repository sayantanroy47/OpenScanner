// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.content.Context
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.security.SecuritySettings
import app.openscanner.core.security.secrets.KeystoreSecretAead
import app.openscanner.core.security.secrets.PinHasher
import app.openscanner.core.security.secrets.PlaintextMigration
import app.openscanner.core.security.secrets.SecretStore
import app.openscanner.core.security.secrets.SharedPreferencesSecretSource
import app.openscanner.feature.applock.api.AppLockState
import app.openscanner.feature.applock.api.LockTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The device variant of `PlaintextStorageTest` (FR-SEC-005): the same paths, with the real Android Keystore wrapping the sealing
 * key instead of a test key. **Device lane: written in this phase, not run here.**
 *
 * It uses the app's own Keystore keyset and its own file names, so it does not touch the owner's lock, which lives in the
 * app's real files. Settings go in a store named `security_test`, because the app's live `security` store is already open in the
 * process and DataStore allows one open store per file. Every file under the app's data directory is then searched for the
 * secrets, with a control file to prove the search works.
 */
@RunWith(AndroidJUnit4::class)
class PlaintextStorageDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(context.noBackupFilesDir, "plaintext-storage-device-test")

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
        File(context.filesDir, "datastore/settings/$SETTINGS_TEST.json").delete()
        File(context.filesDir, "control-device.txt").delete()
    }

    @Test
    fun noPlaintextSecretIsReadableInAnyFileTheAppOwns() = runBlocking {
        dir.mkdirs()
        val secrets = SecretStore(KeystoreSecretAead.create(context), File(dir, "secrets.json"))
        val settings = SettingsStoreFactory(context, scope).create(SETTINGS_TEST, SecuritySettings.serializer(), SecuritySettings.Default)
        val lock = AppLockController(settings, secrets, PinHasher(), SystemLockClock, { false }, scope)
        lock.start()
        withTimeout(FIVE_SECONDS) { lock.state.first { it !is AppLockState.Unknown } }

        assertTrue(lock.enable(PIN, LockTimeout.ONE_MINUTE, biometric = false))
        val auth = (lock.verifyPin(PIN) as PinCheck.Accepted).authorization
        assertTrue(lock.changePin(auth, PIN_CHANGED))

        secrets.put("cloud.oauth.token", TOKEN.encodeToByteArray())

        val legacy = context.getSharedPreferences(LEGACY_FILE, Context.MODE_PRIVATE)
        legacy.edit { putString(LEGACY_KEY, LEGACY_PASSWORD) }
        assertEquals(1, PlaintextMigration(secrets, listOf(SharedPreferencesSecretSource(legacy, setOf(LEGACY_KEY)))).runOnce())

        // Through the app's own paths, the secrets still open with the Keystore key.
        assertTrue(lock.verifyPin(PIN_CHANGED) is PinCheck.Accepted)
        assertEquals(TOKEN, String(secrets.get("cloud.oauth.token")!!))
        assertEquals(LEGACY_PASSWORD, String(secrets.get(LEGACY_KEY)!!))

        // A control the search must find, so an empty result cannot come from looking in the wrong place.
        val control = File(context.filesDir, "control-device.txt").apply { writeText("control-$CONTROL") }
        assertTrue(filesContaining(CONTROL).contains(control))

        listOf(PIN, PIN_CHANGED, TOKEN, LEGACY_PASSWORD).forEach { needle ->
            val hits = filesContaining(needle)
            assertTrue("'$needle' is readable in ${hits.map { it.relativeTo(context.dataDir).path }}", hits.isEmpty())
        }
    }

    /** Every file under the app's data directory whose bytes contain [needle] as text. */
    private fun filesContaining(needle: String): List<File> =
        context.dataDir.walkTopDown()
            .filter { it.isFile }
            .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(needle) }
            .toList()

    private companion object {
        const val FIVE_SECONDS = 5_000L
        const val SETTINGS_TEST = "security_test"
        const val PIN = "318207"
        const val PIN_CHANGED = "640195"
        const val TOKEN = "tok_device_4c1e7_SECRET"
        const val LEGACY_FILE = "legacy_secrets_device_test"
        const val LEGACY_KEY = "legacy.password"
        const val LEGACY_PASSWORD = "Hunter2-device-plaintext"
        const val CONTROL = "CANARY-device-5b2d"
    }
}
