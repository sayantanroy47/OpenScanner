// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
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
import app.openscanner.feature.document.impl.DocumentViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** What the proactive section says once after an action, for the screen to show. */
enum class ProactiveNotice {
    REMINDER_SET,
    REMINDER_TAKEN_BACK,
    REMINDER_TOO_LATE,
    LINKED,
    UNLINKED,
}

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

    data object StartLinking : ProactiveAction

    data object StopLinking : ProactiveAction

    /** Links this document to [target], as [kind] of it. */
    data class Link(val target: DocumentId, val kind: LinkKind) : ProactiveAction

    /** Removes every link between this document and [target], in either direction. */
    data class Unlink(val target: DocumentId) : ProactiveAction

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
    )

    /** What the text says and what the document is related to, worked out whenever the pages or the links change. */
    private data class Analysis(
        val entities: List<FoundEntity> = emptyList(),
        val report: DocumentReport = DocumentReport(PageSetReport.NONE, emptyList(), emptyList()),
        val chain: List<ChainStep> = emptyList(),
        val titles: Map<DocumentId, String> = emptyMap(),
    )

    private val screen = MutableStateFlow(Screen())

    /** Counts the link changes, so the analysis is worked out again after one (the chain depends on the links). */
    private val linkChanges = MutableStateFlow(0)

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
        analyse()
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
            pageSet = result.report.pageSet,
            duplicates = result.report.duplicates,
            related = result.report.related,
            chain = result.chain,
            titles = result.titles,
            linkChoices = if (local.linking) live.filter { it.id !in inChain && it.id != documentId } else emptyList(),
            linking = local.linking,
            notice = local.notice,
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
                viewModelScope.launch { confirm(action.confirmation) }
            }

            is ProactiveAction.TakeBackReminder -> {
                viewModelScope.launch {
                    reminders.cancel(action.confirmation, action.due, now())
                    screen.update { it.copy(notice = ProactiveNotice.REMINDER_TAKEN_BACK) }
                }
            }

            is ProactiveAction.DismissDue -> {
                viewModelScope.launch {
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
                viewModelScope.launch { confirmAction(action.confirmation) }
            }

            is ProactiveAction.TakeBackActionReminder -> {
                viewModelScope.launch {
                    reminders.cancelAction(action.confirmation, action.action, now())
                    screen.update { it.copy(notice = ProactiveNotice.REMINDER_TAKEN_BACK) }
                }
            }

            is ProactiveAction.DismissAction -> {
                viewModelScope.launch {
                    store.setActionState(action.action.id, DueState.DISMISSED, reminderAt = null, now = now())
                }
            }

            ProactiveAction.StartLinking -> {
                screen.update { it.copy(linking = true) }
            }

            ProactiveAction.StopLinking -> {
                screen.update { it.copy(linking = false) }
            }

            is ProactiveAction.Link -> {
                viewModelScope.launch {
                    if (action.target == documentId) return@launch
                    store.addLink(DocumentLink(from = documentId, to = action.target, kind = action.kind), now())
                    screen.update { it.copy(linking = false, notice = ProactiveNotice.LINKED) }
                    linkChanges.update { it + 1 }
                }
            }

            is ProactiveAction.Unlink -> {
                viewModelScope.launch {
                    store.removeLink(documentId, action.target)
                    store.removeLink(action.target, documentId)
                    screen.update { it.copy(notice = ProactiveNotice.UNLINKED) }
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

    /** Reads every page's recognised text and works out what it says, and how the document is related. */
    private suspend fun analyse(): Analysis {
        val pages = repository.pages(documentId)
        val locale = Locale.getDefault()
        val today = LocalDate.now()
        val texts = pages.map { page -> ocr.readRecorded(page)?.text.orEmpty() }
        // The text work is CPU-bound and runs on the default pool, not on the main thread the analysis is started on.
        val entities = withContext(Dispatchers.Default) {
            texts.flatMapIndexed { index, text ->
                EntityFinder.find(text, pageIndex = index, locale = locale, today = today)
            }
        }
        val issuer = extracted.get(documentId).firstOrNull { it.field == MetadataField.ISSUER }?.value
        val report = withContext(Dispatchers.Default) { insights.report(documentId, texts, issuer) }
        val chain = insights.chainOf(documentId)
        val named = buildSet {
            report.related.forEach { add(it.documentId) }
            report.duplicates.forEach { add(it.documentId) }
            chain.forEach { add(it.documentId) }
        }
        val titles = named.mapNotNull { id -> repository.document(id)?.let { id to it.title } }.toMap()
        return Analysis(entities = entities, report = report, chain = chain, titles = titles)
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val ANALYSIS_SETTLE_MS = 500L
    }
}
