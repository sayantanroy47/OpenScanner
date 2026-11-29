// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.security.SecuritySettings
import app.openscanner.core.security.secrets.LegacySecretSource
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * FR-SEC-005's requirement, checked on the app's real storage: after the app has used its secrets, none of them is readable
 * in any file the app owns.
 *
 * The secrets go in through the app's own paths: the lock's PIN and its change, a token through the secret store, and a
 * plain-text password left behind by an older build and moved by the migration. Then every file under the app's data
 * directory (databases, shared preferences, the DataStore files, the no-backup folder, and the rest) is searched for each
 * secret's bytes. A control file holding a known string proves the search would have found it, so a search that found
 * nothing because it looked in the wrong place cannot pass.
 *
 * The Keystore is not present under Robolectric, so the sealing key is a Tink key made in memory: the storage claim is the
 * same, and the Keystore wrapping is checked on a device (`KeystoreSecretAeadDeviceTest`). Conscrypt is off for the same
 * reason as in `SharedPreferencesSecretSourceTest`: Tink's AES-GCM cannot run through it on this JDK.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PlaintextStorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `no plaintext secret is readable in any file the app owns`() = runBlocking {
        val secrets = SecretStore(testAead(), File(context.noBackupFilesDir, "secrets.json"))
        val settings = SettingsStoreFactory(context, scope).create(
            SecuritySettings.STORE,
            SecuritySettings.serializer(),
            SecuritySettings.Default,
        )
        val clock = FakeLockClock()
        val lock = AppLockController(settings, secrets, PinHasher(PinHasher.MIN_ITERATIONS), clock, { false }, scope)
        lock.start()
        eventually { lock.state.value !is AppLockState.Unknown }

        // 1. The app PIN, set up and then changed through the lock's own paths.
        assertTrue(lock.enable(PIN, LockTimeout.ONE_MINUTE, biometric = false))
        val auth = (lock.verifyPin(PIN) as PinCheck.Accepted).authorization
        assertTrue(lock.changePin(auth, PIN_CHANGED))

        // 2. A token, through the secret store the way a feature will write one.
        secrets.put("cloud.oauth.token", TOKEN.encodeToByteArray())

        // 3. A password an older build left in plain shared preferences, moved out by the migration.
        val legacy = context.getSharedPreferences(LEGACY_FILE, Context.MODE_PRIVATE)
        legacy.edit { putString(LEGACY_KEY, LEGACY_PASSWORD) }
        val source: LegacySecretSource = SharedPreferencesSecretSource(legacy, setOf(LEGACY_KEY))
        assertEquals(1, PlaintextMigration(secrets, listOf(source)).runOnce())

        // The secrets are all still usable through the app's paths.
        assertTrue(lock.verifyPin(PIN_CHANGED) is PinCheck.Accepted)
        assertEquals(TOKEN, String(secrets.get("cloud.oauth.token")!!))
        assertEquals(LEGACY_PASSWORD, String(secrets.get(LEGACY_KEY)!!))

        // Nothing in the app's storage holds any of them.
        val needles = listOf(PIN, PIN_CHANGED, TOKEN, LEGACY_PASSWORD)
        needles.forEach { needle ->
            val hits = filesContaining(needle)
            assertTrue("'$needle' is readable in ${hits.map { it.relativeTo(context.dataDir).path }}", hits.isEmpty())
        }
    }

    @Test
    fun `the search finds a plain-text control file, so an empty result means something`() {
        val control = File(context.filesDir, "control.txt")
        control.writeText("control-$CONTROL")
        try {
            val hits = filesContaining(CONTROL)
            assertEquals(listOf("files/control.txt"), hits.map { it.relativeTo(context.dataDir).path.replace('\\', '/') })
        } finally {
            control.delete()
        }
    }

    /** Every file under the app's data directory whose bytes contain [needle] as text. */
    private fun filesContaining(needle: String): List<File> =
        context.dataDir.walkTopDown()
            .filter { it.isFile }
            .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(needle) }
            .toList()

    private companion object {
        const val PIN = "846213"
        const val PIN_CHANGED = "554433"
        const val TOKEN = "tok_live_9f83a1c0d_SECRET"
        const val LEGACY_FILE = "legacy_secrets"
        const val LEGACY_KEY = "legacy.password"
        const val LEGACY_PASSWORD = "Hunter2-old-plaintext"
        const val CONTROL = "CANARY-7f3a9e51"
    }
}
