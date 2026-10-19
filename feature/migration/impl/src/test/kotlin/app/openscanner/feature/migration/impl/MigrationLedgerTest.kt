// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MigrationLedgerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun files(count: Int): List<PlannedFile> =
        (1..count).map { PlannedFile("f$it.jpg", "loc:$it", 10L) }

    private fun item(
        id: String,
        kind: ItemKind = ItemKind.PICTURES,
        count: Int = 1,
        state: ItemState = ItemState.PENDING,
        documentIds: List<String> = emptyList(),
        filesDone: Int = 0,
        failed: List<String> = emptyList(),
    ) = MigrationItem(
        id = id,
        kind = kind,
        title = "Title $id",
        app = ScanApp.UNKNOWN.name,
        createdAtMillis = 1_000L,
        files = files(count),
        state = state,
        documentIds = documentIds,
        filesDone = filesDone,
        failed = failed,
    )

    private fun manifest(
        items: List<MigrationItem>,
        skipped: List<SkippedFile> = emptyList(),
        jobId: String = "job-1",
    ) = MigrationManifest(
        jobId = jobId,
        sourceName = "Source",
        startedAtMillis = 42L,
        keepInNewFolder = true,
        plan = MigrationPlan(app = ScanApp.UNKNOWN.name, items = items, skipped = skipped),
    )

    @Test
    fun remainingLeavesOutDoneItemsAndKeepsTheOrder() {
        val m = manifest(
            listOf(
                item("a", state = ItemState.DONE),
                item("b", state = ItemState.RUNNING),
                item("c"),
            ),
        )
        assertThat(MigrationLedger.remaining(m).map { it.id }).containsExactly("b", "c").inOrder()
        assertThat(MigrationLedger.isFinished(m)).isFalse()
    }

    @Test
    fun finishedOnlyWhenEveryItemIsDone() {
        val m = manifest(listOf(item("a", state = ItemState.DONE), item("b", state = ItemState.DONE)))
        assertThat(MigrationLedger.remaining(m)).isEmpty()
        assertThat(MigrationLedger.isFinished(m)).isTrue()
    }

    @Test
    fun filesDoneCountsWholeDoneItemsAndTheProgressOfTheOthers() {
        val m = manifest(
            listOf(
                item("a", kind = ItemKind.PDF, count = 1, state = ItemState.DONE, documentIds = listOf("d1")),
                item("b", count = 3, state = ItemState.DONE, documentIds = listOf("d2")),
                item("c", count = 40, state = ItemState.RUNNING, filesDone = 10, documentIds = listOf("d3")),
            ),
        )
        assertThat(MigrationLedger.filesDone(m)).isEqualTo(1 + 3 + 10)
        assertThat(MigrationLedger.filesTotal(m)).isEqualTo(1 + 3 + 40)
    }

    @Test
    fun replaceSwapsOnlyTheItemOfThatId() {
        val m = manifest(listOf(item("a"), item("b")))
        val updated = MigrationLedger.replace(m, item("b", state = ItemState.DONE, documentIds = listOf("x")))
        assertThat(updated.plan.items.map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(updated.plan.items[0].state).isEqualTo(ItemState.PENDING)
        assertThat(updated.plan.items[1].state).isEqualTo(ItemState.DONE)
        assertThat(updated.plan.items[1].documentIds).containsExactly("x")
    }

    @Test
    fun documentIdsAreDistinctAndInImportOrder() {
        val m = manifest(
            listOf(
                item("a", documentIds = listOf("d1")),
                item("b", documentIds = listOf("d2", "d1")),
                item("c"),
            ),
        )
        assertThat(MigrationLedger.documentIds(m)).containsExactly("d1", "d2").inOrder()
    }

    @Test
    fun skippedNamesListTheScannersSkipsThenTheItemsFailures() {
        val m = manifest(
            items = listOf(item("a", failed = listOf("broken.jpg"))),
            skipped = listOf(SkippedFile("notes.txt", "", SkipReason.UNSUPPORTED_FORMAT)),
        )
        assertThat(MigrationLedger.skippedNames(m)).containsExactly("notes.txt", "broken.jpg").inOrder()
    }

    @Test
    fun storeRoundTripsAManifest() {
        val store = MigrationStore(temp.newFolder("migration"))
        val m = manifest(
            items = listOf(item("a", documentIds = listOf("d1"), state = ItemState.DONE, count = 2)),
            skipped = listOf(SkippedFile("x.tif", "Old", SkipReason.UNSUPPORTED_FORMAT)),
        ).copy(folderId = "folder-1", folderAttempted = true)
        store.write(m)
        assertThat(store.read("job-1")).isEqualTo(m)
    }

    @Test
    fun aLaterWriteReplacesTheEarlierManifest() {
        val store = MigrationStore(temp.newFolder("migration"))
        store.write(manifest(listOf(item("a"))))
        store.write(manifest(listOf(item("a", state = ItemState.DONE))))
        assertThat(store.read("job-1")!!.plan.items.single().state).isEqualTo(ItemState.DONE)
        assertThat(File(store.jobDir("job-1"), "manifest.json.tmp").exists()).isFalse()
    }

    @Test
    fun missingOrBrokenManifestReadsAsNull() {
        val store = MigrationStore(temp.newFolder("migration"))
        assertThat(store.read("none")).isNull()
        File(store.jobDir("broken").apply { mkdirs() }, "manifest.json").writeText("{ not json")
        assertThat(store.read("broken")).isNull()
    }

    @Test
    fun sweepRemovesOnlyJobsThatNeverStarted() {
        val root = temp.newFolder("migration")
        val store = MigrationStore(root)
        store.write(manifest(listOf(item("a")), jobId = "started"))
        File(root, "orphan/source").apply { mkdirs() }
        File(root, "scanning").mkdirs()
        store.sweep(keep = "scanning")
        assertThat(File(root, "orphan").exists()).isFalse()
        assertThat(File(root, "started/manifest.json").isFile).isTrue()
        assertThat(File(root, "scanning").exists()).isTrue()
    }

    @Test
    fun deleteRemovesEverythingOfAJob() {
        val root = temp.newFolder("migration")
        val store = MigrationStore(root)
        store.write(manifest(listOf(item("a")), jobId = "job-9"))
        store.stagingDir("job-9").mkdirs()
        store.delete("job-9")
        assertThat(store.jobDir("job-9").exists()).isFalse()
    }
}
