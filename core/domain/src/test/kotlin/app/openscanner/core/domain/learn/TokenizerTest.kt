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
    fun `an issuer becomes one token, with its spaces made underscores`() {
        assertThat(Tokenizer.issuerToken("acme corp")).isEqualTo("issuer:acme_corp")
        assertThat(Tokenizer.issuerToken("acme")).isEqualTo("issuer:acme")
    }
}
