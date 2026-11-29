// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import android.content.Context
import android.os.Build
import androidx.appsearch.app.AppSearchSchema
import androidx.appsearch.app.AppSearchSession
import androidx.appsearch.app.GenericDocument
import androidx.appsearch.app.PutDocumentsRequest
import androidx.appsearch.app.RemoveByDocumentIdRequest
import androidx.appsearch.app.SearchSpec
import androidx.appsearch.app.SetSchemaRequest
import androidx.appsearch.platformstorage.PlatformStorage
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Document
import app.openscanner.feature.applock.api.AppLock
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The library's titles and leading text in the system's own search (M7 7.5, FR-INT-006), on API 31 and later.
 *
 * The index is written in full when it starts, and then once for each change to the library: a document that is new, or whose
 * fingerprint has moved, is written, and one that was trashed, deleted or marked sensitive is removed. Writes are made off the main
 * thread, in one batch per change. Before API 31 nothing is written, and the feature is not offered.
 *
 * Only the first [AppSearchRecords.TEXT_CHARS] characters of text are kept. A document the person marked sensitive is never written.
 * While an app lock is set, nothing is written and what was written is removed: the system's search would otherwise show titles and
 * text that the lock is there to keep behind it.
 *
 * The index is emptied when it starts, then written again in full, so a document trashed while the app was not running does not
 * stay findable.
 */
@Inject
@SingleIn(AppScope::class)
class LibraryAppSearch(
    private val context: Context,
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
    private val dispatchers: AppDispatchers,
    private val appLock: AppLock,
) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)

    /**
     * Starts the index. It is safe to call more than once, and it does nothing before API 31. Call it off the main thread, after the
     * first screen, rather than in `Application.onCreate`.
     */
    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!started.compareAndSet(false, true)) return
        scope.launch { runIndex() }
    }

    private suspend fun runIndex() {
        try {
            val session = withContext(dispatchers.io) { open() } ?: return
            withContext(dispatchers.io) {
                setSchema(session)
                clear(session)
            }
            // Nothing is indexed now, so the first change writes every document: that is the full write on start.
            var indexed: Map<String, String> = emptyMap()
            documents.observeLive().debounce(DEBOUNCE_MILLIS).collect { live ->
                // With an app lock set the index holds nothing; a lock set later empties it on the next change.
                indexed = syncOnce(session, if (appLock.isLockSet()) emptyList() else live, indexed)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.e(TAG, "the library index stopped", failure)
        }
    }

    /** One pass over the library. A failed pass keeps what was indexed before it, and the next change tries again. */
    private suspend fun syncOnce(session: AppSearchSession, live: List<Document>, indexed: Map<String, String>): Map<String, String> =
        try {
            sync(session, live, indexed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.e(TAG, "a library index pass failed", failure)
            indexed
        }

    private suspend fun sync(session: AppSearchSession, live: List<Document>, indexed: Map<String, String>): Map<String, String> {
        val next = HashMap<String, String>()
        val changed = ArrayList<AppSearchRecord>()
        for (document in live) {
            if (!AppSearchRecords.isIndexable(document)) continue
            val fingerprint = AppSearchRecords.fingerprint(document)
            next[document.id.value] = fingerprint
            if (indexed[document.id.value] == fingerprint) continue
            val record = AppSearchRecords.of(document, leadingText(document)) ?: continue
            changed += record
        }
        val gone = indexed.keys.filter { it !in next }
        withContext(dispatchers.io) {
            write(session, changed)
            remove(session, gone)
        }
        return next
    }

    /** The first [AppSearchRecords.TEXT_CHARS] characters of the document's text, read page by page until there are enough. */
    private suspend fun leadingText(document: Document): String {
        val pages = documents.pages(document.id).sortedBy { it.index }
        val texts = ArrayList<String>()
        for (page in pages) {
            texts += ocr.textOf(page)
            if (AppSearchRecords.isFull(AppSearchRecords.leadingText(texts))) break
        }
        return AppSearchRecords.leadingText(texts)
    }

    /** Opens the platform's search session, or null when this device has none. Blocks, so it runs on the IO dispatcher. */
    private fun open(): AppSearchSession? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            PlatformStorage.createSearchSessionAsync(
                PlatformStorage.SearchContext.Builder(context, DATABASE).build(),
            ).get()
        }.getOrElse {
            OsLog.w(TAG, "AppSearch is not available on this device")
            null
        }
    }

    /**
     * The schema: the type the system shows in its own search (`setSchemaTypeDisplayedBySystem`), with the title and the text
     * indexed by prefix so a partial word finds a document. Forced, so an older schema is replaced.
     */
    private fun setSchema(session: AppSearchSession) {
        val schema = AppSearchSchema.Builder(SCHEMA)
            .addProperty(
                AppSearchSchema.StringPropertyConfig.Builder(PROPERTY_TITLE)
                    .setCardinality(AppSearchSchema.PropertyConfig.CARDINALITY_REQUIRED)
                    .setIndexingType(AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES)
                    .setTokenizerType(AppSearchSchema.StringPropertyConfig.TOKENIZER_TYPE_PLAIN)
                    .build(),
            )
            .addProperty(
                AppSearchSchema.LongPropertyConfig.Builder(PROPERTY_CREATED)
                    .setCardinality(AppSearchSchema.PropertyConfig.CARDINALITY_REQUIRED)
                    .build(),
            )
            .addProperty(
                AppSearchSchema.StringPropertyConfig.Builder(PROPERTY_TYPE)
                    .setCardinality(AppSearchSchema.PropertyConfig.CARDINALITY_REQUIRED)
                    .setIndexingType(AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_NONE)
                    .setTokenizerType(AppSearchSchema.StringPropertyConfig.TOKENIZER_TYPE_NONE)
                    .build(),
            )
            .addProperty(
                AppSearchSchema.StringPropertyConfig.Builder(PROPERTY_TEXT)
                    .setCardinality(AppSearchSchema.PropertyConfig.CARDINALITY_OPTIONAL)
                    .setIndexingType(AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES)
                    .setTokenizerType(AppSearchSchema.StringPropertyConfig.TOKENIZER_TYPE_PLAIN)
                    .build(),
            )
            .build()
        val request = SetSchemaRequest.Builder()
            .addSchemas(schema)
            .setSchemaTypeDisplayedBySystem(SCHEMA, true)
            .setForceOverride(true)
            .build()
        session.setSchemaAsync(request).get()
    }

    private fun write(session: AppSearchSession, records: List<AppSearchRecord>) {
        if (records.isEmpty()) return
        val docs = records.map { record ->
            GenericDocument.Builder<GenericDocument.Builder<*>>(NAMESPACE, record.id, SCHEMA)
                .setCreationTimestampMillis(record.createdMillis)
                .setPropertyString(PROPERTY_TITLE, record.title)
                .setPropertyLong(PROPERTY_CREATED, record.createdMillis)
                .setPropertyString(PROPERTY_TYPE, record.docType)
                .setPropertyString(PROPERTY_TEXT, record.text)
                .build()
        }
        session.putAsync(PutDocumentsRequest.Builder().addGenericDocuments(docs).build()).get()
    }

    /** Removes everything this app wrote. */
    private fun clear(session: AppSearchSession) {
        session.removeAsync("", SearchSpec.Builder().addFilterNamespaces(NAMESPACE).build()).get()
    }

    private fun remove(session: AppSearchSession, ids: List<String>) {
        if (ids.isEmpty()) return
        session.removeAsync(RemoveByDocumentIdRequest.Builder(NAMESPACE).addIds(ids).build()).get()
    }

    private companion object {
        const val TAG = "LibraryAppSearch"
        const val DATABASE = "openscanner-library"
        const val NAMESPACE = "openscanner"
        const val SCHEMA = "OpenScannerDocument"
        const val PROPERTY_TITLE = "title"
        const val PROPERTY_CREATED = "created"
        const val PROPERTY_TYPE = "docType"
        const val PROPERTY_TEXT = "text"

        /** A burst of library changes (a batch of pages, a rename) is written once, after the burst. */
        const val DEBOUNCE_MILLIS = 1_000L
    }
}
