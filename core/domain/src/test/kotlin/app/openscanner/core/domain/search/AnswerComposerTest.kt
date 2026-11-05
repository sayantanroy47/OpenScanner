// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnswerComposerTest {
    private fun passage(page: Int, text: String, title: String = "Receipt $page") = AnswerComposer.Passage(
        pageId = "p$page",
        documentId = "d$page",
        title = title,
        pageNumber = page,
        text = text,
    )

    @Test
    fun `the direct answer is the sentence holding the most of the question's words`() {
        val answer = AnswerComposer.compose(
            "invoice total",
            listOf(passage(1, "Hello there. The invoice total is 42.00 EUR. Thanks for shopping.")),
        )

        assertThat(answer.direct!!.sentence).isEqualTo("The invoice total is 42.00 EUR.")
        assertThat(answer.direct!!.citation.pageNumber).isEqualTo(1)
        assertThat(answer.direct!!.citation.pageId).isEqualTo("p1")
    }

    @Test
    fun `the direct answer comes from the best-ranked page that has a matching sentence`() {
        val answer = AnswerComposer.compose(
            "warranty expiry",
            listOf(
                passage(1, "Nothing to see here."),
                passage(2, "The warranty expiry date is 2027-01-01."),
                passage(3, "Another warranty expiry note."),
            ),
        )

        assertThat(answer.direct!!.citation.pageNumber).isEqualTo(2)
        assertThat(answer.direct!!.sentence).isEqualTo("The warranty expiry date is 2027-01-01.")
    }

    @Test
    fun `a sentence with more distinct words beats one with the same word repeated`() {
        val answer = AnswerComposer.compose(
            "tax invoice",
            listOf(passage(1, "Tax tax tax tax. The tax invoice number is 7.")),
        )

        assertThat(answer.direct!!.sentence).isEqualTo("The tax invoice number is 7.")
    }

    @Test
    fun `accents and case do not stop a match, as they do not stop the index`() {
        val answer = AnswerComposer.compose("resume", listOf(passage(1, "Résumé attached below.")))

        assertThat(answer.direct!!.sentence).isEqualTo("Résumé attached below.")
    }

    @Test
    fun `when no page holds a question word there is no direct answer, but every page is still cited`() {
        val answer = AnswerComposer.compose(
            "pineapple",
            listOf(passage(1, "Dear customer, thanks."), passage(2, "Second page text here")),
        )

        assertThat(answer.direct).isNull()
        assertThat(answer.citations.map { it.pageNumber }).containsExactly(1, 2).inOrder()
        assertThat(answer.citations[1].snippet).isEqualTo("Second page text here")
    }

    @Test
    fun `a question word matches a whole word of the sentence, not a piece of a longer one`() {
        // "due" is inside "dues" and "is" inside "this": neither is the question's word.
        val answer = AnswerComposer.compose(
            "when is the rent due",
            listOf(passage(1, "The dues were paid in full. This is the receipt.")),
        )

        assertThat(answer.direct).isNull()
    }

    @Test
    fun `a question made only of words every question has is not answered from a sentence`() {
        val answer = AnswerComposer.compose(
            "when does my",
            listOf(passage(1, "When my dog does the dishes, the sink is clean.")),
        )

        assertThat(answer.direct).isNull()
    }

    @Test
    fun `a question with only one-letter words has no direct answer`() {
        val answer = AnswerComposer.compose("a I", listOf(passage(1, "A I think so.")))

        assertThat(answer.direct).isNull()
    }

    @Test
    fun `an empty question has no direct answer`() {
        assertThat(AnswerComposer.compose("", listOf(passage(1, "Text."))).direct).isNull()
    }

    @Test
    fun `citations are limited to the requested number and keep the page order`() {
        val answer = AnswerComposer.compose(
            "total",
            listOf(passage(1, "Total one."), passage(2, "Total two."), passage(3, "Total three.")),
            maxCitations = 2,
        )

        assertThat(answer.citations.map { it.pageNumber }).containsExactly(1, 2).inOrder()
    }

    @Test
    fun `a long sentence is cut and marked, so a result row stays one block`() {
        val long = "total " + "word ".repeat(100) + "end."

        val answer = AnswerComposer.compose("total", listOf(passage(1, long)))

        assertThat(answer.direct!!.sentence.length).isEqualTo(AnswerComposer.MAX_SENTENCE_CHARS)
        assertThat(answer.direct!!.sentence.endsWith("…")).isTrue()
    }

    @Test
    fun `whitespace inside a sentence is collapsed in the answer`() {
        // A line break ends a sentence, so the answer is the line that holds the question word, with its spaces collapsed.
        val answer = AnswerComposer.compose("total", listOf(passage(1, "Grand\n   total:   99.")))

        assertThat(answer.direct!!.sentence).isEqualTo("total: 99.")
    }

    @Test
    fun `a page with no text is cited with an empty snippet and no answer`() {
        val answer = AnswerComposer.compose("total", listOf(passage(1, "")))

        assertThat(answer.direct).isNull()
        assertThat(answer.citations.single().snippet).isEmpty()
    }

    @Test
    fun `the citation carries the document title`() {
        val answer = AnswerComposer.compose("total", listOf(passage(4, "The total is 4.", title = "Garage bill")))

        assertThat(answer.citations.single().title).isEqualTo("Garage bill")
        assertThat(answer.direct!!.citation.title).isEqualTo("Garage bill")
    }

    @Test
    fun `terms are folded, shorter than two characters are dropped, and repeats collapse`() {
        assertThat(AnswerComposer.termsOf("Café café a b Résumé")).containsExactly("cafe", "resume").inOrder()
    }

    @Test
    fun `a long sentence is cut before an emoji, not through it`() {
        val sentence = "a".repeat(238) + "😀" + " tail words"
        val answer = AnswerComposer.compose("tail", listOf(passage(1, sentence)))

        assertThat(answer.direct!!.sentence).isEqualTo("a".repeat(238) + "…")
    }

    @Test
    fun `a Devanagari vowel sign is part of its word, so a different word does not answer the question`() {
        // "काल" (time) and "कल" (tomorrow) differ only by a vowel sign; they must not be the same word.
        val answer = AnswerComposer.compose("कल", listOf(passage(1, "परीक्षा काल में थी।")))

        assertThat(answer.direct).isNull()
    }

    @Test
    fun `a Han question with no spaces is answered by the sentence that holds its words`() {
        val answer = AnswerComposer.compose(
            "发票金额是多少",
            listOf(passage(1, "这是一张发票。金额是128元。")),
        )

        assertThat(answer.direct!!.sentence).isEqualTo("金额是128元。")
    }
}
