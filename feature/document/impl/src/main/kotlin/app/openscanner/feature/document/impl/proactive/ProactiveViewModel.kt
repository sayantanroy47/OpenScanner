// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.core.domain.proactive.ActionRecord
import app.openscanner.core.domain.proactive.ChainStep
import app.openscanner.core.domain.proactive.DocumentLink
import app.openscanner.core.domain.proactive.DocumentReport
import app.openscanner.core.domain.proactive.DueRecord
import app.openscanner.core.domain.proactive.DueState
import app.openscanner.core.domain.proactive.DuplicateMatch
import app.openscanner.core.domain.proactive.EntityFinder
import app.openscanner.core.domain.proactive.FoundEntity
import app.openscanner.core.domain.proactive.LinkKind
import app.openscanner.core.domain.proactive.PageSetReport
import app.openscanner.core.domain.proactive.ProactiveInsights
import app.openscanner.core.domain.proactive.ProactiveStore
import app.openscanner.core.domain.proactive.RelatedMatch
import app.openscanner.core.domain.proactive.ReminderPlan
import app.openscanner.core.domain.proactive.ReminderScheduler
import app.openscanner.core.domain.proactive.UserConfirmation
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.feature.document.impl.DocumentViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** What the proactive section says once after an action, for the screen to show. */
enum class ProactiveNotice {
    REMINDER_SET,
    REMINDER_TAKEN_BACK,
    REMINDER_TOO_LATE,
    LINKED,
}

/**
 * The links an Unlink took out, with the kinds they had, so the Undo the section offers puts back exactly these. [serial] tells one
 * unlink from the next, so the Undo is offered once per unlink.
 */
data class UnlinkUndo(val serial: Long, val links: List<DocumentLink>)

/**
 * What the document's proactive section shows (M6 6.3).
 *
 * [pendingReminder] is set when the person has pressed a reminder chip and is being asked to confirm it. Nothing is scheduled until
 * [ProactiveAction.ConfirmReminder] arrives with the confirmation the confirm button made.
 */
data class ProactiveUiState(
    /** The dates read from the text that are not dismissed, in date order. */
    val dueDates: List<DueRecord> = emptyList(),
    val pendingReminder: DueRecord? = null,
    /** The requests read from the text that are not dismissed, in the order they are on the pages (FR-AI-011). */
    val actions: List<ActionRecord> = emptyList(),
    /** The request whose reminder is being confirmed, if any. */
    val pendingAction: ActionRecord? = null,
    /** The phone numbers, e-mails, links, addresses, dates and amounts in the text, in reading order (FR-OCR-018). */
    val entities: List<FoundEntity> = emptyList(),
    /** Pages whose text has never been read, so there is nothing for the lists above to find on them (A3-021). */
    val unreadPages: Int = 0,
    /** Pages whose text was read from an earlier picture of the page, and is out of date, so it is not used (A3-021). */
    val stalePages: Int = 0,
    val pageSet: PageSetReport = PageSetReport.NONE,
    val duplicates: List<DuplicateMatch> = emptyList(),
    val related: List<RelatedMatch> = emptyList(),
    /** The chain of linked documents, starting with this one at depth 0. */
    val chain: List<ChainStep> = emptyList(),
    /** The title of each document the lists above name, for the rows. */
    val titles: Map<DocumentId, String> = emptyMap(),
    /** The live documents this one may be linked to: not this one, and not one already in its chain. */
    val linkChoices: List<Document> = emptyList(),
    /** True while the list of documents to link to is open. */
    val linking: Boolean = false,
    val notice: ProactiveNotice? = null,
    /** The links the last Unlink took out, for the section's Undo; null when there is none to undo. */
    val unlinked: UnlinkUndo? = null,
)

/** What the section's controls ask for. Each one is a tap the person made. */
sealed interface ProactiveAction {
    /** A reminder chip was pressed. The confirmation asks first; nothing is set yet. */
    data class AskReminder(val due: DueRecord) : ProactiveAction

    /** The confirmation was dismissed without setting anything. */
    data object CancelAskReminder : ProactiveAction

    /** The person confirmed the reminder. Only the confirm button creates the [confirmation] this carries. */
    data class ConfirmReminder(val confirmation: UserConfirmation) : ProactiveAction

    /** The person took a reminder back. */
    data class TakeBackReminder(val due: DueRecord, val confirmation: UserConfirmation) : ProactiveAction

    /** The person waved a suggested date away. It is not offered again. */
    data class DismissDue(val due: DueRecord) : ProactiveAction

    /** A request's reminder chip was pressed. The confirmation asks first; nothing is set yet. */
    data class AskActionReminder(val action: ActionRecord) : ProactiveAction

    data object CancelAskActionReminder : ProactiveAction

    /** The person confirmed a request's reminder with a tap. It fires at nine the next morning. */
    data class ConfirmActionReminder(val confirmation: UserConfirmation) : ProactiveAction

    data class TakeBackActionReminder(val action: ActionRecord, val confirmation: UserConfirmation) : ProactiveAction

    /** The person said a line is not a request. It is not offered again. */
    data class DismissAction(val action: ActionRecord) : ProactiveAction

    /** Puts back a date the person waved away, from the undo that follows the dismissal. */
    data class RestoreDue(val due: DueRecord) : ProactiveAction

    /** Puts back a request the person said was not one, from the undo that follows the dismissal. */
    data class RestoreAction(val action: ActionRecord) : ProactiveAction

    data object StartLinking : ProactiveAction

    data object StopLinking : ProactiveAction

    /** Links this document to [target], as [kind] of it. */
    data class Link(val target: DocumentId, val kind: LinkKind) : ProactiveAction

    /** Removes every link between this document and [target], in either direction. */
    data class Unlink(val target: DocumentId) : ProactiveAction

    /** Puts back the links an unlink took out, with their kinds (the Undo of that unlink). */
    data class RestoreLinks(val links: List<DocumentLink>) : ProactiveAction

    data object NoticeShown : ProactiveAction
}

/**
 * The document's proactive section (M6 6.3, FR-AI-011, FR-AI-015, FR-AI-016, FR-OCR-018).
 *
 * It shows what the pipeline kept, and it works out what the text says when the pages change: the things a person can act on,
 * the page-set warnings, the duplicates, the documents that are "See also", and the link chain. Its writes are the person's own
 * decisions: a dismissed date, a link. It never schedules a reminder by itself: the reminder path needs a [UserConfirmation],
 * which only the confirm button makes.
 *
 * Assisted like [DocumentViewModel]: the document id is a navigation argument, and it travels in the same `CreationExtras` slot.
 */
@AssistedInject
class ProactiveViewModel(
    @Assisted private val documentId: DocumentId,
    private val repository: DocumentRepository,
    private val ocr: OcrJob,
    private val extracted: ExtractedFieldRepository,
    private val store: ProactiveStore,
    private val insights: ProactiveInsights,
    private val reminders: ReminderScheduler,
    private val dispatchers: AppDispatchers,
) : ViewModel() {
    /** The factory that reads the document id from the extras. See [DocumentViewModel] for why the key is shared. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ProactiveViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ProactiveViewModel =
            create(extras.get(DocumentViewModel.DOCUMENT_ID) ?: error("ProactiveViewModel needs the document id"))

        fun create(@Assisted documentId: DocumentId): ProactiveViewModel
    }

    /** The screen's own state: what is being confirmed, whether links are being picked, and the last notice. */
    private data class Screen(
        val pending: DueRecord? = null,
        val pendingAction: ActionRecord? = null,
        val linking: Boolean = false,
        val notice: ProactiveNotice? = null,
        val unlinked: UnlinkUndo? = null,
    )

    /** What the text says and what the document is related to, worked out whenever the pages or the links change. */
    private data class Analysis(
        val entities: List<FoundEntity> = emptyList(),
        val report: DocumentReport = DocumentReport(PageSetReport.NONE, emptyList(), emptyList()),
        val chain: List<ChainStep> = emptyList(),
        val titles: Map<DocumentId, String> = emptyMap(),
        val unreadPages: Int = 0,
        val stalePages: Int = 0,
    )

    private val screen = MutableStateFlow(Screen())

    /**
     * Each page's recorded read, kept while its key is the same (A8b-023): a burst of writes reads the text of the pages that
     * changed, not of every page of the document.
     */
    private val readCache = ConcurrentHashMap<PageId, PageRead>()

    /** Counts the link changes, so the analysis is worked out again after one (the chain depends on the links). */
    private val linkChanges = MutableStateFlow(0)

    /** The number of unlinks made on this screen, so each one has its own serial for [UnlinkUndo]. */
    private var unlinkSerial = 0L

    /**
     * What the text says, worked out when the pages change or a link does. It is a `stateIn` flow, so it runs only while the section
     * is on screen and collecting [state]; a document that is never opened in its details costs nothing here.
     */
    private val analysis: StateFlow<Analysis> = combine(
        repository.observePages(documentId)
            // The pages are emitted on every write to them, a recipe edit or a render included. Only a change of what the text is
            // read from (the page's id and its render revision) is worth reading the text again, and a burst of writes is one read.
            .map { pages -> pages.map { it.id to it.renderRevision } }
            .distinctUntilChanged()
            .debounce(ANALYSIS_SETTLE_MS),
        linkChanges,
    ) { _, _ ->
        // This flow has no catcher above it: a failure here would end the app. The section then shows without the text's findings.
        try {
            analyse()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w(TAG, "analysis failed (${failure::class.simpleName})")
            Analysis()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = Analysis(),
    )

    /** Everything the section draws, as it changes. */
    val state: StateFlow<ProactiveUiState> = combine(
        store.observeDue(documentId),
        store.observeActions(documentId),
        screen,
        analysis,
        repository.observeLive(),
    ) { due, actions, local, result, live ->
        val inChain = result.chain.mapTo(HashSet()) { it.documentId }
        ProactiveUiState(
            dueDates = due.filter { it.state != DueState.DISMISSED }.sortedBy { it.date },
            pendingReminder = local.pending,
            actions = actions.filter { it.state != DueState.DISMISSED },
            pendingAction = local.pendingAction,
            entities = result.entities,
            unreadPages = result.unreadPages,
            stalePages = result.stalePages,
            pageSet = result.report.pageSet,
            duplicates = result.report.duplicates,
            related = result.report.related,
            chain = result.chain,
            titles = result.titles,
            linkChoices = if (local.linking) live.filter { it.id !in inChain && it.id != documentId } else emptyList(),
            linking = local.linking,
            notice = local.notice,
            unlinked = local.unlinked,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = ProactiveUiState(),
    )

    fun onAction(action: ProactiveAction) {
        when (action) {
            is ProactiveAction.AskReminder -> {
                screen.update { it.copy(pending = action.due) }
            }

            ProactiveAction.CancelAskReminder -> {
                screen.update { it.copy(pending = null) }
            }

            is ProactiveAction.ConfirmReminder -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") { confirm(action.confirmation) }
            }

            is ProactiveAction.TakeBackReminder -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    reminders.cancel(action.confirmation, action.due, now())
                    screen.update { it.copy(notice = ProactiveNotice.REMINDER_TAKEN_BACK) }
                }
            }

            is ProactiveAction.DismissDue -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    store.setDueState(action.due.id, DueState.DISMISSED, reminderAt = null, now = now())
                }
            }

            is ProactiveAction.AskActionReminder -> {
                screen.update { it.copy(pendingAction = action.action) }
            }

            ProactiveAction.CancelAskActionReminder -> {
                screen.update { it.copy(pendingAction = null) }
            }

            is ProactiveAction.ConfirmActionReminder -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") { confirmAction(action.confirmation) }
            }

            is ProactiveAction.TakeBackActionReminder -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    reminders.cancelAction(action.confirmation, action.action, now())
                    screen.update { it.copy(notice = ProactiveNotice.REMINDER_TAKEN_BACK) }
                }
            }

            is ProactiveAction.DismissAction -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    store.setActionState(action.action.id, DueState.DISMISSED, reminderAt = null, now = now())
                }
            }

            // The undo of a dismissal puts the line back in the state it had before it was waved away.
            is ProactiveAction.RestoreDue -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    store.setDueState(action.due.id, action.due.state, reminderAt = action.due.reminderAt, now = now())
                }
            }

            is ProactiveAction.RestoreAction -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    store.setActionState(action.action.id, action.action.state, reminderAt = action.action.reminderAt, now = now())
                }
            }

            ProactiveAction.StartLinking -> {
                screen.update { it.copy(linking = true) }
            }

            ProactiveAction.StopLinking -> {
                screen.update { it.copy(linking = false) }
            }

            is ProactiveAction.Link -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    if (action.target == documentId) return@launchSafely
                    store.addLink(DocumentLink(from = documentId, to = action.target, kind = action.kind), now())
                    screen.update { it.copy(linking = false, notice = ProactiveNotice.LINKED) }
                    linkChanges.update { it + 1 }
                }
            }

            is ProactiveAction.Unlink -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    // Read before they go, with their kinds, so the Undo puts back exactly these links.
                    val between = store.linksOf(documentId).filter { link ->
                        (link.from == documentId && link.to == action.target) || (link.from == action.target && link.to == documentId)
                    }
                    store.removeLink(documentId, action.target)
                    store.removeLink(action.target, documentId)
                    if (between.isNotEmpty()) {
                        val undo = UnlinkUndo(++unlinkSerial, between)
                        screen.update { it.copy(unlinked = undo) }
                    }
                    linkChanges.update { it + 1 }
                }
            }

            is ProactiveAction.RestoreLinks -> {
                viewModelScope.launchSafely("ProactiveViewModel.onAction") {
                    action.links.forEach { store.addLink(it, now()) }
                    screen.update { it.copy(unlinked = null) }
                    linkChanges.update { it + 1 }
                }
            }

            ProactiveAction.NoticeShown -> {
                screen.update { it.copy(notice = null) }
            }
        }
    }

    /** Sets the pending reminder when its time is still ahead. Only a confirmation reaches this. */
    private suspend fun confirm(confirmation: UserConfirmation) {
        val due = screen.value.pending ?: return
        val instant = now()
        val fireAt = ReminderPlan.fireAt(due.date, ZoneId.systemDefault(), instant)
        val set = fireAt != null && reminders.schedule(confirmation, due, fireAt, instant)
        screen.update {
            it.copy(
                pending = null,
                notice = if (set) ProactiveNotice.REMINDER_SET else ProactiveNotice.REMINDER_TOO_LATE,
            )
        }
    }

    /** Sets a request's reminder for nine the next morning. Only a confirmation reaches this. */
    private suspend fun confirmAction(confirmation: UserConfirmation) {
        val action = screen.value.pendingAction ?: return
        val instant = now()
        val fireAt = ReminderPlan.tomorrowAt(instant, ZoneId.systemDefault())
        val set = reminders.scheduleAction(confirmation, action, fireAt, instant)
        screen.update {
            it.copy(
                pendingAction = null,
                notice = if (set) ProactiveNotice.REMINDER_SET else ProactiveNotice.REMINDER_TOO_LATE,
            )
        }
    }

    /** Where a page's recorded text came from: its text file, its picture and the render revision (A8b-023). */
    private data class PageReadKey(val textStamp: Pair<Long, Long>, val picture: Long, val revision: String)

    /** A page's recorded read, and the size of its text file (zero when it was never read), kept while its key is the same. */
    private class PageRead(val key: PageReadKey, val read: OcrPageResult?, val textFileSize: Long)

    /** Reads every page's recognised text and works out what it says, and how the document is related. */
    private suspend fun analyse(): Analysis {
        val pages = repository.pages(documentId)
        val locale = Locale.getDefault()
        val today = LocalDate.now()
        val reads = pages.map { page -> readOf(page) }
        readCache.keys.retainAll(pages.mapTo(HashSet()) { it.id })
        val texts = reads.map { it.read?.text.orEmpty() }
        // A page with no text to use is either never read (no text file) or read from a picture that has changed since (a stale file).
        var unread = 0
        var stale = 0
        for (read in reads) {
            if (read.read != null) continue
            if (read.textFileSize == 0L) unread++ else stale++
        }
        // The text work is CPU-bound and runs on the default pool, not on the main thread the analysis is started on.
        val entities = withContext(dispatchers.default) {
            texts.flatMapIndexed { index, text ->
                EntityFinder.find(text, pageIndex = index, locale = locale, today = today)
            }
        }
        val issuer = extracted.get(documentId).firstOrNull { it.field == MetadataField.ISSUER }?.value
        val report = withContext(dispatchers.default) { insights.report(documentId, texts, issuer) }
        val chain = insights.chainOf(documentId)
        val named = buildSet {
            report.related.forEach { add(it.documentId) }
            report.duplicates.forEach { add(it.documentId) }
            chain.forEach { add(it.documentId) }
        }
        val titles = named.mapNotNull { id -> repository.document(id)?.let { id to it.title } }.toMap()
        return Analysis(
            entities = entities,
            report = report,
            chain = chain,
            titles = titles,
            unreadPages = unread,
            stalePages = stale,
        )
    }

    /**
     * The recorded read of [page], from the cache when its text file, its picture and its render revision are as they were when it
     * was last read (A8b-023). The file stamps are read on each analysis; the text itself only when one of them has moved.
     */
    private suspend fun readOf(page: Page): PageRead {
        val textStamp = ocr.resultStamp(page)
        val picture = withContext(dispatchers.io) { File(page.renderPath ?: page.originalPath).lastModified() }
        val key = PageReadKey(textStamp, picture, page.renderRevision)
        readCache[page.id]?.takeIf { it.key == key }?.let { return it }
        val fresh = PageRead(key, ocr.readRecorded(page), textStamp.second)
        readCache[page.id] = fresh
        return fresh
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        const val TAG = "ProactiveViewModel"
        const val STOP_TIMEOUT_MS = 5_000L
        const val ANALYSIS_SETTLE_MS = 500L
    }
}
