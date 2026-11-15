// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.model.Document
import app.openscanner.core.model.ProcessingState
import app.openscanner.feature.sendto.api.DestinationIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.time.Instant

/** The live library, as auto-export watches it (phase 2.4). A seam, so the watcher is tested without the database. */
interface LiveDocuments {
    /** Every live (not trashed) document, again whenever the library changes. */
    fun observeLive(): Flow<List<Document>>
}

/** [LiveDocuments] over the app's document repository. */
@ContributesBinding(AppScope::class, binding = binding<LiveDocuments>())
@SingleIn(AppScope::class)
@Inject
class RepositoryLiveDocuments(private val repository: DocumentRepository) : LiveDocuments {
    override fun observeLive(): Flow<List<Document>> = repository.observeLive()
}

/**
 * When a document counts as finished on save, so auto-export sends it (FR-SND-003).
 *
 * "On save" is the rule, so a document is due when it becomes finished (its processing is done) or is changed and finished again.
 * What the library already held when the app started is not sent: turning auto-export on does not export the whole library.
 */
object AutoExportPolicy {
    /** The parts of a document that change when it is saved or finished. */
    data class Snapshot(val updatedAt: Instant, val state: ProcessingState)

    /**
     * True when [current] should be sent: it is finished, and it differs from the last time it was seen. A document never seen
     * before counts as new, but only once the watcher has its baseline ([baselined]).
     */
    fun isDue(previous: Snapshot?, current: Snapshot, baselined: Boolean): Boolean =
        baselined && current.state == ProcessingState.DONE && previous != current
}

/**
 * Watches the library and sends each finished document to the folder, when auto-export is on (FR-SND-003).
 *
 * It only acts while the setting is on and a folder is chosen. The send is an ordinary queue request, so a document saved twice
 * sends once per revision, and a send that fails is in the Sending list with its reason.
 */
@Inject
@SingleIn(AppScope::class)
class AutoExportCoordinator(
    private val documents: LiveDocuments,
    private val settings: TypedSettingsStore<SendToSettings>,
    private val sendQueue: SendQueue,
) {
    /** Starts watching in [scope]. Called once, at start-up. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        val seen = mutableMapOf<String, AutoExportPolicy.Snapshot>()
        var baselined = false
        documents.observeLive().collect { live ->
            val current = live.associate { it.id.value to AutoExportPolicy.Snapshot(it.updatedAt, it.processingState) }
            val config = settings.get()
            if (config.autoExport && config.defaultFolderUri != null) {
                // A document marked sensitive is kept behind the app lock (FR-LIB-016): the provider and the system's search leave it out too, so
                // it is never written to a folder other apps can read by itself.
                live.filter { doc ->
                    !doc.sensitive && AutoExportPolicy.isDue(seen[doc.id.value], current.getValue(doc.id.value), baselined)
                }.forEach { doc ->
                    // One document that cannot be queued (a database error, say) is logged and skipped, so the watcher carries on with the
                    // rest and stays alive for the next save. A cancellation is not swallowed.
                    try {
                        sendQueue.request(doc.id, DestinationIds.FOLDER, inboxRemove = config.inboxMode)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        OsLog.i("AutoExport", "queueing ${doc.id.value} failed: ${failure::class.simpleName}")
                    }
                }
            }
            seen.clear()
            seen.putAll(current)
            baselined = true
        }
    }
}
