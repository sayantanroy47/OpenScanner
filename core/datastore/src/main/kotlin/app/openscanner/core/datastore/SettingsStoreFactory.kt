package app.openscanner.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.dataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The typed-DataStore factory (IMPLEMENTATION_PLAN §3.6).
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
     * Creates (or reuses) the store for [name].
     *
     * @param name the feature's short name; becomes `settings/<name>.json`.
     */
    fun <T> create(name: String, serializer: KSerializer<T>, default: T): TypedSettingsStore<T> =
        TypedSettingsStore(
            dataStore = DataStoreFactory.create(
                serializer = JsonSerializer(serializer, default, json),
                scope = scope,
                produceFile = { context.dataStoreFile("settings/$name.json") },
            ),
            default = default,
        )
}

/** A settings file with one value; guarded reads never throw on a corrupt or missing file. */
class TypedSettingsStore<T>(
    private val dataStore: DataStore<T>,
    private val default: T,
) {
    val flow: Flow<T> = dataStore.data.catch { throwable ->
        // A corrupt settings file must not crash the app: fall back to defaults and let the next
        // write repair the file.
        if (throwable is IOException) emit(default) else throw throwable
    }

    suspend fun get(): T = runCatching { flow.first() }.getOrDefault(default)

    suspend fun set(value: T) {
        dataStore.updateData { value }
    }

    suspend fun update(transform: (T) -> T) {
        dataStore.updateData { current -> transform(current) }
    }
}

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
        throw IOException("Corrupt settings file; falling back to defaults", e)
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(json.encodeToString(serializer, t).encodeToByteArray())
    }
}
