// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.form

import app.openscanner.core.security.secrets.SecretStore
import app.openscanner.core.security.secrets.SecretTamperedException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * The encrypted "My Profile" and the values a person typed into form fields before (M4 4.1, FR-FRM-005).
 *
 * Both are personal data, so both are kept as secrets in the app's [SecretStore], sealed under the Keystore-wrapped key, and never in
 * the database. The profile is one entry: the value of each profile field by its name. The recent entries are one entry too: the values
 * typed into each form field, by the field's name, newest first.
 *
 * A secret that no longer authenticates is treated as never having been kept and removed, so the person is asked again rather than
 * shown a value that was swapped on disk. An unreadable store reads as empty.
 */
class FillProfileRepository(
    private val secrets: SecretStore,
) {
    /** The profile values by profile-field name, or an empty map when none is kept. Blank values are never stored. */
    suspend fun profile(): Map<String, String> = read(PROFILE_NAME, profileSerializer) ?: emptyMap()

    /** Replaces the profile with [values]. Blank values and names are dropped, and each value is trimmed. */
    suspend fun saveProfile(values: Map<String, String>) {
        val clean = values
            .filterKeys { it.isNotBlank() }
            .mapValues { (_, value) -> value.trim() }
            .filterValues { it.isNotEmpty() }
        if (clean.isEmpty()) {
            secrets.remove(PROFILE_NAME)
        } else {
            secrets.put(PROFILE_NAME, Json.encodeToString(profileSerializer, clean).encodeToByteArray())
        }
    }

    /** Removes the whole profile. Nothing is filled from it afterwards. */
    suspend fun clearProfile() {
        secrets.remove(PROFILE_NAME)
    }

    /** The values typed into the form field [fieldName] before, newest first. Empty when there are none. */
    suspend fun recentEntries(fieldName: String): List<String> = recentMap()[fieldName] ?: emptyList()

    /**
     * Replaces the recent values of [fieldName] with [entries]. The number of fields kept is capped, so a long-lived install does not grow
     * the store without limit: the field that was used longest ago is forgotten first.
     */
    suspend fun saveRecentEntries(fieldName: String, entries: List<String>) = recentWrites.withLock {
        // Read, change and write back as one step: two fields saved together would each read the other's old map, and the later write
        // would drop the other field's values.
        val map = LinkedHashMap(recentMap())
        map.remove(fieldName)
        val clean = entries.filter { it.isNotBlank() }.take(MAX_ENTRIES_PER_FIELD)
        if (clean.isNotEmpty()) map[fieldName] = clean
        while (map.size > MAX_FIELDS) map.remove(map.keys.first())
        if (map.isEmpty()) {
            secrets.remove(RECENT_NAME)
        } else {
            secrets.put(RECENT_NAME, Json.encodeToString(recentSerializer, map).encodeToByteArray())
        }
    }

    /** Serialises [saveRecentEntries]; the store holds one map for every field, so each write must start from the last one. */
    private val recentWrites = Mutex()

    private suspend fun recentMap(): Map<String, List<String>> = read(RECENT_NAME, recentSerializer) ?: emptyMap()

    /** The value under [name], decoded, or null when there is none. A tampered or unreadable entry is removed or ignored. */
    private suspend fun <T> read(name: String, serializer: kotlinx.serialization.KSerializer<T>): T? = try {
        secrets.get(name)?.decodeToString()?.let { Json.decodeFromString(serializer, it) }
    } catch (tampered: SecretTamperedException) {
        secrets.remove(name)
        null
    } catch (unreadable: IOException) {
        null
    } catch (malformed: kotlinx.serialization.SerializationException) {
        null
    }

    companion object {
        private const val PROFILE_NAME = "fill.profile"
        private const val RECENT_NAME = "fill.recent"

        /** How many values each field keeps. */
        const val MAX_ENTRIES_PER_FIELD: Int = 12

        /** How many fields keep recent values. */
        const val MAX_FIELDS: Int = 200

        private val profileSerializer = MapSerializer(String.serializer(), String.serializer())
        private val recentSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    }
}
