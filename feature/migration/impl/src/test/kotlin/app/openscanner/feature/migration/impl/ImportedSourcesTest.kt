// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The record of source files already imported, and the plan that leaves them out (R12b-013, R12c-005). */
class ImportedSourcesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun file(name: String, fingerprint: String?) = PlannedFile(name, "loc:$name", 10L, fingerprint)

    private fun item(id: String, kind: ItemKind, vararg files: PlannedFile) =
        MigrationItem(id = id, kind = kind, title = id, app = ScanApp.UNKNOWN.name, createdAtMillis = 0L, files = files.toList())

    private val plan = MigrationPlan(
        app = ScanApp.UNKNOWN.name,
        items = listOf(
            item("pdf", ItemKind.PDF, file("a.pdf", "fa")),
            item("scan", ItemKind.PICTURES, file("1.jpg", "f1"), file("2.jpg", "f2"), file("3.jpg", "f3")),
            item("old", ItemKind.PICTURES, file("x.jpg", null)),
        ),
        skipped = emptyList(),
    )

    @Test
    fun `fingerprints are kept across instances and each is recorded once`() {
        val first = ImportedSources(temp.root)
        first.record(listOf("fa", "f1"))
        first.record(listOf("f1", "f2"))

        val again = ImportedSources(temp.root)
        assertThat(again.all()).containsExactly("fa", "f1", "f2")
        assertThat(temp.root.resolve("fingerprints.txt").readLines().filter { it.isNotBlank() }).hasSize(3)
    }

    @Test
    fun `nothing is recorded yet on a new phone`() {
        assertThat(ImportedSources(temp.root.resolve("absent")).all()).isEmpty()
    }

    @Test
    fun `a second import of the same source leaves out what came in, and keeps a scan's new pages`() {
        val fresh = plan.withoutImported(setOf("fa", "f1", "f2"))

        assertThat(fresh.alreadyImported).isEqualTo(3)
        assertThat(fresh.plan.items.map { it.id }).containsExactly("scan", "old").inOrder()
        assertThat(fresh.plan.items.first().files.map { it.name }).containsExactly("3.jpg")
        assertThat(fresh.plan.summary(fresh.alreadyImported).alreadyImported).isEqualTo(3)
    }

    @Test
    fun `nothing known leaves the plan as it is`() {
        val fresh = plan.withoutImported(emptySet())
        assertThat(fresh.alreadyImported).isEqualTo(0)
        assertThat(fresh.plan).isEqualTo(plan)
    }

    @Test
    fun `import these again puts every file back`() {
        val fresh = plan.withoutImported(setOf("fa", "f1", "f2", "f3"))
        val job = ScanJob("job", "Scans", fresh.plan, alreadyImported = fresh.alreadyImported, everything = plan)

        val again = job.includingImported()

        assertThat(again.plan).isEqualTo(plan)
        assertThat(again.alreadyImported).isEqualTo(0)
        assertThat(again.everything).isNull()
    }

    @Test
    fun `only files that made a document are recorded, never a failed one`() {
        val scan = plan.items[1].copy(failed = listOf("2.jpg"))
        assertThat(MigrationImporter.importedFingerprints(scan, listOf(DocumentId("d1")))).containsExactly("f1", "f3")
        assertThat(MigrationImporter.importedFingerprints(scan, emptyList())).isEmpty()
    }

    @Test
    fun `the same file gives the same fingerprint, and a changed one does not`() {
        val one = ImportedSources.ofZipEntry("Scans/a.jpg", 100L, 5L)
        assertThat(ImportedSources.ofZipEntry("Scans/a.jpg", 100L, 5L)).isEqualTo(one)
        assertThat(ImportedSources.ofZipEntry("Scans/a.jpg", 101L, 5L)).isNotEqualTo(one)
        assertThat(ImportedSources.ofDocument("auth", "primary:Scans/a.jpg", 100L, 5L)).isNotEqualTo(one)
    }
}
