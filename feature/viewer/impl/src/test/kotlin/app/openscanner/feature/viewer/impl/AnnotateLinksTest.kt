// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.annotation.SuppressLint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateLinksTest {
    @Test
    fun a_full_web_address_is_kept_as_typed() {
        assertThat(LinkAddress.normalise("https://openscanner.app/docs?x=1")).isEqualTo("https://openscanner.app/docs?x=1")
        assertThat(LinkAddress.normalise("http://example.com")).isEqualTo("http://example.com")
    }

    @Test
    fun the_scheme_is_matched_without_case() {
        assertThat(LinkAddress.normalise("HTTPS://Example.com/a")).isEqualTo("HTTPS://Example.com/a")
    }

    @Test
    fun a_bare_domain_is_taken_as_https() {
        assertThat(LinkAddress.normalise("example.com")).isEqualTo("https://example.com")
        assertThat(LinkAddress.normalise("docs.example.co.uk/path/a")).isEqualTo("https://docs.example.co.uk/path/a")
    }

    @Test
    fun a_mail_address_is_kept() {
        assertThat(LinkAddress.normalise("mailto:maya@example.com")).isEqualTo("mailto:maya@example.com")
    }

    @Test
    fun surrounding_spaces_are_dropped() {
        assertThat(LinkAddress.normalise("  https://example.com  ")).isEqualTo("https://example.com")
    }

    @Test
    fun an_empty_or_blank_address_is_refused() {
        assertThat(LinkAddress.normalise("")).isNull()
        assertThat(LinkAddress.normalise("   ")).isNull()
    }

    @Test
    fun an_address_with_a_space_inside_is_refused() {
        assertThat(LinkAddress.normalise("https://example.com/a b")).isNull()
        assertThat(LinkAddress.normalise("example .com")).isNull()
    }

    @Test
    // The file path below is a sample address that must be refused, not a real storage path the app reads.
    @SuppressLint("SdCardPath")
    fun another_scheme_is_refused_so_a_script_or_a_file_is_never_linked() {
        assertThat(LinkAddress.normalise("javascript:alert(1)")).isNull()
        assertThat(LinkAddress.normalise("file:///sdcard/a.pdf")).isNull()
        assertThat(LinkAddress.normalise("ftp://example.com")).isNull()
    }

    @Test
    fun a_word_with_no_dot_is_not_a_domain() {
        assertThat(LinkAddress.normalise("localhost")).isNull()
        assertThat(LinkAddress.normalise("maya")).isNull()
        // A7c-022: a bare name must end in a public suffix, so a version number is not a web address.
        assertThat(LinkAddress.normalise("1.2")).isNull()
        assertThat(LinkAddress.normalise("release.2/notes")).isNull()
    }

    @Test
    fun a_mail_address_without_a_domain_dot_is_refused() {
        assertThat(LinkAddress.normalise("mailto:maya@localhost")).isNull()
    }

    @Test
    fun an_address_longer_than_the_limit_is_refused_rather_than_cut() {
        val long = "https://example.com/" + "a".repeat(LinkAddress.MAX_LENGTH)
        assertThat(LinkAddress.normalise(long)).isNull()
    }

    @Test
    fun the_plain_urls_in_a_text_are_found_in_order_without_trailing_punctuation() {
        val text = "See https://a.example.com/x, then (http://b.example.org/y). Also https://c.example.net."
        assertThat(LinkAddress.findUrls(text))
            .containsExactly("https://a.example.com/x", "http://b.example.org/y", "https://c.example.net")
            .inOrder()
    }

    @Test
    fun a_text_with_no_web_address_has_no_urls() {
        assertThat(LinkAddress.findUrls("Call maya at the office")).isEmpty()
    }

    @Test
    fun a_closing_bracket_the_address_opened_is_part_of_it() {
        assertThat(LinkAddress.findUrls("See https://en.wikipedia.org/wiki/Scanner_(device)."))
            .containsExactly("https://en.wikipedia.org/wiki/Scanner_(device)")
    }

    @Test
    fun a_closing_bracket_round_the_address_is_not_part_of_it() {
        assertThat(LinkAddress.findUrls("(see https://a.example.com/x)")).containsExactly("https://a.example.com/x")
    }
}
