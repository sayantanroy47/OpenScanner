// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.PaperPreset
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The person's own presets sit beside the built-in ones (M1 1.11-09, FR-PDF-006). */
class PresetRepositoryTest {
    private val store = FakeDocumentStore()
    private var ids = 0
    private val presets =
        PresetRepository(store.exportPresets, TestDispatchers(eager = true), { 100L }, { "u${ids++}" })

    @Test
    fun the_built_in_presets_are_always_there_and_first() = runTest {
        val all = presets.observe().first()

        assertThat(all.map { it.id }).containsAtLeast("smallest", "email_5mb", "print_quality")
        assertThat(all.all { it.isBuiltIn }).isTrue()
    }

    @Test
    fun a_saved_preset_keeps_everything_but_the_pages_and_the_name_of_the_file() = runTest {
        val spec = ExportSpec(
            format = ExportFormat.PDF,
            pageRange = PageRange.Span(2, 3),
            filename = "tax-2026",
            quality = 70,
            pageSize = PaperPreset.A4,
            maxBytes = 2_000_000L,
            includeTextLayer = false,
            maxLongEdgePx = 1800,
            oneBit = true,
        )

        val saved = presets.save("Tax portal", spec)
        val loaded = presets.observe().first().single { !it.isBuiltIn }

        assertThat(loaded.id).isEqualTo(saved.id)
        assertThat(loaded.displayName).isEqualTo("Tax portal")
        assertThat(loaded.spec).isEqualTo(spec.copy(pageRange = PageRange.All, filename = null))
        assertThat(loaded.specFor().maxBytes).isEqualTo(2_000_000L)
    }

    @Test
    fun saving_under_a_name_that_is_already_theirs_replaces_it() = runTest {
        val first = presets.save("Portal", ExportSpec(ExportFormat.PDF, quality = 60))
        val second = presets.save(
            "Portal",
            ExportSpec(ExportFormat.PDF, quality = 80),
            existing = presets.observe().first(),
        )

        assertThat(second.id).isEqualTo(first.id)
        val mine = presets.observe().first().filterNot { it.isBuiltIn }
        assertThat(mine).hasSize(1)
        assertThat(mine.single().spec.quality).isEqualTo(80)
    }

    @Test
    fun saving_under_a_taken_name_replaces_it_even_when_the_caller_passes_no_list() = runTest {
        // The unique index on the name would refuse a second row: the replacement is found in the table, not only in the list given.
        val first = presets.save("Portal", ExportSpec(ExportFormat.PDF, quality = 60))
        val second = presets.save("Portal", ExportSpec(ExportFormat.PDF, quality = 80))

        assertThat(second.id).isEqualTo(first.id)
        val mine = presets.observe().first().filterNot { it.isBuiltIn }
        assertThat(mine).hasSize(1)
        assertThat(mine.single().spec.quality).isEqualTo(80)
    }

    @Test
    fun deleting_removes_theirs() = runTest {
        val saved = presets.save("Temporary", ExportSpec(ExportFormat.ZIP))

        presets.delete(saved.id)

        assertThat(presets.observe().first().none { it.id == saved.id }).isTrue()
    }

    @Test
    fun a_stored_row_a_later_release_wrote_still_loads_and_a_broken_one_is_skipped() = runTest {
        store.exportPresets.upsert(
            app.openscanner.core.database.ExportPresetEntity(
                "future", "From the future", "pdf", null,
                """{"format":"pdf","quality":75,"pageSize":"a4","somethingNew":true}""", false, 1L,
            ),
        )
        store.exportPresets.upsert(
            app.openscanner.core.database.ExportPresetEntity("broken", "Broken", "pdf", null, "not json", false, 1L),
        )

        val mine = presets.observe().first().filterNot { it.isBuiltIn }

        assertThat(mine.map { it.id }).containsExactly("future")
        assertThat(mine.single().spec.quality).isEqualTo(75)
    }

    @Test(expected = IllegalArgumentException::class)
    fun a_preset_needs_a_name() = runTest {
        presets.save("   ", ExportSpec(ExportFormat.PDF))
    }
}
