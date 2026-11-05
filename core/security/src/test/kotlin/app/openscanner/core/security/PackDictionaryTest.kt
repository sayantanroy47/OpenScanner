// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * The dictionary reader agrees with PyYAML on every dictionary the catalogue ships (M1 1.9-04).
 *
 * `resources/packs/<id>.yml` are the pinned files; `<id>.dict.txt` is what `tools/ocr/extract_dict.py` (PyYAML) writes
 * from each, one character per line. A hand-written reader is only as good as the files it has been run on, so it is run
 * on all ten - 18,383 characters in the Chinese one alone - and the result is compared character for character.
 */
class PackDictionaryTest {
    private fun expected(id: String) =
        File("src/test/resources/packs/$id.dict.txt").readText(Charsets.UTF_8).removeSuffix("\n").split("\n")

    private fun parsed(id: String) =
        PackDictionary.fromYaml(File("src/test/resources/packs/$id.yml").readText(Charsets.UTF_8))

    @Test
    fun every_shipped_dictionary_is_read_exactly_as_pyyaml_reads_it() {
        listOf("latin", "cyrillic", "greek", "arabic", "devanagari", "tamil", "telugu", "thai", "korean", "chinese")
            .forEach { id ->
                val actual = parsed(id)
                val wanted = expected(id)
                assertThat(actual.size).isEqualTo(wanted.size)
                assertThat(actual).isEqualTo(wanted)
            }
    }

    @Test
    fun the_three_scalar_forms_are_read() {
        val yaml = """
            PostProcess:
              name: CTCLabelDecode
              character_dict:
              - a
              - 'b'
              - ''''
              - "\\"
              - "\""
              - "é"
              - '#'
              - ':'
            Other: 1
        """.trimIndent()

        assertThat(PackDictionary.fromYaml(yaml)).containsExactly("a", "b", "'", "\\", "\"", "é", "#", ":").inOrder()
    }

    @Test
    fun a_file_with_no_dictionary_gives_an_empty_list() {
        assertThat(PackDictionary.fromYaml("Global:\n  model_name: x\n")).isEmpty()
        assertThat(PackDictionary.fromYaml("")).isEmpty()
    }

    @Test
    fun the_list_ends_where_the_yaml_leaves_it() {
        val yaml = "PostProcess:\n  character_dict:\n  - x\n  - y\n  other_key: 1\n  - z\n"

        assertThat(PackDictionary.fromYaml(yaml)).containsExactly("x", "y").inOrder()
    }

    @Test
    fun hostile_input_never_throws() {
        val hostile = listOf(
            "character_dict:",
            "character_dict:\n  - '",
            "character_dict:\n  - \"\\",
            "character_dict:\n  -\n  - x\n",
        )
        hostile.forEach { PackDictionary.fromYaml(it) }
    }

    @Test
    fun a_code_point_beyond_unicode_is_dropped_and_the_rest_is_still_read() {
        val yaml = "PostProcess:\n  character_dict:\n  - \"\\U00110000\"\n  - ok\n"

        assertThat(PackDictionary.fromYaml(yaml)).containsExactly("", "ok").inOrder()
    }
}
