// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

/**
 * The restore swap on a temporary directory (FR-SND-013): the staged library replaces the live one, the old one is kept until a
 * start confirms, an interrupted swap finishes, and a restored library that never starts is rolled back.
 */
class RestoreSwapTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var layout: RestoreLayout
    private lateinit var swap: RestoreSwap

    @Before
    fun setUp() {
        layout = RestoreLayout(
            database = File(temp.root, "databases/openscanner.db"),
            filesRoot = File(temp.root, "files"),
            restoreRoot = File(temp.root, "no_backup/restore"),
        )
        swap = RestoreSwap(layout)
        // The live library, mid-session: a database with its WAL and SHM, and its files.
        put(layout.database, "old db")
        put(File(layout.database.path + "-wal"), "old wal")
        put(File(layout.database.path + "-shm"), "old shm")
        put(File(layout.filesRoot, "docs/old/page.jpg"), "old page")
        // Not the library: left exactly where it is.
        put(File(layout.filesRoot, "models/pack.bin"), "pack")
        // The staged backup.
        put(layout.stagedDatabase, "new db")
        put(File(layout.stagedFiles, "docs/new/page.jpg"), "new page")
    }

    private fun put(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    private fun live(path: String): File = File(layout.filesRoot, path)

    @Test
    fun `nothing happens when no restore is waiting`() {
        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.NONE)
        assertThat(layout.database.readText()).isEqualTo("old db")
        assertThat(swap.lastOutcome()).isNull()
    }

    @Test
    fun `a staged library that was never confirmed is put aside at the next start`() {
        assertThat(layout.stagedDatabase.isFile).isTrue()
        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.NONE)
        assertThat(layout.staging.exists()).isFalse()
        assertThat(layout.database.readText()).isEqualTo("old db")
        assertThat(live("docs/old/page.jpg").readText()).isEqualTo("old page")
    }

    @Test
    fun `a confirmed restore replaces the database and the files, drops the old WAL, and keeps the old library aside`() {
        swap.markPending()
        assertThat(swap.isPending()).isTrue()

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.APPLIED)

        assertThat(layout.database.readText()).isEqualTo("new db")
        assertThat(File(layout.database.path + "-wal").exists()).isFalse()
        assertThat(File(layout.database.path + "-shm").exists()).isFalse()
        assertThat(live("docs/new/page.jpg").readText()).isEqualTo("new page")
        assertThat(live("docs/old").exists()).isFalse()
        assertThat(live("models/pack.bin").readText()).isEqualTo("pack")
        assertThat(layout.staging.exists()).isFalse()
        assertThat(File(layout.rollback, "db/openscanner.db").readText()).isEqualTo("old db")
        assertThat(File(layout.rollback, "db/openscanner.db-wal").readText()).isEqualTo("old wal")
        assertThat(File(layout.rollback, "files/docs/old/page.jpg").readText()).isEqualTo("old page")
        assertThat(swap.lastOutcome()?.first).isEqualTo(RestoreOutcome.APPLIED)
    }

    @Test
    fun `a start that confirms clears the rollback, and later starts do nothing`() {
        swap.markPending()
        swap.applyIfAny()

        swap.clearRollback()

        assertThat(layout.rollback.exists()).isFalse()
        assertThat(layout.state.exists()).isFalse()
        repeat(3) { assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.NONE) }
        assertThat(layout.database.readText()).isEqualTo("new db")
    }

    @Test
    fun `a swap that finished stays applied when its outcome note cannot be written`() {
        swap.markPending()
        // The outcome file cannot be replaced: a non-empty directory sits where it goes.
        File(layout.outcome, "blocker.txt").apply { parentFile?.mkdirs() }.writeText("x")

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.APPLIED)

        assertThat(layout.database.readText()).isEqualTo("new db")
        assertThat(live("docs/new/page.jpg").readText()).isEqualTo("new page")
        assertThat(File(layout.rollback, "db/openscanner.db").readText()).isEqualTo("old db")
    }

    @Test
    fun `clearing the rollback moves it aside whole, so no half of the old library is left in place`() {
        swap.markPending()
        swap.applyIfAny()

        swap.clearRollback()

        assertThat(layout.rollback.exists()).isFalse()
        assertThat(layout.trash.listFiles().orEmpty().map { it.name }.any { it.startsWith("rollback-") }).isTrue()
    }

    @Test
    fun `a restored library that never confirms is rolled back after the allowed starts`() {
        swap.markPending()
        swap.applyIfAny()

        // The restored library gets MAX_UNCONFIRMED_STARTS starts to confirm; the start after those puts the old one back.
        repeat(RestoreSwap.MAX_UNCONFIRMED_STARTS) { assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.NONE) }
        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.ROLLED_BACK)

        assertThat(layout.database.readText()).isEqualTo("old db")
        assertThat(File(layout.database.path + "-wal").readText()).isEqualTo("old wal")
        assertThat(live("docs/old/page.jpg").readText()).isEqualTo("old page")
        assertThat(live("docs/new").exists()).isFalse()
        assertThat(layout.rollback.exists()).isFalse()
        assertThat(swap.lastOutcome()?.first).isEqualTo(RestoreOutcome.ROLLED_BACK)
        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.NONE)
    }

    @Test
    fun `a format 2 restore brings only the settings a backup may carry, and the opened pictures wait to be sealed`() {
        put(File(layout.settings, "appearance.json"), "old look")
        put(File(layout.settings, "security.json"), "old lock")
        put(File(layout.stagedSettings, "appearance.json"), "new look")
        put(File(layout.stagedSettings, "naming.json"), "new naming")
        // A crafted backup cannot bring the lock's settings: the swap moves only the allowed names (R12b-010).
        put(File(layout.stagedSettings, "security.json"), "lock off")
        put(File(layout.stagedSealed, "signatures/s1.png"), "picture")
        swap.markPending()

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.APPLIED)

        assertThat(File(layout.settings, "appearance.json").readText()).isEqualTo("new look")
        assertThat(File(layout.settings, "naming.json").readText()).isEqualTo("new naming")
        assertThat(File(layout.settings, "security.json").readText()).isEqualTo("old lock")
        assertThat(File(layout.sealing, "signatures/s1.png").readText()).isEqualTo("picture")
        assertThat(layout.staging.exists()).isFalse()
    }

    @Test
    fun `a rolled back restore puts the replaced settings back and removes the ones this phone did not have`() {
        put(File(layout.settings, "appearance.json"), "old look")
        put(File(layout.stagedSettings, "appearance.json"), "new look")
        put(File(layout.stagedSettings, "naming.json"), "new naming")
        swap.markPending()
        swap.applyIfAny()
        repeat(RestoreSwap.MAX_UNCONFIRMED_STARTS) { swap.applyIfAny() }

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.ROLLED_BACK)

        assertThat(File(layout.settings, "appearance.json").readText()).isEqualTo("old look")
        assertThat(File(layout.settings, "naming.json").exists()).isFalse()
    }

    @Test
    fun `opened pictures of a restore that was rolled back are deleted, not sealed`() {
        put(File(layout.sealing, "signatures/s1.png"), "picture")
        val content = RecordingContent()

        RestoredSecrets.finish(layout, RestoreOutcome.ROLLED_BACK, content)

        assertThat(layout.sealing.exists()).isFalse()
        assertThat(content.put).isEmpty()
    }

    /** Records what would be sealed; nothing here needs a Keystore. */
    private class RecordingContent : SealedContent {
        val put = mutableListOf<String>()
        override fun openBarcode(stored: String, id: String): String = stored
        override suspend fun signaturePicture(assetId: String): ByteArray? = null
        override fun isBarcodeSealed(stored: String, id: String): Boolean = true
        override fun sealBarcode(plain: String, id: String): String = plain
        override fun putSignature(assetId: String, png: ByteArray) {
            put += assetId
        }
    }

    @Test
    fun `a swap interrupted after the old library moved aside finishes at the next start`() {
        swap.markPending()
        // What a crash part way leaves: the old library already in the rollback, the journal at the second step.
        layout.databaseFiles().forEach { file ->
            if (file.exists()) {
                File(layout.rollback, "db").mkdirs()
                assertThat(file.renameTo(File(File(layout.rollback, "db"), file.name))).isTrue()
            }
        }
        File(layout.rollback, "files").mkdirs()
        assertThat(live("docs").renameTo(File(layout.rollback, "files/docs"))).isTrue()
        writeState("MOVING_NEW")

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.APPLIED)

        assertThat(layout.database.readText()).isEqualTo("new db")
        assertThat(live("docs/new/page.jpg").readText()).isEqualTo("new page")
        assertThat(File(layout.rollback, "files/docs/old/page.jpg").readText()).isEqualTo("old page")
    }

    @Test
    fun `a swap interrupted before anything moved runs from its first step`() {
        swap.markPending()
        writeState("MOVING_OLD")

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.APPLIED)

        assertThat(layout.database.readText()).isEqualTo("new db")
        assertThat(File(layout.rollback, "db/openscanner.db").readText()).isEqualTo("old db")
    }

    @Test
    fun `a pending restore whose staged database is gone fails and leaves the library alone`() {
        swap.markPending()
        layout.stagedDatabase.delete()

        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.FAILED)

        assertThat(layout.database.readText()).isEqualTo("old db")
        assertThat(live("docs/old/page.jpg").readText()).isEqualTo("old page")
        assertThat(layout.state.exists()).isFalse()
        assertThat(swap.lastOutcome()?.first).isEqualTo(RestoreOutcome.FAILED)
    }

    @Test
    fun `a staged restore the person did not confirm is discarded`() {
        swap.discardStaging()
        assertThat(layout.staging.exists()).isFalse()
        assertThat(swap.applyIfAny()).isEqualTo(RestoreOutcome.NONE)
        assertThat(layout.database.readText()).isEqualTo("old db")
    }

    @Test
    fun `clearing the rollback before any swap does nothing`() {
        swap.clearRollback()
        assertThat(layout.database.readText()).isEqualTo("old db")
        assertThat(layout.staging.exists()).isTrue()
    }

    private fun writeState(phase: String) {
        val properties = Properties()
        properties.setProperty("phase", phase)
        properties.setProperty("attempts", "0")
        layout.state.outputStream().use { properties.store(it, null) }
    }
}
