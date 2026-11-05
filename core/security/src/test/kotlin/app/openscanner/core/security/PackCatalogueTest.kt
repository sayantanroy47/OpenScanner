// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** The catalogue is real data and nothing in it is a promise to fill in later (M1 1.9-04). */
class PackCatalogueTest {
    private val catalogue = PackCatalogue.default()
    private val remote = catalogue.filter { !it.bundled }

    @Test
    fun there_is_no_placeholder_checksum_anywhere() {
        remote.flatMap { it.files }.forEach { file ->
            assertThat(file.sha256).matches("[0-9a-f]{64}")
            assertThat(file.sha256).doesNotContain("pending")
        }
    }

    @Test
    fun every_file_has_a_size_and_pinned_https_sources() {
        remote.flatMap { it.files }.forEach { file ->
            assertThat(file.bytes).isGreaterThan(0L)
            assertThat(file.urls.size).isAtLeast(2)
            file.urls.forEach { url ->
                assertThat(url).startsWith("https://")
                // The URL names a commit, not a branch: `main` can change under a pinned hash and break every install.
                assertThat(url).containsMatch("/resolve/[0-9a-f]{40}/")
            }
        }
    }

    @Test
    fun ids_are_unique_and_every_language_belongs_to_exactly_one_pack() {
        assertThat(catalogue.map { it.id }.toSet()).hasSize(catalogue.size)
        val languages = catalogue.flatMap { it.languageTags }
        assertThat(languages.toSet()).hasSize(languages.size)
    }

    @Test
    fun the_plans_scripts_are_all_there_and_latin_needs_no_download() {
        assertThat(catalogue.map { it.script }.toSet()).containsAtLeast(
            Script.LATIN, Script.CYRILLIC, Script.GREEK, Script.ARABIC, Script.DEVANAGARI, Script.CJK, Script.KOREAN,
        )
        val latin = catalogue.first { it.id == "latin" }
        assertThat(latin.bundled).isTrue()
        assertThat(latin.files).isEmpty()
        assertThat(latin.downloadBytes).isEqualTo(0L)
    }

    @Test
    fun a_language_with_no_model_is_not_offered() {
        // PaddleOCR has no Hebrew recogniser; listing one would offer a download that cannot read the language.
        assertThat(catalogue.flatMap { it.languageTags }).doesNotContain("he")
    }

    @Test
    fun a_pack_reads_a_language_by_its_subtag_whatever_the_region() {
        val chinese = catalogue.first { it.id == "chinese" }

        assertThat(chinese.reads("zh-Hans")).isTrue()
        assertThat(chinese.reads("zh-TW")).isTrue()
        assertThat(chinese.reads("ja_JP")).isTrue()
        assertThat(chinese.reads("ko")).isFalse()
    }

    @Test
    fun the_big_packs_ask_before_downloading_and_the_small_ones_do_not() {
        assertThat(catalogue.first { it.id == "chinese" }.isSmall).isFalse()
        assertThat(catalogue.first { it.id == "greek" }.isSmall).isTrue()
    }

    @Test
    fun the_dictionary_files_in_the_test_resources_are_the_ones_the_catalogue_pins() {
        // The tests below parse these files; if they were not the pinned ones, the parse would prove nothing.
        remote.forEach { pack ->
            val yml = File("src/test/resources/packs/${pack.id}.yml").readBytes()
            val hash = MessageDigest.getInstance("SHA-256").digest(yml).joinToString("") { "%02x".format(it) }
            val pinned = pack.files.first { it.name == PackCatalogue.DICTIONARY_SOURCE_FILE }
            assertThat(hash).isEqualTo(pinned.sha256)
            assertThat(yml.size.toLong()).isEqualTo(pinned.bytes)
        }
    }

    @Test
    fun the_latin_pack_does_not_offer_vietnamese_which_the_recogniser_cannot_read() {
        // The recogniser refuses "vi" (its dictionary has no stacked tone marks); a catalogue that offered it would install a pack
        // whose language is then refused as unavailable (X7-028).
        assertThat(PackCatalogue.LATIN_LANGUAGES).doesNotContain("vi")
        assertThat(catalogue.first { it.id == "latin" }.languageTags).doesNotContain("vi")
    }
}
