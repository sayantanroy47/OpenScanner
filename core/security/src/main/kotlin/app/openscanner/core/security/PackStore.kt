// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Where installed packs live on disk, and the one rule about them: **a pack is installed only when a manifest says it
 * is and every file the manifest lists is there at the size it lists** (M1 1.9-05).
 *
 * A pack is built in a staging directory beside the packs and moved into place by a rename, so a killed process leaves
 * either the old pack or the new one, never half of one. The manifest is written last, so a directory with files and no
 * manifest is an interrupted install and counts as nothing. Reading the manifest is how the app tells what is installed
 * without hashing eight megabytes at every start; the hash is checked once, when the file arrives.
 */
class PackStore(private val root: File) {
    /** The directory an installed pack lives in. */
    fun directory(packId: String): File = File(root, packId)

    /** Where a pack is assembled before it is moved into place; also where `.part` files wait for a resume. */
    fun staging(packId: String): File = File(File(root, STAGING), packId)

    /** Where the old copy of a pack waits while a new one is renamed into place (see [commit]). */
    private fun replacedDirectory(packId: String): File = File(root, "$packId$ASIDE_SUFFIX")

    /**
     * An interrupted [commit] left the old pack beside its place. It is put back before anything else reads or replaces the pack, so a
     * killed process cannot make an installed pack look uninstalled.
     */
    private fun restoreReplaced(packId: String) {
        val target = directory(packId)
        val aside = replacedDirectory(packId)
        if (!target.exists() && aside.exists()) aside.renameTo(target)
    }

    /**
     * True when [bytes] more would fit on the device's storage, with [SPACE_MARGIN_BYTES] to spare for the manifest and the dictionary.
     * A folder that does not exist yet is measured where it would be made.
     */
    fun hasRoomFor(bytes: Long): Boolean {
        val existing = generateSequence(root.absoluteFile) { it.parentFile }.firstOrNull { it.exists() } ?: return false
        return existing.usableSpace >= bytes + SPACE_MARGIN_BYTES
    }

    /** The ids of the catalogue's downloadable packs that are completely installed. */
    fun installedIds(catalogue: List<LanguagePack>): Set<String> =
        catalogue.filter { !it.bundled && isInstalled(it) }.map { it.id }.toSet()

    /** True when [pack]'s manifest is there, current, and every file it lists is present at its recorded size. */
    fun isInstalled(pack: LanguagePack): Boolean {
        restoreReplaced(pack.id)
        val manifest = manifest(pack.id) ?: return false
        if (manifest.version != pack.version || manifest.id != pack.id) return false
        return manifest.files.isNotEmpty() && manifest.files.all { (name, entry) ->
            File(directory(pack.id), name).let { it.isFile && it.length() == entry.bytes }
        }
    }

    /** The files of an installed pack. */
    fun modelFile(packId: String): File = File(directory(packId), PackCatalogue.MODEL_FILE)

    fun dictionaryFile(packId: String): File = File(directory(packId), PackCatalogue.DICTIONARY_FILE)

    /** The model's hash as recorded when it was verified, which is what the recogniser checks again when loading it. */
    fun modelSha256(packId: String): String? = manifest(packId)?.files?.get(PackCatalogue.MODEL_FILE)?.sha256

    /**
     * The installed pack's manifest, or null when it has none or it does not parse. The recognisers ask for every installed
     * pack's manifest each time they list their models, so a parsed manifest is kept while its file's time and length stay
     * as they were.
     */
    fun manifest(packId: String): PackManifest? {
        val file = File(directory(packId), MANIFEST)
        if (!file.isFile) return null
        val stamp = file.lastModified() to file.length()
        synchronized(parsed) { parsed[packId] }?.takeIf { it.first == stamp }?.let { return it.second }
        val manifest = runCatching { JSON.decodeFromString<PackManifest>(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (manifest != null) synchronized(parsed) { parsed[packId] = stamp to manifest }
        return manifest
    }

    /** The manifests parsed so far, by pack id, each with the time and length of the file it was parsed from. */
    private val parsed = HashMap<String, Pair<Pair<Long, Long>, PackManifest>>()

    /**
     * Moves a finished staging directory into place.
     *
     * The manifest is written into the staging directory first, the old pack is removed, and then the rename makes the
     * new one appear in one step.
     */
    fun commit(pack: LanguagePack, files: Map<String, PackManifest.Entry>): Boolean {
        val staging = staging(pack.id)
        File(staging, MANIFEST).writeText(
            JSON.encodeToString(PackManifest.serializer(), PackManifest(pack.id, pack.version, files)),
            Charsets.UTF_8,
        )
        val target = directory(pack.id)
        synchronized(parsed) { parsed.remove(pack.id) }
        target.parentFile?.mkdirs()
        // The old pack is moved aside, not deleted, before the new one is renamed into place: a process killed between a delete and
        // the rename would otherwise leave no pack at all, where the contract is that it leaves the old one or the new one.
        val aside = replacedDirectory(pack.id)
        // An earlier commit that died after moving the old pack aside: that pack is put back before anything else is done with it.
        restoreReplaced(pack.id)
        aside.deleteRecursively()
        if (target.exists() && !target.renameTo(aside)) return false
        val installed = staging.renameTo(target)
        if (installed) {
            aside.deleteRecursively()
        } else if (aside.exists()) {
            aside.renameTo(target)
        }
        return installed
    }

    /** Removes a pack and anything half-built for it. */
    fun remove(packId: String): Boolean {
        staging(packId).deleteRecursively()
        // A copy an interrupted commit left beside the pack is part of it, so removing the pack frees that space too.
        replacedDirectory(packId).deleteRecursively()
        synchronized(parsed) { parsed.remove(packId) }
        return directory(packId).deleteRecursively() || !directory(packId).exists()
    }

    /** The recorded facts about an installed pack. */
    @Serializable
    data class PackManifest(
        val id: String,
        val version: Int,
        val files: Map<String, Entry>,
    ) {
        @Serializable
        data class Entry(val bytes: Long, val sha256: String)
    }

    companion object {
        const val MANIFEST = "pack.json"
        private const val STAGING = ".staging"
        private const val ASIDE_SUFFIX = ".replaced"
        private const val SPACE_MARGIN_BYTES = 16L * 1024 * 1024
        private val JSON = Json { ignoreUnknownKeys = true }

        /** Lower-case hex SHA-256 of a file, read in blocks. */
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BLOCK)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private const val BLOCK = 64 * 1024
    }
}
