// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/** The rules the pack folder keeps: an interrupted replacement is put back, and removing a pack frees everything it left (FR-OCR-005). */
class PackStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val model = ByteArray(3_000) { (it % 53).toByte() }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val pack = LanguagePack(
        id = "tiny",
        script = Script.LATIN,
        languageTags = listOf("xx"),
        files = listOf(PackFile(PackCatalogue.MODEL_FILE, urls = emptyList(), sha256 = sha(model), bytes = model.size.toLong())),
    )

    /** Installs [pack] the way the installer does: files in staging, then a commit that renames them into place. */
    private fun install(store: PackStore) {
        val staging = store.staging(pack.id)
        staging.mkdirs()
        File(staging, PackCatalogue.MODEL_FILE).writeBytes(model)
        val entries = mapOf(PackCatalogue.MODEL_FILE to PackStore.PackManifest.Entry(model.size.toLong(), sha(model)))
        assertTrue(store.commit(pack, entries))
    }

    @Test
    fun `a pack whose replacement was interrupted is put back when it is next read`() {
        val root = folder.newFolder("models")
        val store = PackStore(root)
        install(store)
        // A commit killed after the old pack moved aside and before the new one was renamed in.
        assertTrue(File(root, "tiny").renameTo(File(root, "tiny.replaced")))

        assertTrue(store.isInstalled(pack))
        assertTrue(store.installedIds(listOf(pack)).contains("tiny"))
        assertFalse(File(root, "tiny.replaced").exists())
    }

    @Test
    fun `removing a pack also removes the copy an interrupted commit left beside it`() {
        val root = folder.newFolder("models")
        val store = PackStore(root)
        install(store)
        assertTrue(File(root, "tiny").renameTo(File(root, "tiny.replaced")))

        assertTrue(store.remove("tiny"))

        assertFalse(File(root, "tiny").exists())
        assertFalse(File(root, "tiny.replaced").exists())
    }

    @Test
    fun `room is measured where the folder would be made when it does not exist yet`() {
        val store = PackStore(File(folder.root, "not/yet/made"))

        assertTrue(store.hasRoomFor(1L))
        assertFalse(store.hasRoomFor(Long.MAX_VALUE / 2))
    }
}
