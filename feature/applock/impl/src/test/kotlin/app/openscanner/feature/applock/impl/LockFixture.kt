// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.security.SecuritySettings
import app.openscanner.core.security.secrets.PinHasher
import app.openscanner.core.security.secrets.SecretStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** A clock a test can move: the monotonic and wall clocks advance together, as they do on a phone. */
class FakeLockClock(
    var elapsed: Long = 1_000_000L,
    var wall: Long = 1_700_000_000_000L,
) : LockClock {
    override fun elapsedMillis(): Long = elapsed

    override fun wallMillis(): Long = wall

    fun advance(millis: Long) {
        elapsed += millis
        wall += millis
    }
}

/** A fresh Tink AES-256-GCM key, for host tests. The app uses the same primitive wrapped by the Keystore. */
fun testAead(): Aead {
    AeadConfig.register()
    return KeysetHandle.generateNew(AeadKeyTemplates.AES256_GCM).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
}

/**
 * The lock's collaborators on real files in [dir], with a fake clock and a switchable biometric.
 *
 * [restart] builds a second controller over the same files, as a new process would. The first one's scope is cancelled
 * first, which is what releases its DataStore for the new one to open.
 */
class LockFixture(private val dir: File, private val aead: Aead = testAead()) : AutoCloseable {
    var scope: CoroutineScope = newScope()
        private set

    val clock = FakeLockClock()
    var biometric = false

    val secrets: SecretStore = SecretStore(aead, File(dir, "secrets.json"))

    lateinit var settings: TypedSettingsStore<SecuritySettings>
        private set

    lateinit var lock: AppLockController
        private set

    init {
        open()
    }

    private fun open() {
        settings = TypedSettingsStore(
            DataStoreFactory.create(
                serializer = SecuritySerializer,
                scope = scope,
                produceFile = { File(dir, "security.json") },
            ),
            SecuritySettings.Default,
        )
        lock = AppLockController(
            settings = settings,
            secrets = secrets,
            hasher = PinHasher(iterations = PinHasher.MIN_ITERATIONS),
            clock = clock,
            biometricAvailable = { biometric },
            scope = scope,
        )
    }

    /**
     * Simulates a process restart: same files, same clock, new controller. It waits for the old scope to finish, because the old
     * DataStore releases its file only when its work has stopped, and a new one on the same file before that is refused.
     */
    suspend fun restart() {
        val old = scope.coroutineContext[Job]
        scope.cancel()
        old?.join()
        scope = newScope()
        open()
    }

    override fun close() {
        scope.cancel()
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

/**
 * Polls [condition] until it holds, failing after a few seconds: the controller publishes on its own coroutines. The condition
 * may suspend, so it can read the secret store as well as the settings.
 */
suspend fun eventually(message: String = "condition never became true", condition: suspend () -> Boolean) {
    withTimeout(FIVE_SECONDS) {
        while (!condition()) delay(POLL_MILLIS)
    }
    check(condition()) { message }
}

private const val FIVE_SECONDS = 5_000L
private const val POLL_MILLIS = 5L

/** The settings file as JSON, the same encoding as `core:datastore`'s own serializer. */
private object SecuritySerializer : Serializer<SecuritySettings> {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: SecuritySettings = SecuritySettings.Default

    override suspend fun readFrom(input: InputStream): SecuritySettings {
        val text = input.readBytes().decodeToString()
        return if (text.isBlank()) defaultValue else json.decodeFromString(SecuritySettings.serializer(), text)
    }

    override suspend fun writeTo(t: SecuritySettings, output: OutputStream) {
        output.write(json.encodeToString(SecuritySettings.serializer(), t).encodeToByteArray())
    }
}
