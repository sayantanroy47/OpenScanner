// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Test

/** The bus that tells open viewers a document's file was written over (M3 3.4, FR-SIG-004). */
class DocumentFileChangesTest {
    @Test
    fun a_listener_hears_only_the_document_it_listens_to() = runTest {
        val changes = DocumentFileChanges()
        val seen = mutableListOf<Int>()
        val job = changes.changes(DocumentId("a")).onEach { seen += 1 }.launchIn(this)
        yield()
        changes.publish(DocumentId("b"))
        changes.publish(DocumentId("a"))
        yield()
        job.cancel()
        assertThat(seen).hasSize(1)
    }

    @Test
    fun each_publish_is_one_change() = runTest {
        val changes = DocumentFileChanges()
        val seen = mutableListOf<Unit>()
        val job = launch { changes.changes(DocumentId("a")).collect { seen += it } }
        yield()
        changes.publish(DocumentId("a"))
        changes.publish(DocumentId("a"))
        yield()
        job.cancel()
        assertThat(seen).hasSize(2)
    }

    @Test
    fun nothing_is_kept_for_a_listener_that_arrives_later() = runTest {
        val changes = DocumentFileChanges()
        changes.publish(DocumentId("a"))
        // A screen that opens after the write reads the file as it is then; it is not owed the old event, so it hears nothing.
        val heard = withTimeoutOrNull(EVENT_WAIT_MS) { changes.changes(DocumentId("a")).first() }
        assertThat(heard).isNull()
    }

    private companion object {
        const val EVENT_WAIT_MS = 50L
    }
}
