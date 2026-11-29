// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences

/**
 * A place a secret may have been kept in plain text before [SecretStore] existed.
 *
 * Reading returns the values; [clear] removes them from the plain store once they are safely sealed.
 */
interface LegacySecretSource {
    /** The plain values, by the name they will have in the [SecretStore]. Empty when there is nothing to move. */
    fun read(): Map<String, ByteArray>

    /** Removes the plain values. Called only after every value has been written to the [SecretStore]. */
    fun clear()
}

/** A SharedPreferences file that holds some secrets as plain strings, under the keys named here. */
class SharedPreferencesSecretSource(
    private val preferences: SharedPreferences,
    private val keys: Set<String>,
) : LegacySecretSource {
    override fun read(): Map<String, ByteArray> = keys.mapNotNull { key ->
        preferences.getString(key, null)?.let { key to it.encodeToByteArray() }
    }.toMap()

    // The Boolean from commit() is checked below, and the KTX edit(commit = true) form does not return it, so the editor stays.
    @SuppressLint("UseKtx")
    override fun clear() {
        val editor = preferences.edit()
        keys.forEach { key -> editor.remove(key) }
        // `commit`, not `apply`: the plain copy must be gone from the disk before the migration records that it has finished.
        check(editor.commit()) { "The plain-text secrets could not be removed" }
    }

    companion object {
        /** The source for a named SharedPreferences file; the file is created on first read if it does not exist. */
        fun of(context: Context, file: String, keys: Set<String>): SharedPreferencesSecretSource =
            SharedPreferencesSecretSource(context.getSharedPreferences(file, Context.MODE_PRIVATE), keys)
    }
}

/**
 * Moves plain-text secrets into the [SecretStore] once, then removes the plain copies (FR-SEC-005).
 *
 * A marker entry records that the migration has run, so it does not run again. It runs at launch, before anything reads
 * a secret. Each value is written to the store before its plain copy is removed, so an interrupted run leaves the value
 * in at least one place, and the next run finishes the job. A value that is already in the store is not overwritten: the
 * sealed copy is the newer one.
 *
 * The app's list of legacy sources is in [LegacySecretSources]. The audit that set it (2026-10-17) found no plain-text
 * secret in any store, so the list is empty and the run only writes the marker. The machinery is kept, and tested, for
 * the first feature that starts with one.
 */
class PlaintextMigration(
    private val store: SecretStore,
    private val sources: List<LegacySecretSource>,
) {
    /** Runs the migration if it has not run before. Returns how many values were moved. */
    suspend fun runOnce(): Int {
        if (store.contains(MARKER)) return 0
        var moved = 0
        for (source in sources) {
            val values = source.read()
            for ((name, value) in values) {
                if (!store.contains(name)) {
                    store.put(name, value)
                    moved++
                }
            }
            // Only after every value is sealed: clearing first would lose the secret if the process died between the two.
            if (values.isNotEmpty()) source.clear()
        }
        store.put(MARKER, MARKER_VALUE)
        return moved
    }

    companion object {
        /** The entry that records the migration has run. */
        const val MARKER = "migration.plaintext.v1"

        private val MARKER_VALUE = "done".encodeToByteArray()
    }
}

/** The plain-text stores this app has ever written secrets to. Add an entry the release a feature first needs one. */
object LegacySecretSources {
    /** Empty: see [PlaintextMigration] for what the 2026-10-17 audit found. */
    val all: List<LegacySecretSource> = emptyList()
}
