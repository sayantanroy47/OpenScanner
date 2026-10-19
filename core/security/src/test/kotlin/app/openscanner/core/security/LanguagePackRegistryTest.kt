// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The catalogue's states and the language lookup (FR-OCR-005, FR-OCR-002).
 *
 * The registry holds no I/O, which is what makes "which languages can this device read" answerable without touching a
 * disk - the language picker asks it on every recomposition.
 */
class LanguagePackRegistryTest {
    private val catalogue = PackCatalogue.default()

    private fun registry(
        installed: Set<String> = emptySet(),
        supported: Set<String> = emptySet(),
        inProgress: Map<String, Float> = emptyMap(),
        failed: Set<String> = emptySet(),
    ) = LanguagePackRegistry(catalogue, installed, supported, inProgress, failed)

    @Test
    fun latin_is_installed_because_it_ships_with_the_app() {
        assertThat(registry().stateOf("latin")).isEqualTo(PackState.INSTALLED)
        assertThat(registry().usable().map { it.id }).containsExactly("latin")
    }

    @Test
    fun a_downloadable_pack_starts_available_and_is_installed_once_on_the_device() {
        assertThat(registry().stateOf("cyrillic")).isEqualTo(PackState.AVAILABLE)
        assertThat(registry(installed = setOf("cyrillic")).stateOf("cyrillic")).isEqualTo(PackState.INSTALLED)
    }

    @Test
    fun a_pack_the_recogniser_cannot_run_is_unsupported_rather_than_installed() {
        val registry = registry(installed = setOf("cyrillic"), supported = setOf("latin"))

        assertThat(registry.stateOf("cyrillic")).isEqualTo(PackState.UNSUPPORTED)
        assertThat(registry.usable().map { it.id }).containsExactly("latin")
    }

    @Test
    fun a_downloading_pack_reports_its_progress_and_a_failed_one_offers_a_retry() {
        val registry = registry(inProgress = mapOf("greek" to 0.4f), failed = setOf("thai"))

        val status = registry.statuses().first { it.pack.id == "greek" }
        assertThat(status.state).isEqualTo(PackState.DOWNLOADING)
        assertThat(status.progress).isEqualTo(0.4f)
        assertThat(registry.stateOf("thai")).isEqualTo(PackState.FAILED)
    }

    @Test
    fun the_installed_size_counts_downloaded_packs_and_not_the_bundled_one() {
        val registry = registry(installed = setOf("greek", "korean"))

        val greek = catalogue.first { it.id == "greek" }.downloadBytes
        val korean = catalogue.first { it.id == "korean" }.downloadBytes
        assertThat(registry.installedBytes()).isEqualTo(greek + korean)
        assertThat(registry().installedBytes()).isEqualTo(0L)
    }

    @Test
    fun the_available_list_is_largest_first_and_leaves_out_what_is_installed_and_what_is_bundled() {
        val available = registry(installed = setOf("chinese")).available()

        assertThat(available.map { it.id }).doesNotContain("chinese")
        assertThat(available.map { it.id }).doesNotContain("latin")
        assertThat(available.map { it.downloadBytes }).isInOrder(compareByDescending<Long> { it })
    }

    @Test
    fun a_language_finds_its_pack_whatever_the_region() {
        val registry = registry()

        assertThat(registry.packFor("ru-RU")?.id).isEqualTo("cyrillic")
        assertThat(registry.packFor("zh-Hant-TW")?.id).isEqualTo("chinese")
        assertThat(registry.packFor("ja")?.id).isEqualTo("chinese")
        assertThat(registry.packFor("pt-BR")?.id).isEqualTo("latin")
        assertThat(registry.packFor("he")).isNull()
    }

    @Test
    fun the_default_languages_follow_the_phone_and_keep_english_last() {
        val withRussian = registry(installed = setOf("cyrillic"))

        assertThat(withRussian.defaultFor(listOf("ru-RU", "en-US"))).containsExactly("ru", "en").inOrder()
        // A phone in Russian with no Cyrillic pack still reads the Latin on its pages; German is Latin, so it is kept.
        assertThat(registry().defaultFor(listOf("ru-RU"))).containsExactly("en")
        assertThat(registry().defaultFor(listOf("de-DE"))).containsExactly("de", "en").inOrder()
        assertThat(registry().defaultFor(emptyList())).containsExactly("en")
    }

    @Test
    fun the_recognition_tags_are_the_languages_of_the_usable_packs() {
        val tags = registry(installed = setOf("greek")).recognitionTags()

        assertThat(tags).contains("el")
        assertThat(tags).contains("de")
        assertThat(tags).doesNotContain("ru")
    }
}
