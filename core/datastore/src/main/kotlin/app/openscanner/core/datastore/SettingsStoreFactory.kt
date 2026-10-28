// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The typed-DataStore factory (ADR-0014).
 *
 * Each feature owns its own file, `settings/<feature>.json`, created through this factory. There is
 * deliberately no single global settings object: a new feature adds a file, not a field.
 */
class SettingsStoreFactory(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /**
     * The DataStores already created, keyed by name.
     *
     * The cache is not an optimisation, it is a correctness requirement. DataStore enforces exactly one
     * active instance per file and throws `There are multiple DataStores active for the same file`
     * otherwise - so calling this twice for one name is not "slightly wasteful", it is a crash. That is
     * precisely what happened: `MainActivity` created the appearance store to resolve the theme, and
     * `AppearanceSection` created it again when the user opened Settings, so the app died on the tap.
     */
    private val stores = java.util.concurrent.ConcurrentHashMap<String, DataStore<Any?>>()

    /**
     * Creates (or reuses) the store for [name].
     *
     * The same `name` always yields the same DataStore, so any number of callers can ask for one
     * feature's settings. Each caller keeps its own [default], which only differs when two callers
     * disagree about what an absent file means - and a caller that disagrees is the bug, not the cache.
     *
     * @param name the feature's short name; becomes `settings/<name>.json`.
     */
    @Suppress("UNCHECKED_CAST")
    fun <T> create(name: String, serializer: KSerializer<T>, default: T): TypedSettingsStore<T> {
        val existing = stores[name]
        if (existing != null) return TypedSettingsStore(existing as DataStore<T>, default)
        val created = DataStoreFactory.create(
            serializer = JsonSerializer(serializer, default, json),
            // A damaged file is replaced with the defaults on the next read, so the setting is writable again. Without this the
            // corruption is thrown on every write, and the file is never repaired.
            corruptionHandler = ReplaceFileCorruptionHandler { default },
            scope = scope,
            produceFile = { context.dataStoreFile("settings/$name.json") },
        ) as DataStore<Any?>
        // putIfAbsent, so two threads racing on one name agree on a single instance rather than each
        // building one and one of them being discarded after DataStore has already registered it.
        val winner = stores.putIfAbsent(name, created) ?: created
        return TypedSettingsStore(winner as DataStore<T>, default)
    }
}

/** A settings file with one value; guarded reads never throw on a corrupt or missing file. */
class TypedSettingsStore<T>(
    private val dataStore: DataStore<T>,
    private val default: T,
) {
    /**
     * The value, as it changes. A read error must not crash the app: the default stands in for the value, and the read is tried
     * again a few times, so a collector that lives as long as the process keeps getting updates after a passing error rather than
     * stopping for good at the first one. After the last try the default is the value until the collector starts again.
     */
    val flow: Flow<T> = flow {
        // The tries are counted per collector and start again after every good read. retryWhen's own count runs for the life of
        // the collector, so three passing errors over a whole session ended the flow, and every screen and the app lock that
        // collect it stopped hearing of changes for good.
        var failures = 0L
        emitAll(
            dataStore.data
                .onEach { failures = 0L }
                .retryWhen { cause, _ ->
                    if (cause !is IOException) return@retryWhen false
                    val attempt = failures++
                    if (attempt == 0L) emit(default)
                    if (attempt >= READ_RETRIES) return@retryWhen false
                    delay(RETRY_PAUSE_MILLIS * (attempt + 1))
                    true
                }
                .catch { throwable -> if (throwable is IOException) emit(default) else throw throwable },
        )
    }

    /**
     * The value now, or the default when it cannot be read. A cancelled caller is cancelled, not handed the default: it must stop,
     * not go on as if the setting were unset.
     */
    suspend fun get(): T = try {
        flow.first()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        default
    }

    /**
     * The stored value, or null when it could not be read. For a caller to which the default is the unsafe answer (whether the
     * person finished onboarding, whether the app is locked), a read error must be told apart from a value that is really the
     * default.
     */
    suspend fun getOrNull(): T? = try {
        dataStore.data.first()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun set(value: T) {
        dataStore.updateData { value }
    }

    suspend fun update(transform: (T) -> T) {
        dataStore.updateData { current -> transform(current) }
    }
}

/** How many times [TypedSettingsStore.flow] reads again after a read error before it settles on the default. */
private const val READ_RETRIES = 3L

/** The pause before the first read again; each later one waits that much longer. */
private const val RETRY_PAUSE_MILLIS = 200L

/** kotlinx.serialization-backed [Serializer] for DataStore. */
internal class JsonSerializer<T>(
    private val serializer: KSerializer<T>,
    private val default: T,
    private val json: Json,
) : Serializer<T> {
    override val defaultValue: T = default

    override suspend fun readFrom(input: InputStream): T = try {
        val text = input.readBytes().decodeToString()
        if (text.isBlank()) default else json.decodeFromString(serializer, text)
    } catch (e: kotlinx.serialization.SerializationException) {
        // DataStore repairs only a CorruptionException (an IOException subclass), so that is what a bad file must raise.
        throw CorruptionException("Corrupt settings file; falling back to defaults", e)
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(json.encodeToString(serializer, t).encodeToByteArray())
    }
}
