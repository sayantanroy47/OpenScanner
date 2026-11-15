// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.ocrPage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrPageResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class ProactiveStageTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val today = LocalDate.of(2026, 10, 1)
    private val doc = DocumentId("doc-stage")

    private val page0 = Page(id = PageId("p0"), documentId = doc, index = 0, originalPath = "/o0", engineVersion = "e")
    private val page1 = Page(id = PageId("p1"), documentId = doc, index = 1, originalPath = "/o1", engineVersion = "e")

    private val white = PixelImage.filled(200, 280, 245, 245, 245)
    private val store = FakeProactiveStore()

    /** The pages' text and pictures, which a test changes between runs. */
    private val texts = HashMap<PageId, OcrPageResult>()
    private val images = HashMap<PageId, PixelImage>()

    private fun stage() = ProactiveStage(
        pagesOf = { listOf(page0, page1) },
        textOf = { texts[it.id] },
        imageOf = { images[it.id] },
        store = store,
        locale = { gb },
        today = { today },
        now = { NOW },
    )

    private fun read(vararg lines: String) = ocrPage(*lines.map { it to 0.04f }.toTypedArray())

    private fun runStage() = runBlocking { stage().run(doc) }

    @Test
    fun a_due_date_in_the_text_is_kept_as_a_suggestion_and_nothing_is_scheduled() {
        texts[page0.id] = read("Payment due 17.10.2026")
        texts[page1.id] = read("Thank you")
        images[page0.id] = white
        images[page1.id] = white

        runStage()

        val due = runBlocking { store.dueOf(doc) }
        assertThat(due).hasSize(1)
        assertThat(due.single().state).isEqualTo(DueState.SUGGESTED)
        assertThat(due.single().reminderAt).isNull()
        assertThat(due.single().date).isEqualTo(LocalDate.of(2026, 10, 17))
    }

    @Test
    fun each_page_with_a_picture_gets_a_fingerprint_and_a_blank_verdict_from_its_words() {
        texts[page0.id] = read("Invoice")
        texts[page1.id] = read()
        images[page0.id] = white
        images[page1.id] = white

        runStage()

        val fingerprints = runBlocking { store.fingerprintsOf(doc) }
        assertThat(fingerprints.map { it.pageIndex }).containsExactly(0, 1).inOrder()
        assertThat(fingerprints.map { it.blank }).containsExactly(false, true).inOrder()
    }

    @Test
    fun a_page_with_no_picture_gets_no_fingerprint_rather_than_a_wrong_one() {
        texts[page0.id] = read("Invoice")
        images[page0.id] = white

        runStage()

        assertThat(runBlocking { store.fingerprintsOf(doc) }.map { it.pageIndex }).containsExactly(0)
    }

    @Test
    fun the_reference_numbers_of_all_the_pages_are_kept_for_the_document() {
        texts[page0.id] = read("Invoice INV-1042")
        texts[page1.id] = read("Policy No. 7712390")

        runStage()

        assertThat(runBlocking { store.referencesOf(doc) }).containsExactly("7712390", "INV1042")
    }

    @Test
    fun a_reference_on_a_page_not_read_this_time_is_kept_because_that_reading_did_not_see_it() {
        texts[page0.id] = read("Invoice INV-1042")
        texts[page1.id] = read("Policy No. 7712390")
        runStage()

        texts.remove(page1.id)
        runStage()

        assertThat(runBlocking { store.referencesOf(doc) }).containsExactly("7712390", "INV1042")
    }

    @Test
    fun running_it_again_on_the_same_text_changes_nothing() {
        texts[page0.id] = read("Payment due 17.10.2026")
        images[page0.id] = white

        runStage()
        val first = runBlocking { store.dueOf(doc) }
        runStage()
        val second = runBlocking { store.dueOf(doc) }

        assertThat(second).hasSize(1)
        assertThat(second.single().id).isEqualTo(first.single().id)
    }

    @Test
    fun a_suggestion_the_text_no_longer_has_is_removed() {
        texts[page0.id] = read("Payment due 17.10.2026")
        runStage()

        texts[page0.id] = read("Nothing to see")
        runStage()

        assertThat(runBlocking { store.dueOf(doc) }).isEmpty()
    }

    @Test
    fun a_suggestion_on_a_page_with_no_text_this_time_is_kept_because_that_page_was_not_read() {
        texts[page0.id] = read("Payment due 17.10.2026")
        runStage()

        texts.remove(page0.id)
        runStage()

        assertThat(runBlocking { store.dueOf(doc) }.map { it.pageIndex }).containsExactly(page0.index)
    }

    @Test
    fun a_dismissed_date_is_not_offered_again_when_the_text_is_read_again() {
        texts[page0.id] = read("Payment due 17.10.2026")
        runStage()
        val id = runBlocking { store.dueOf(doc).single().id }
        runBlocking { store.setDueState(id, DueState.DISMISSED, reminderAt = null, now = NOW) }

        runStage()

        val due = runBlocking { store.dueOf(doc) }
        assertThat(due).hasSize(1)
        assertThat(due.single().state).isEqualTo(DueState.DISMISSED)
    }

    @Test
    fun a_dismissed_date_the_text_no_longer_has_is_kept_so_it_stays_dismissed() {
        texts[page0.id] = read("Payment due 17.10.2026")
        runStage()
        val id = runBlocking { store.dueOf(doc).single().id }
        runBlocking { store.setDueState(id, DueState.DISMISSED, reminderAt = null, now = NOW) }

        texts[page0.id] = read("Nothing to see")
        runStage()
        texts[page0.id] = read("Payment due 17.10.2026")
        runStage()

        val due = runBlocking { store.dueOf(doc) }
        assertThat(due.map { it.state }).containsExactly(DueState.DISMISSED)
    }

    @Test
    fun a_reminder_the_person_set_survives_a_text_that_no_longer_has_its_date() {
        texts[page0.id] = read("Payment due 17.10.2026")
        runStage()
        val id = runBlocking { store.dueOf(doc).single().id }
        runBlocking { store.setDueState(id, DueState.REMINDER_SET, reminderAt = NOW + HOUR, now = NOW) }

        texts[page0.id] = read("Nothing to see")
        runStage()

        val due = runBlocking { store.dueOf(doc) }
        assertThat(due.single().state).isEqualTo(DueState.REMINDER_SET)
        assertThat(due.single().reminderAt).isEqualTo(NOW + HOUR)
    }

    @Test
    fun a_page_that_has_no_recorded_text_is_fingerprinted_but_not_called_blank_because_its_words_are_unknown() {
        images[page0.id] = white

        runStage()

        assertThat(runBlocking { store.fingerprintsOf(doc) }.single().blank).isFalse()
    }

    @Test
    fun a_request_in_the_text_is_kept_as_a_suggestion_and_nothing_is_scheduled() {
        texts[page0.id] = read("Please sign and return the form")
        texts[page1.id] = read("Thank you")

        runStage()

        val actions = runBlocking { store.actionsOf(doc) }
        assertThat(actions).hasSize(1)
        assertThat(actions.single().kind).isEqualTo(ActionKind.SIGN)
        assertThat(actions.single().state).isEqualTo(DueState.SUGGESTED)
        assertThat(actions.single().reminderAt).isNull()
    }

    @Test
    fun a_dismissed_request_is_not_offered_again_when_the_text_is_read_again() {
        texts[page0.id] = read("Please sign and return the form")
        runStage()
        val id = runBlocking { store.actionsOf(doc).single().id }
        runBlocking { store.setActionState(id, DueState.DISMISSED, reminderAt = null, now = NOW) }

        runStage()

        val actions = runBlocking { store.actionsOf(doc) }
        assertThat(actions).hasSize(1)
        assertThat(actions.single().state).isEqualTo(DueState.DISMISSED)
    }

    @Test
    fun a_backfill_fingerprints_the_documents_that_have_none_and_leaves_the_others() {
        images[page0.id] = white
        images[page1.id] = white
        val done = DocumentId("doc-done")
        store.documentsWithPages += setOf(doc, done)
        store.fingerprints[done] = listOf(PageFingerprint(pageId = "d0", pageIndex = 0, dhash = 7L, blank = false))

        val ran = runBlocking { stage().backfill() }

        assertThat(ran).isEqualTo(1)
        assertThat(runBlocking { store.fingerprintsOf(doc) }).hasSize(2)
        assertThat(runBlocking { store.fingerprintsOf(done) }.single().dhash).isEqualTo(7L)
    }

    @Test
    fun a_document_whose_pictures_cannot_be_read_is_not_tried_again_by_every_backfill() {
        store.documentsWithPages += setOf(doc)

        val first = runBlocking { stage().backfill() }
        val second = runBlocking { stage().backfill() }

        assertThat(first).isEqualTo(1)
        assertThat(second).isEqualTo(0)
    }

    private companion object {
        const val NOW = 1_000_000L
        const val HOUR = 3_600_000L
    }
}
