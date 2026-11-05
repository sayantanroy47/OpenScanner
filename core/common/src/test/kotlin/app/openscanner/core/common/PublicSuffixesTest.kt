// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The registrable domain and the suffix check (A5b-026, A7c-022), with a list in the publicsuffix.org format and with the stand-in the
 * app falls back on when it cannot read the list.
 */
class PublicSuffixesTest {
    /** A few lines of the real list's format: plain, wildcard and exception rules, and a private-section suffix. */
    private val rules = PublicSuffixRules.parse(
        """
        // ===BEGIN ICANN DOMAINS===
        com
        uk
        co.uk
        jp
        *.kawasaki.jp
        !city.kawasaki.jp
        // ===BEGIN PRIVATE DOMAINS===
        github.io
        """.trimIndent(),
    )

    @Test
    fun the_list_gives_the_domain_a_site_owns() {
        assertThat(PublicSuffixes.registrableDomain("shop.example.co.uk", rules)).isEqualTo("example.co.uk")
        assertThat(PublicSuffixes.registrableDomain("a.b.example.com", rules)).isEqualTo("example.com")
        assertThat(PublicSuffixes.registrableDomain("x.alice.github.io", rules)).isEqualTo("alice.github.io")
    }

    @Test
    fun wildcard_and_exception_rules_follow_the_list_s_algorithm() {
        assertThat(PublicSuffixes.registrableDomain("www.example.kawasaki.jp", rules)).isEqualTo("www.example.kawasaki.jp")
        assertThat(PublicSuffixes.registrableDomain("www.city.kawasaki.jp", rules)).isEqualTo("city.kawasaki.jp")
    }

    @Test
    fun a_host_that_is_a_suffix_or_an_address_is_its_own_answer() {
        assertThat(PublicSuffixes.registrableDomain("co.uk", rules)).isEqualTo("co.uk")
        assertThat(PublicSuffixes.registrableDomain("192.168.1.2", rules)).isEqualTo("192.168.1.2")
    }

    @Test
    fun only_a_name_that_ends_in_a_listed_suffix_has_a_known_one() {
        assertThat(PublicSuffixes.hasKnownSuffix("example.com", rules)).isTrue()
        assertThat(PublicSuffixes.hasKnownSuffix("notes.txt", rules)).isFalse()
        assertThat(PublicSuffixes.hasKnownSuffix("alice.github.io", rules)).isTrue()
    }

    @Test
    fun the_app_carries_the_real_list_and_reads_all_its_sections() {
        assertThat(PublicSuffixes.isBundled).isTrue()
        assertThat(PublicSuffixes.registrableDomain("shop.example.co.uk")).isEqualTo("example.co.uk")
        assertThat(PublicSuffixes.registrableDomain("a.alice.github.io")).isEqualTo("alice.github.io")
        assertThat(PublicSuffixes.registrableDomain("www.city.kawasaki.jp")).isEqualTo("city.kawasaki.jp")
        assertThat(PublicSuffixes.hasKnownSuffix("example.com")).isTrue()
        assertThat(PublicSuffixes.hasKnownSuffix("notes.txt")).isFalse()
    }

    @Test
    fun an_international_suffix_matches_written_either_way() {
        assertThat(PublicSuffixes.hasKnownSuffix("example.xn--fiqs8s")).isTrue()
        assertThat(PublicSuffixes.hasKnownSuffix("example.\u4e2d\u56fd")).isTrue()
    }

    @Test
    fun the_stand_in_keeps_the_hand_written_rules_for_when_the_list_cannot_be_read() {
        assertThat(PublicSuffixes.registrableDomain("shop.example.co.uk", null)).isEqualTo("example.co.uk")
        assertThat(PublicSuffixes.registrableDomain("cdn.example.org", null)).isEqualTo("example.org")
        assertThat(PublicSuffixes.registrableDomain("bob.github.io", null)).isEqualTo("bob.github.io")
        assertThat(PublicSuffixes.hasKnownSuffix("example.com", null)).isTrue()
        assertThat(PublicSuffixes.hasKnownSuffix("version.1", null)).isFalse()
        assertThat(PublicSuffixes.hasKnownSuffix("localhost", null)).isFalse()
    }
}
