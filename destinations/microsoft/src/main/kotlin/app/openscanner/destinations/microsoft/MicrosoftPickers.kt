// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What a picker says when a listing or a choice did not work; the screen words it. */
enum class PickerMessage {
    /** The sign-in is gone: the person signs in again from Settings. */
    SIGN_IN,

    /** Sending to a cloud account is off in Settings, Privacy. */
    BLOCKED,

    /** Microsoft could not be reached, or refused the listing. */
    FAILED,

    /** A search found no site. */
    NO_SITES,

    /** The chosen site has no document library. */
    NO_LIBRARIES,

    /** The person's OneNote has no section to choose. */
    NO_SECTIONS,
}

/** The SharePoint picker's state: a search, the sites it found, and the libraries of the site the person opened. */
data class LibraryPickerState(
    val query: String = "",
    val loading: Boolean = false,
    val sites: List<MicrosoftPick> = emptyList(),
    val site: MicrosoftPick? = null,
    val libraries: List<MicrosoftPick> = emptyList(),
    /** The library uploads go to right now, shown until the person picks another. */
    val current: MicrosoftPick? = null,
    val message: PickerMessage? = null,
    /** Set once a library is chosen: the screen goes back. */
    val done: Boolean = false,
)

/** The OneNote picker's state: the person's sections, and the one uploads go to right now. */
data class SectionPickerState(
    val loading: Boolean = false,
    val sections: List<MicrosoftPick> = emptyList(),
    val current: MicrosoftPick? = null,
    val message: PickerMessage? = null,
    /** Set once a section is chosen, or the default is kept: the screen goes back. */
    val done: Boolean = false,
)

/**
 * The SharePoint library picker (FR-SND-009). Lists sites and their libraries; a choice is kept by [MicrosoftChoices].
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class SharePointLibraryViewModel(
    uploads: Set<UploadDestination>,
    vault: SecretVault,
    http: EgressHttp,
) : ViewModel() {
    // The destination's own account, so the picker's token refresh takes the same lock as an upload's. Two accounts over one vault each
    // rotate the refresh token, and the last write wins; a fresh account is only the fallback for a build without the destination.
    private val account = uploads.filterIsInstance<SharePointDestination>().firstOrNull()?.account
        ?: MicrosoftAccount(MicrosoftSignIn.SHAREPOINT, MicrosoftSettings.fromBuildConfig(), vault, http)

    private val _state = MutableStateFlow(LibraryPickerState(current = account.choices.sharePointLibrary()))
    val state: StateFlow<LibraryPickerState> = _state.asStateFlow()

    fun setQuery(query: String) = _state.update { it.copy(query = query) }

    fun search() {
        val query = _state.value.query.trim()
        if (query.isEmpty()) return
        viewModelScope.launchSafely("microsoft.picker.search") {
            _state.update { it.copy(loading = true, message = null, site = null, libraries = emptyList()) }
            val next = when (val listing = account.browser.sites(query)) {
                is Browse.Items -> if (listing.items.isEmpty()) {
                    PickerState(sites = emptyList(), message = PickerMessage.NO_SITES)
                } else {
                    PickerState(sites = listing.items, message = null)
                }

                is Browse.Stopped -> PickerState(sites = emptyList(), message = listing.result.toMessage())
            }
            _state.update { it.copy(loading = false, sites = next.sites, message = next.message) }
        }
    }

    fun openSite(site: MicrosoftPick) {
        viewModelScope.launchSafely("microsoft.picker.open") {
            _state.update { it.copy(loading = true, message = null, site = site, libraries = emptyList()) }
            val next = when (val listing = account.browser.libraries(site.id)) {
                is Browse.Items -> if (listing.items.isEmpty()) {
                    PickerState(sites = emptyList(), message = PickerMessage.NO_LIBRARIES)
                } else {
                    PickerState(sites = emptyList(), message = null, libraries = listing.items)
                }

                is Browse.Stopped -> PickerState(sites = emptyList(), message = listing.result.toMessage())
            }
            _state.update { it.copy(loading = false, libraries = next.libraries, message = next.message) }
        }
    }

    /** Back from a site's libraries to the search results. */
    fun showSites() = _state.update { it.copy(site = null, libraries = emptyList(), message = null) }

    /**
     * Chooses [library] of the open site. The name shown is `Site · Library`, so two sites' libraries of one name stay
     * apart.
     */
    fun choose(library: MicrosoftPick) {
        val site = _state.value.site ?: return
        val pick = MicrosoftPick(id = library.id, name = "${site.name} · ${library.name}")
        account.choices.chooseSharePointLibrary(pick)
        _state.update { it.copy(current = pick, done = true) }
    }

    private class PickerState(
        val sites: List<MicrosoftPick> = emptyList(),
        val libraries: List<MicrosoftPick> = emptyList(),
        val message: PickerMessage? = null,
    )
}

/**
 * The OneNote section picker (FR-SND-014). The default, the OpenScanner notebook's Scans section, is kept when the
 * person chooses none.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class OneNoteSectionViewModel(
    uploads: Set<UploadDestination>,
    vault: SecretVault,
    http: EgressHttp,
) : ViewModel() {
    // The destination's own account, for the same reason as the SharePoint picker: one lock over the refresh token.
    private val account = uploads.filterIsInstance<OneNoteDestination>().firstOrNull()?.account
        ?: MicrosoftAccount(MicrosoftSignIn.ONENOTE, MicrosoftSettings.fromBuildConfig(), vault, http)

    private val _state = MutableStateFlow(SectionPickerState(current = account.choices.oneNoteSection()))
    val state: StateFlow<SectionPickerState> = _state.asStateFlow()

    init {
        load()
    }

    private fun load() {
        viewModelScope.launchSafely("microsoft.picker.sections") {
            _state.update { it.copy(loading = true, message = null) }
            when (val listing = account.browser.sections()) {
                is Browse.Items -> _state.update {
                    it.copy(
                        loading = false,
                        sections = listing.items,
                        message = if (listing.items.isEmpty()) PickerMessage.NO_SECTIONS else null,
                    )
                }

                is Browse.Stopped -> _state.update {
                    it.copy(loading = false, sections = emptyList(), message = listing.result.toMessage())
                }
            }
        }
    }

    /** Chooses [section]: pages go there from now on. */
    fun choose(section: MicrosoftPick) {
        account.choices.chooseOneNoteSection(section)
        _state.update { it.copy(current = section, done = true) }
    }

    /** Goes back to the default, the OpenScanner notebook's Scans section. */
    fun useDefault() {
        account.choices.chooseOneNoteSection(null)
        _state.update { it.copy(current = null, done = true) }
    }
}

/** A failed listing or choice, as the picker words it. */
internal fun UploadResult.toMessage(): PickerMessage = when (this) {
    UploadResult.NeedsSignIn -> {
        PickerMessage.SIGN_IN
    }

    is UploadResult.Failed -> {
        if (reasonKey == MicrosoftReasons.EGRESS_BLOCKED) PickerMessage.BLOCKED else PickerMessage.FAILED
    }

    else -> {
        PickerMessage.FAILED
    }
}
