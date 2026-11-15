// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore

import android.content.Context
import app.openscanner.core.common.OsLog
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
        val file = context.dataStoreFile("settings/$name.json")
        val created = DataStoreFactory.create(
            serializer = JsonSerializer(serializer, default, json),
            // A damaged file is replaced with the defaults on the next read, so the setting is writable again. Without this the
            // corruption is thrown on every write, and the file is never repaired. The unreadable file is copied aside first
            // (A14b-008): a file a newer build wrote, read after a downgrade, can then still be recovered.
            corruptionHandler = ReplaceFileCorruptionHandler {
                keepCorruptCopy(file)
                default
            },
            scope = scope,
            produceFile = { file },
        ) as DataStore<Any?>
        // putIfAbsent, so two threads racing on one name agree on a single instance rather than each
        // building one and one of them being discarded after DataStore has already registered it.
        val winner = stores.putIfAbsent(name, created) ?: created
        return TypedSettingsStore(winner as DataStore<T>, default)
    }
}

/**
 * Copies a settings file that could not be read to `<name>.json.corrupt` beside it, before the defaults replace it (A14b-008). Only
 * the latest unreadable copy is kept. A copy that cannot be made is logged and does not stop the repair: a store that stays broken is
 * worse than one that starts again from the defaults.
 */
internal fun keepCorruptCopy(file: java.io.File) {
    try {
        if (file.isFile) file.copyTo(java.io.File(file.parentFile, file.name + CORRUPT_SUFFIX), overwrite = true)
    } catch (failed: IOException) {
        OsLog.e(SETTINGS_TAG, "An unreadable settings file could not be kept", failed)
    }
}

/** The suffix of the copy [keepCorruptCopy] keeps of an unreadable settings file. */
internal const val CORRUPT_SUFFIX: String = ".corrupt"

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
     *
     * A read error is tried again with the same pauses as [flow] (R12a-001). Taking the first value of [flow] instead would hand back
     * the default at the first error, so a single I/O hiccup would read as "setting off" for the caller.
     */
    suspend fun get(): T {
        var failures = 0L
        while (true) {
            try {
                return dataStore.data.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: IOException) {
                if (failures >= READ_RETRIES) return default
                failures++
                delay(RETRY_PAUSE_MILLIS * failures)
            } catch (_: Exception) {
                return default
            }
        }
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

    /**
     * Saves [value]. A write the disk refuses is logged and dropped, not thrown: the callers are background scopes with no handler, and
     * an IOException that escapes one ends the app. The value stays the previous one, which [flow] keeps showing.
     */
    suspend fun set(value: T) {
        guardedWrite { dataStore.updateData { value } }
    }

    /** [set] with the new value computed from the stored one; the same rule for a refused write. */
    suspend fun update(transform: (T) -> T) {
        guardedWrite { dataStore.updateData { current -> transform(current) } }
    }

    /**
     * [set], returning whether the value was saved (A14b-007). For a write whose loss the person must hear about: the wrong-PIN counter
     * and its lock-out, and the consent to send. False means the disk refused it and the previous value stands.
     */
    suspend fun trySet(value: T): Boolean = guardedWrite { dataStore.updateData { value } }

    /** [update], returning whether the new value was saved; see [trySet]. */
    suspend fun tryUpdate(transform: (T) -> T): Boolean = guardedWrite { dataStore.updateData { current -> transform(current) } }

    private suspend fun guardedWrite(write: suspend () -> Unit): Boolean = try {
        write()
        true
    } catch (failed: IOException) {
        // The exception's class is logged, never its message or the value: a setting can hold a person's words.
        OsLog.e(SETTINGS_TAG, "A setting could not be saved", failed)
        false
    }
}

/**
 * A settings schema that pulls its own values back into the range the screens offer (R12a-002).
 *
 * A file written by another build, edited by hand or restored from a backup is decoded as it is. [validated] is then called on
 * every value read from the file, so a value no screen can produce (an auto-capture window of 0 ms, a version count of 0) is
 * replaced before a feature sees it. A valid value is returned unchanged.
 */
interface ValidatedSettings<T> {
    fun validated(): T
}

/** Applies [ValidatedSettings.validated] to a value read from a file; a schema without it is returned as it was decoded. */
@Suppress("UNCHECKED_CAST")
internal fun <T> validatedOnRead(value: T): T =
    if (value is ValidatedSettings<*>) (value as ValidatedSettings<T>).validated() else value

/** The log tag of the settings store. */
private const val SETTINGS_TAG = "Settings"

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
        if (text.isBlank()) default else validatedOnRead(json.decodeFromString(serializer, text))
    } catch (e: kotlinx.serialization.SerializationException) {
        // DataStore repairs only a CorruptionException (an IOException subclass), so that is what a bad file must raise.
        throw CorruptionException("Corrupt settings file; falling back to defaults", e)
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(json.encodeToString(serializer, t).encodeToByteArray())
    }
}
