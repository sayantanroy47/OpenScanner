// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import com.google.crypto.tink.Aead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.util.Base64

/**
 * Every secret the app holds, encrypted at rest (FR-SEC-005, ADR-0007).
 *
 * One file of named entries. Each value is sealed with Tink's AES-256-GCM [Aead] and the entry's **name is the
 * associated data**, so a ciphertext only opens under the name it was written with: copying one entry's bytes over
 * another's, or editing either, fails authentication. That is the tamper check the requirement asks for, and it is
 * the same check for every secret (the PIN record, and whatever a later phase stores here).
 *
 * The [Aead] is the caller's choice. The app passes the Keystore-wrapped one from [KeystoreSecretAead]; host tests pass a
 * Tink key generated in memory. Nothing in this class knows which, which is what lets the same code be tested on the JVM.
 *
 * Writes are atomic: the new file is written beside the old one and renamed over it, so a crash mid-write leaves the
 * previous contents, never a half-written file. Calls are serialised, and do their file work on [Dispatchers.IO].
 *
 * @param file the store's file. The app puts it in `noBackupFilesDir`, so it is excluded from cloud backup and device transfer.
 */
class SecretStore(
    private val aead: Aead,
    private val file: File,
) {
    private val lock = Mutex()

    /** Seals [value] under [name], replacing any earlier value. */
    suspend fun put(name: String, value: ByteArray) = withContext(Dispatchers.IO) {
        lock.withLock {
            val entries = read().toMutableMap()
            entries[name] = encode(aead.encrypt(value, aadFor(name)))
            write(entries)
        }
    }

    /**
     * The value stored under [name], or null when there is none.
     *
     * @throws SecretTamperedException when the stored bytes do not authenticate under [name]: the file was edited, or
     *   an entry was moved from another name.
     */
    suspend fun get(name: String): ByteArray? = withContext(Dispatchers.IO) {
        lock.withLock {
            val sealed = read()[name] ?: return@withLock null
            try {
                aead.decrypt(decode(sealed), aadFor(name))
            } catch (failure: GeneralSecurityException) {
                throw SecretTamperedException(name, failure)
            } catch (failure: IllegalArgumentException) {
                // An entry that is valid JSON but not base64 is damaged in the same way, and must not escape as a crash.
                throw SecretTamperedException(name, failure)
            }
        }
    }

    /** True when an entry exists under [name]. Does not decrypt it. */
    suspend fun contains(name: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock { read().containsKey(name) }
    }

    /**
     * True when [name] may have an entry: it has one, or the file cannot be parsed but its text still names it, or the file
     * cannot be read at all. For a caller that must fail closed, such as the app lock, where a damaged store must not read
     * as "no PIN" and open the app.
     */
    suspend fun mayContain(name: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                read().containsKey(name)
            } catch (unreadable: IOException) {
                runCatching { file.readText(Charsets.UTF_8).contains("\"$name\"") }.getOrDefault(true)
            }
        }
    }

    /** Removes the entry under [name]; removing one that is absent does nothing. */
    suspend fun remove(name: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val entries = read().toMutableMap()
            if (entries.remove(name) != null) write(entries)
        }
    }

    /** The names of the entries, never their values. */
    suspend fun names(): Set<String> = withContext(Dispatchers.IO) {
        lock.withLock { read().keys.toSet() }
    }

    private fun read(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        val text = file.readText(Charsets.UTF_8)
        if (text.isBlank()) return emptyMap()
        return try {
            Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), text)
        } catch (failure: kotlinx.serialization.SerializationException) {
            throw IOException("The secret store file is not readable", failure)
        }
    }

    private fun write(entries: Map<String, String>) {
        file.parentFile?.mkdirs()
        val staging = File(file.parentFile, "${file.name}.tmp")
        val text = Json.encodeToString(MapSerializer(String.serializer(), String.serializer()), entries)
        // Synced before the rename: without it a power cut can leave the renamed file empty, which reads as a store with no
        // entries, and the PIN record with it would be gone for good.
        FileOutputStream(staging).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        // A rename within one directory is atomic on Android (rename(2)); REPLACE_EXISTING is what lets it land on the old file.
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        fun aadFor(name: String): ByteArray = name.encodeToByteArray()
        fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
        fun decode(text: String): ByteArray = Base64.getDecoder().decode(text)
    }
}

/**
 * A stored secret did not authenticate: it was changed on disk, or moved from another entry.
 *
 * The caller must treat the secret as gone. It must not fall back to a default that weakens a control.
 */
class SecretTamperedException(
    val name: String,
    cause: Throwable,
) : GeneralSecurityException("The secret '$name' did not authenticate", cause)
