// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.data.card.CardRepository
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.CARD_SOURCE_MODES
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import app.openscanner.engine.barcode.BarcodeEncoder
import app.openscanner.engine.barcode.BarcodeGrid
import app.openscanner.engine.barcode.EncodableFormat
import app.openscanner.feature.applock.api.AppLock
import app.openscanner.feature.applock.api.AppLockState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn

/**
 * What one card's screen shows.
 *
 * [code] is the card's barcode drawn for a scanner, or null when the card has no code or the code cannot be drawn; the text is then
 * shown instead. [locked] is true while a sensitive card waits for the lock. [lockSet] is false when the person has no app lock, so a
 * sensitive card cannot be protected and the screen says so.
 */
data class CardUiState(
    val loaded: Boolean = false,
    val document: Document? = null,
    val revealed: Boolean = false,
    val lockSet: Boolean = true,
    val code: Pair<EncodableFormat, BarcodeGrid>? = null,
    val codeText: String? = null,
    val failed: Boolean = false,
    /** The card taken off the shelf last, which the snackbar's Undo puts back on it (A9c-018); null when none was. */
    val removed: CardRemoval? = null,
) {
    /**
     * True when the card's contents must stay hidden: it is sensitive, the lock has not been passed on this visit, and there is a
     * lock to pass. With no lock set there is nothing to wait for, so the card is shown and its switch can clear the protection.
     */
    val locked: Boolean get() = document?.sensitive == true && !revealed && lockSet
}

/**
 * A card taken off the IDs & Cards shelf: the document stays in the library, and [previousMode] is the mode it was on, which the Undo
 * sets back (A9c-018).
 */
data class CardRemoval(val documentId: DocumentId, val previousMode: SourceMode)

/** What the person can do on a card. */
sealed interface CardAction {
    /** Asks for the app lock, so a sensitive card can be seen. */
    data object Unlock : CardAction

    /** Marks the card sensitive or ordinary. Turning the protection off needs the card unlocked first. */
    data object ToggleSensitive : CardAction

    /**
     * Takes the card off the IDs & Cards shelf. The document is not deleted: it becomes an ordinary document in the library, and the
     * shelf no longer lists it (A9c-018).
     */
    data object RemoveFromShelf : CardAction

    data object DismissError : CardAction
}

/**
 * One card (M2 6.6, FR-LIB-016): its barcode, its picture and its sensitive lock.
 *
 * **The lock is the app lock (FR-SEC-004), not a second password.** A sensitive card is unlocked by locking the app now and waiting
 * for the person to pass the lock the app already has (PIN or strong biometric). Only a change from locked to open *after* that request
 * reveals the card, so a lock that was already open reveals nothing. The card hides again when the app locks itself later (on
 * the timeout, or when it goes to the background).
 *
 * A sensitive card cannot be made without a lock set up: the switch says so and does nothing. A card that is sensitive and whose lock was
 * later turned off is shown plainly, because nothing is left that could ask for the lock; the shelf says that in the card's subtitle.
 */
@AssistedInject
class CardViewModel(
    @Assisted private val documentId: DocumentId,
    private val documents: DocumentRepository,
    private val cards: CardRepository,
    private val appLock: AppLock,
) : ViewModel() {
    /** The extras key the card's id travels under. The factory and the screen share it, so a second literal could not drift. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(CardViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): CardViewModel =
            create(extras.get(CARD_ID) ?: error("CardViewModel needs $CARD_ID"))

        fun create(@Assisted documentId: DocumentId): CardViewModel
    }

    private val awaitingUnlock = MutableStateFlow(false)
    private val revealed = MutableStateFlow(false)
    private val lockSet = MutableStateFlow(true)
    private val failed = MutableStateFlow(false)
    private val removed = MutableStateFlow<CardRemoval?>(null)

    val state: StateFlow<CardUiState> = combine(
        documents.observeDocument(documentId),
        revealed,
        lockSet,
        failed,
        removed,
    ) { document, shown, locked, broken, gone ->
        val text = document?.barcode?.takeIf { it.isNotBlank() }
        // The symbology the reader reported when the code was read is used when this build can draw it (schema 21).
        val symbology = BarcodeEncoder.symbologyNamed(document?.barcodeFormat)
        val code = text?.let { BarcodeEncoder.encodeAuto(it, symbology) }
        CardUiState(
            loaded = true,
            document = document,
            revealed = shown,
            lockSet = locked,
            code = code,
            codeText = text,
            failed = broken,
            removed = gone,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = CardUiState(),
    )

    init {
        // The shelf lists documents by the mode they were captured in. "Add to IDs & cards" may open a document captured in another mode,
        // so the card files it under the identity mode it was classified as, and it then appears on the shelf.
        guardedLaunch(onFailed = { failed.value = true }) {
            val document = documents.observeDocument(documentId).first() ?: return@guardedLaunch
            if (document.sourceMode in CARD_SOURCE_MODES) return@guardedLaunch
            val mode = if (document.docType == DocumentType.PASSPORT) SourceMode.PASSPORT else SourceMode.ID_CARD
            failed.value = !documents.setSourceMode(documentId, mode).isSuccess
        }
        // Reading the lock state or watching it cannot fail the screen: a card that cannot read it keeps the defaults.
        guardedLaunch { lockSet.value = appLock.isLockSet() }
        guardedLaunch {
            var sawLock = false
            appLock.state.collect { lock ->
                when (lock) {
                    is AppLockState.Locked -> {
                        if (awaitingUnlock.value) sawLock = true else revealed.value = false
                    }

                    AppLockState.Open -> {
                        if (awaitingUnlock.value && sawLock) {
                            awaitingUnlock.value = false
                            sawLock = false
                            revealed.value = true
                        }
                    }

                    AppLockState.Unknown -> {
                        Unit
                    }
                }
            }
        }
    }

    fun onAction(action: CardAction) {
        when (action) {
            CardAction.Unlock -> guardedLaunch(onFailed = {
                awaitingUnlock.value = false
                failed.value = true
            }) {
                if (!appLock.isLockSet()) {
                    lockSet.value = false
                    return@guardedLaunch
                }
                awaitingUnlock.value = true
                appLock.lockNow()
            }

            CardAction.ToggleSensitive -> guardedLaunch(onFailed = { failed.value = true }) {
                val document = state.value.document ?: return@guardedLaunch
                if (!document.sensitive) {
                    if (!appLock.isLockSet()) {
                        lockSet.value = false
                        return@guardedLaunch
                    }
                } else if (state.value.lockSet && !state.value.revealed) {
                    // With a lock set, a sensitive card can only be made ordinary after the lock has been passed.
                    return@guardedLaunch
                }
                failed.value = !cards.setSensitive(document.id, !document.sensitive).isSuccess
            }

            CardAction.RemoveFromShelf -> guardedLaunch(onFailed = { failed.value = true }) {
                val document = state.value.document ?: return@guardedLaunch
                val previous = document.sourceMode
                if (!documents.setSourceMode(document.id, SourceMode.DOCUMENT).isSuccess) {
                    failed.value = true
                    return@guardedLaunch
                }
                removed.value = CardRemoval(document.id, previous)
            }

            CardAction.DismissError -> failed.value = false
        }
    }

    /**
     * The Undo of a removal: the document goes back to the mode it was on. A plain suspend call, so it still puts the card back after
     * the screen has closed, the same as the Trash's Undo does.
     */
    suspend fun putBackOnShelf(removal: CardRemoval): Boolean = documents.setSourceMode(removal.documentId, removal.previousMode).isSuccess

    companion object {
        /** The extras key the card's document id travels under. */
        val CARD_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
