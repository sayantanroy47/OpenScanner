// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UrlCodecTest {
    @Test
    fun `unreserved characters pass through`() {
        assertThat(UrlCodec.encode("AZaz09-._~")).isEqualTo("AZaz09-._~")
    }

    @Test
    fun `reserved characters and spaces are percent encoded`() {
        assertThat(UrlCodec.encode("a b&c=d/e:f?g+h'")).isEqualTo("a%20b%26c%3Dd%2Fe%3Af%3Fg%2Bh%27")
    }

    @Test
    fun `text outside ASCII is encoded as UTF-8`() {
        assertThat(UrlCodec.encode("é€")).isEqualTo("%C3%A9%E2%82%AC")
    }

    @Test
    fun `decode reverses encode, and a plus is a space`() {
        val original = "Reçu 2026/10 = 'done' & filed"

        assertThat(UrlCodec.decode(UrlCodec.encode(original))).isEqualTo(original)
        assertThat(UrlCodec.decode("a+b")).isEqualTo("a b")
    }

    @Test
    fun `a malformed escape is kept as written`() {
        assertThat(UrlCodec.decode("100%")).isEqualTo("100%")
        assertThat(UrlCodec.decode("%zz")).isEqualTo("%zz")
    }

    @Test
    fun `the query of a redirect is read and its fragment ignored`() {
        val query = UrlCodec.queryOf("com.example:/oauth2redirect?state=s%2D1&code=4%2F0Ab&code=second#frag=x")

        assertThat(query).containsExactly("state", "s-1", "code", "4/0Ab")
    }

    @Test
    fun `a uri without a query has no parameters`() {
        assertThat(UrlCodec.queryOf("com.example:/oauth2redirect")).isEmpty()
    }

    @Test
    fun `url appends the query with the right separator`() {
        assertThat(UrlCodec.url("https://x/y", listOf("a" to "1 2"))).isEqualTo("https://x/y?a=1%202")
        assertThat(UrlCodec.url("https://x/y?k=v", listOf("a" to "1"))).isEqualTo("https://x/y?k=v&a=1")
        assertThat(UrlCodec.url("https://x/y", emptyList())).isEqualTo("https://x/y")
    }

    @Test
    fun `form keeps the order it was given`() {
        assertThat(UrlCodec.form(listOf("b" to "2", "a" to "1"))).isEqualTo("b=2&a=1")
    }
}
