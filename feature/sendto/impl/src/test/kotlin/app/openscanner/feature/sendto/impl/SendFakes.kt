// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.datastore.core.DataStore
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.DestinationProfileDao
import app.openscanner.core.database.DestinationProfileEntity
import app.openscanner.core.database.UploadJobDao
import app.openscanner.core.database.UploadJobEntity
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.SecretVault
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlin.time.Instant

/** An in-memory [DestinationProfileDao]: an id is given once, and a new row gets the next id, as the table does. */
class FakeDestinationProfileDao : DestinationProfileDao {
    private val rows = linkedMapOf<Long, DestinationProfileEntity>()
    private var nextId = 1L

    override suspend fun all(): List<DestinationProfileEntity> = rows.values.sortedWith(compareBy({ it.position }, { it.id }))

    override fun observeAll(): Flow<List<DestinationProfileEntity>> = MutableStateFlow(rows.values.toList())

    override suspend fun byId(id: Long): DestinationProfileEntity? = rows[id]

    override suspend fun maxPosition(): Int = rows.values.maxOfOrNull { it.position } ?: -1

    override suspend fun upsert(profile: DestinationProfileEntity): Long {
        val id = if (profile.id == 0L) nextId++ else profile.id
        rows[id] = profile.copy(id = id)
        return id
    }

    override suspend fun delete(id: Long): Int = if (rows.remove(id) != null) 1 else 0
}

/** A [SecretVault] held in memory: what a test wrote is what it reads back. */
class MemorySecretVault : SecretVault {
    val values = linkedMapOf<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(name: String, value: String) {
        values[name] = value
    }

    override fun delete(name: String) {
        values.remove(name)
    }
}

/** The profile store over an in-memory table and vault. */
fun profileStore(
    dao: FakeDestinationProfileDao = FakeDestinationProfileDao(),
    vault: MemorySecretVault = MemorySecretVault(),
): ProfileStore = ProfileStore(DestinationProfileRepository(dao, TestDispatchers(eager = true)), vault)

/**
 * A [SendQueue] over the test fakes. The profiles default to an empty in-memory table and the policy allows every destination, so a test
 * that does not care about either writes the queue as it was before them.
 */
fun sendQueueOf(
    queue: UploadQueueRepository,
    destinations: Set<UploadDestination>,
    source: SendSource,
    settings: TypedSettingsStore<SendToSettings>,
    scheduler: UploadScheduler,
    profiles: ProfileStore = profileStore(),
    policy: DestinationPolicy = DestinationPolicy.ALLOW_ALL,
): SendQueue = SendQueue(queue, destinations, source, settings, scheduler, profiles, policy)

/** An in-memory [DataStore] for a [TypedSettingsStore], so the settings a test sets are the settings the queue reads. */
class MemoryDataStore<T>(initial: T) : DataStore<T> {
    private val state = MutableStateFlow(initial)

    override val data: Flow<T> get() = state

    override suspend fun updateData(transform: suspend (t: T) -> T): T {
        state.value = transform(state.value)
        return state.value
    }
}

/** Settings with the device folder chosen: a send to the folder with none is refused (F2), so a test of the queue chooses one. */
val FOLDER_CHOSEN = SendToSettings(defaultFolderUri = "content://tree/exports")

fun settingsStore(initial: SendToSettings = SendToSettings.Default): TypedSettingsStore<SendToSettings> =
    TypedSettingsStore(MemoryDataStore(initial), SendToSettings.Default)

/** An in-memory [UploadJobDao] with the table's unique rule: one row per document and destination. */
class FakeUploadJobDao : UploadJobDao {
    private val rows = linkedMapOf<Long, UploadJobEntity>()
    private var nextId = 1L

    override suspend fun insertIfAbsent(job: UploadJobEntity): Long {
        if (rows.values.any { it.documentId == job.documentId && it.destinationId == job.destinationId }) return -1L
        val id = nextId++
        rows[id] = job.copy(id = id)
        return id
    }

    override suspend fun find(documentId: String, destinationId: String): UploadJobEntity? =
        rows.values.firstOrNull { it.documentId == documentId && it.destinationId == destinationId }

    override suspend fun byId(id: Long): UploadJobEntity? = rows[id]

    override suspend fun all(): List<UploadJobEntity> = rows.values.sortedByDescending { it.updatedAt }

    override fun observeAll(): Flow<List<UploadJobEntity>> = MutableStateFlow(rows.values.toList())

    override suspend fun unfinished(): List<UploadJobEntity> =
        rows.values.filterNot { UploadJobState.valueOf(it.state).isTerminal }

    override suspend fun forDocument(documentId: String): List<UploadJobEntity> =
        rows.values.filter { it.documentId == documentId }

    override suspend fun update(job: UploadJobEntity) {
        rows[job.id] = job
    }

    override suspend fun claim(id: Long, contentHash: String, now: Long): Int {
        val row = rows[id] ?: return 0
        if (row.contentHash != contentHash || row.state == "SENT" || row.state == "CANCELLED") return 0
        rows[id] = row.copy(state = "RUNNING", attempts = row.attempts + 1, nextAttemptAt = null, updatedAt = now)
        return 1
    }

    override suspend fun updateUnlessCancelled(
        id: Long,
        contentHash: String,
        displayName: String,
        state: String,
        inboxRemove: Boolean,
        attempts: Int,
        remoteId: String?,
        remoteSize: Long?,
        resumeToken: String?,
        bytesDone: Long,
        bytesTotal: Long,
        reasonKey: String?,
        nextAttemptAt: Long?,
        updatedAt: Long,
    ): Int {
        val row = rows[id] ?: return 0
        if (row.contentHash != contentHash || (row.state == "CANCELLED" && state != "SENT")) return 0
        rows[id] = row.copy(
            displayName = displayName, state = state, inboxRemove = inboxRemove, attempts = attempts, remoteId = remoteId,
            remoteSize = remoteSize, resumeToken = resumeToken, bytesDone = bytesDone, bytesTotal = bytesTotal,
            reasonKey = reasonKey, nextAttemptAt = nextAttemptAt, updatedAt = updatedAt,
        )
        return 1
    }

    override suspend fun cancel(id: Long, now: Long): Int {
        val row = rows[id] ?: return 0
        if (UploadJobState.valueOf(row.state).isTerminal) return 0
        rows[id] = row.copy(state = "CANCELLED", nextAttemptAt = null, updatedAt = now)
        return 1
    }

    override suspend fun pruneFinished(before: Long): Int {
        val doomed = rows.values.filter { UploadJobState.valueOf(it.state).isTerminal && it.updatedAt < before }
        doomed.forEach { rows.remove(it.id) }
        return doomed.size
    }
}

/** The document side of a send: the documents a test put in, an export that writes real bytes, and the moves it records. */
class FakeSendSource(private val dir: File) : SendSource {
    val documents = linkedMapOf<DocumentId, Document>()
    var pages = 2
    var exportFails = false
    /** Each "Move to a folder after sending": the document and the folder asked for (null for the default "Sent"). */
    val moved = mutableListOf<Pair<DocumentId, String?>>()
    val exports = mutableListOf<ExportSpec>()
    var content: ByteArray = "exported pdf bytes".toByteArray()

    override suspend fun document(id: DocumentId): Document? = documents[id]

    override suspend fun pageCount(id: DocumentId): Int = pages

    override suspend fun export(document: Document, spec: ExportSpec): OsResult<ExportArtifact> {
        exports += spec
        if (exportFails) return OsResult.failure(OsError.Failed("export_failed", null))
        val file = File(dir, "${document.id.value}-${exports.size}.${spec.format.extension}").apply { writeBytes(content) }
        return OsResult.success(
            ExportArtifact(
                path = file.absolutePath,
                format = spec.format,
                mimeType = spec.format.mimeType,
                sizeBytes = file.length(),
                displayName = "${spec.filename ?: document.title}.${spec.format.extension}",
            ),
        )
    }

    /** The passwords the queue protected a PDF with, in order. */
    val protections = mutableListOf<String>()
    var protectFails = false

    override suspend fun protect(artifact: ExportArtifact, password: String): OsResult<ExportArtifact> {
        protections += password
        if (protectFails) return OsResult.failure(OsError.Failed("protect_failed", null))
        val file = File(artifact.path + ".protected.pdf").apply { writeBytes("protected bytes".toByteArray()) }
        return OsResult.success(artifact.copy(path = file.absolutePath, sizeBytes = file.length()))
    }

    override suspend fun moveAfterSending(id: DocumentId, folderId: String?): OsResult<Unit> {
        moved += id to folderId
        return OsResult.success(Unit)
    }
}

/** A destination that answers from a script, and records each request it was given. */
class ScriptedDestination(
    override val id: String = "fake",
    override val order: Int = 1,
    var connectionState: DestinationConnection = DestinationConnection.NoAccount,
    private val results: MutableList<UploadResult> = mutableListOf(),
    /** The name shown for the destination, when a test shows one; the id otherwise. */
    private val labelText: String? = null,
) : UploadDestination {
    val requests = mutableListOf<UploadRequest>()

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = labelText ?: id

    override suspend fun connection(): DestinationConnection = connectionState

    override suspend fun upload(request: UploadRequest): UploadResult {
        requests += request
        return if (results.size > 1) results.removeAt(0) else results.first()
    }
}

/** Records what the queue asked of WorkManager, without WorkManager. */
class RecordingScheduler : UploadScheduler {
    val scheduled = mutableListOf<Pair<UploadJob, Boolean>>()
    val delayed = mutableListOf<Pair<UploadJob, Long>>()
    val cancelled = mutableListOf<Long>()

    override suspend fun schedule(job: UploadJob, replace: Boolean) {
        scheduled += job to replace
    }

    override suspend fun scheduleAfter(job: UploadJob, delayMillis: Long) {
        delayed += job to delayMillis
    }

    override fun cancel(id: Long) {
        cancelled += id
    }
}

/** A document with a fixed identity and update time, so a test controls the revision it produces. */
fun document(id: String = "doc-1", title: String = "Invoice March", updated: Long = 1_000L): Document = Document(
    id = DocumentId(id),
    title = title,
    docType = app.openscanner.core.model.DocumentType.RECEIPT,
    createdAt = Instant.fromEpochMilliseconds(0),
    updatedAt = Instant.fromEpochMilliseconds(updated),
)

val PDF: ExportFormat = ExportFormat.PDF

/** The library's folders over an empty in-memory store: none, which is what a settings test that does not choose one wants. */
fun noFolders(): FolderRepository {
    val store = FakeDocumentStore()
    return FolderRepository(store.folders, store.documents, TestDispatchers(eager = true))
}
