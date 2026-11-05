// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.learn

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TokenizerTest {
    @Test
    fun `words are lower-cased and the list keeps reading order`() {
        assertThat(Tokenizer.tokens("Invoice VAT Total")).containsExactly("invoice", "vat", "total").inOrder()
    }

    @Test
    fun `stop words and two-letter runs are left out`() {
        assertThat(Tokenizer.tokens("the invoice is for an amount of it")).containsExactly("invoice", "amount")
    }

    @Test
    fun `digits alone are not features, because every document has dates and amounts`() {
        assertThat(Tokenizer.tokens("14 03 2026 240.00")).isEmpty()
    }

    @Test
    fun `letters with digits are kept, so a product code is a feature`() {
        assertThat(Tokenizer.tokens("model XR250")).containsExactly("model", "xr250")
    }

    @Test
    fun `German and French common words are dropped`() {
        assertThat(Tokenizer.tokens("und der Vertrag les factures")).containsExactly("vertrag", "factures")
    }

    @Test
    fun `a long document contributes at most the token limit`() {
        val text = (1..(Tokenizer.MAX_TOKENS + 50)).joinToString(" ") { "word$it" }
        assertThat(Tokenizer.tokens(text)).hasSize(Tokenizer.MAX_TOKENS)
    }

    @Test
    fun `a run of Chinese, Japanese or Korean characters also gives its overlapping pairs, with the run kept`() {
        assertThat(Tokenizer.tokens("領収書")).containsExactly("領収書", "領収", "収書").inOrder()
    }

    @Test
    fun `two documents on the same subject share a token when they are written without spaces`() {
        // 請求 (a bill) is in both: as a pair of a longer run in one, and as a whole two-character word in the other.
        val invoice = Tokenizer.tokens("電力会社の請求書")
        val statement = Tokenizer.tokens("請求明細")
        assertThat(invoice.toSet().intersect(statement.toSet())).contains("請求")
    }

    @Test
    fun `a two-character run is a token of its own, and a single character is not`() {
        assertThat(Tokenizer.tokens("請求 の")).containsExactly("請求")
    }

    @Test
    fun `an issuer becomes one token, with its spaces made underscores`() {
        assertThat(Tokenizer.issuerToken("acme corp")).isEqualTo("issuer:acme_corp")
        assertThat(Tokenizer.issuerToken("acme")).isEqualTo("issuer:acme")
    }
}
