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
import kotlinx.coroutines.launch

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
) {
    /**
     * True when the card's contents must stay hidden: it is sensitive, the lock has not been passed on this visit, and there is a
     * lock to pass. With no lock set there is nothing to wait for, so the card is shown and its switch can clear the protection.
     */
    val locked: Boolean get() = document?.sensitive == true && !revealed && lockSet
}

/** What the person can do on a card. */
sealed interface CardAction {
    /** Asks for the app lock, so a sensitive card can be seen. */
    data object Unlock : CardAction

    /** Marks the card sensitive or ordinary. Turning the protection off needs the card unlocked first. */
    data object ToggleSensitive : CardAction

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

    val state: StateFlow<CardUiState> = combine(
        documents.observeDocument(documentId),
        revealed,
        lockSet,
        failed,
    ) { document, shown, locked, broken ->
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
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = CardUiState(),
    )

    init {
        // The shelf lists documents by the mode they were captured in. "Add to IDs & cards" may open a document captured in another mode,
        // so the card files it under the identity mode it was classified as, and it then appears on the shelf.
        viewModelScope.launch {
            val document = documents.observeDocument(documentId).first() ?: return@launch
            if (document.sourceMode in CARD_SOURCE_MODES) return@launch
            val mode = if (document.docType == DocumentType.PASSPORT) SourceMode.PASSPORT else SourceMode.ID_CARD
            documents.setSourceMode(documentId, mode)
        }
        viewModelScope.launch { lockSet.value = appLock.isLockSet() }
        viewModelScope.launch {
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

                    AppLockState.Unknown -> Unit
                }
            }
        }
    }

    fun onAction(action: CardAction) {
        when (action) {
            CardAction.Unlock -> viewModelScope.launch {
                if (!appLock.isLockSet()) {
                    lockSet.value = false
                    return@launch
                }
                awaitingUnlock.value = true
                appLock.lockNow()
            }

            CardAction.ToggleSensitive -> viewModelScope.launch {
                val document = state.value.document ?: return@launch
                if (!document.sensitive) {
                    if (!appLock.isLockSet()) {
                        lockSet.value = false
                        return@launch
                    }
                } else if (state.value.lockSet && !state.value.revealed) {
                    // With a lock set, a sensitive card can only be made ordinary after the lock has been passed.
                    return@launch
                }
                failed.value = !cards.setSensitive(document.id, !document.sensitive).isSuccess
            }

            CardAction.DismissError -> failed.value = false
        }
    }

    companion object {
        /** The extras key the card's document id travels under. */
        val CARD_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
