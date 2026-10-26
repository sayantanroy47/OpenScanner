// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/**
 * Installing a pack from files the person brought, with no network (M1 1.9-06).
 *
 * A phone in airplane mode, a locked-down network, a person who would rather download on a computer: all of them can
 * put a pack's files in a folder (or a ZIP) and point the app at it. The app does not trust the names of the files or the
 * folder they came in - **a file counts only if its SHA-256 is one the catalogue lists** - and a pack is installed only
 * when *every* file of it was found, so two files from different packs, or a model with the wrong dictionary, install
 * nothing.
 *
 * The files arrive as `(name, open)` pairs rather than paths because they come from the Storage Access Framework or out of
 * an archive, neither of which is a file on disk. Each is opened twice: once to hash it, and, if it belongs to a pack, once
 * to copy it into staging. Nothing is copied that is not wanted.
 */
class PackSideloader(
    private val installer: PackInstaller,
    private val store: PackStore,
    private val dispatchers: AppDispatchers,
) {
    /** One offered file. */
    class Offered(val name: String, val open: () -> InputStream)

    /** What came of it: the packs installed, and how many offered files matched nothing in the catalogue. */
    data class Outcome(val installed: List<String>, val unrecognised: Int, val incomplete: List<String>)

    suspend fun install(catalogue: List<LanguagePack>, offered: List<Offered>): Outcome = withContext(dispatchers.io) {
        val wanted = catalogue.filter { !it.bundled }.flatMap { pack -> pack.files.map { it.sha256 to (pack to it) } }
            .groupBy({ it.first }, { it.second })

        // Hash every offered file once, remembering the first that matches each wanted hash.
        val found = HashMap<String, Offered>()
        var unrecognised = 0
        for (file in offered) {
            val hash = runCatching { file.open().use { sha256(it) } }.getOrNull()
            if (hash != null && hash in wanted) found.putIfAbsent(hash, file) else unrecognised++
        }

        val installed = ArrayList<String>()
        val incomplete = ArrayList<String>()
        for (pack in catalogue.filter { !it.bundled }) {
            val present = pack.files.count { it.sha256 in found }
            if (present == 0) continue
            if (present < pack.files.size) {
                incomplete += pack.id
                continue
            }
            val staging = store.staging(pack.id)
            staging.deleteRecursively()
            staging.mkdirs()
            val verified = LinkedHashMap<String, PackStore.PackManifest.Entry>()
            val copied = runCatching {
                for (file in pack.files) {
                    val target = File(staging, file.name)
                    found.getValue(file.sha256).open().use { input -> target.outputStream().use { input.copyTo(it) } }
                    if (target.length() != file.bytes ||
                        PackStore.sha256(target) != file.sha256
                    )
                        error("changed while copying")
                    verified[file.name] = PackStore.PackManifest.Entry(file.bytes, file.sha256)
                }
            }.isSuccess
            // The finish writes the dictionary and the manifest and moves the pack into place, so a full disk can fail it.
            // That is reported as an incomplete pack, the same as a copy that failed, rather than crashing the sideload.
            val finished = copied && runCatching {
                installer.finish(pack, staging, verified) is PackDownloadResult.Installed
            }.getOrDefault(false)
            if (finished) {
                installed += pack.id
            } else {
                staging.deleteRecursively()
                incomplete += pack.id
            }
        }
        Outcome(installed, unrecognised, incomplete)
    }

    private fun sha256(input: InputStream): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BLOCK)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val BLOCK = 64 * 1024
    }
}
