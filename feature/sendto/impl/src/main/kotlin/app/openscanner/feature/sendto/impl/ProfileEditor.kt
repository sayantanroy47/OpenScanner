// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.model.TrashKinds
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import app.openscanner.core.common.OsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A profile as the editor holds it while the person types. The password is held here only while the editor is open. */
data class ProfileDraft(
    val id: Long = 0,
    val name: String = "",
    /** The upload destination the profile sends to, or null until one is chosen. */
    val destinationId: String? = null,
    val subfolder: String = "",
    /** The export format, as `ExportFormat.id`. */
    val format: String = ExportFormat.PDF.id,
    val namingTemplate: String = "",
    /** A compression preset id, or null for none. */
    val compressionPresetId: String? = null,
    /** True when the profile already has a password saved in the vault. */
    val hasPassword: Boolean = false,
    /** The password the person has typed for this save, or empty to keep the saved one. */
    val password: String = "",
    /** True when the person removed the saved password. */
    val clearPassword: Boolean = false,
    val conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
)

/** What the person has to put right before a profile can be saved (FR-SND-008). */
enum class ProfileProblem {
    /** The profile has no name. */
    NAME,

    /** No destination is chosen, or the one chosen is no longer available. */
    DESTINATION,

    /** The subfolder has a part that is empty-looking, relative or unsafe. */
    SUBFOLDER,

    /** The naming template has an unclosed brace. */
    TEMPLATE,

    /** The password is longer than a PDF password may be. */
    PASSWORD,
}

/** The profile editor's state. */
data class ProfileEditorState(
    /** False until the profile has been read, so the form is not shown empty while it loads. */
    val loaded: Boolean = false,
    /** True for a profile not yet saved. */
    val isNew: Boolean = true,
    val draft: ProfileDraft = ProfileDraft(),
    /** The draft as it was read, or as a new profile starts; what [dirty] compares the draft with. */
    val original: ProfileDraft = ProfileDraft(),
    /** The upload destinations this build offers and the policy allows: the only ones a profile may send to. */
    val destinations: List<UploadDestination> = emptyList(),
    /** The single-file formats a profile may write, the same ones a send writes. */
    val formats: List<ExportFormat> = DestinationsSettingsViewModel.SEND_FORMATS,
    /** What is wrong with the draft. Shown once the person has tried to save, and live after that. */
    val problems: Set<ProfileProblem> = emptySet(),
    /** True after a save was attempted, so the problems are shown as the person types. */
    val submitted: Boolean = false,
    /** True from the moment a save starts until the screen closes, so a second tap while it runs saves nothing. */
    val saving: Boolean = false,
    /** True once the profile is saved or deleted, and the screen should close. */
    val done: Boolean = false,
    /** True when the last save could not be written; the form is open again, so the person can save once more. */
    val saveFailed: Boolean = false,
    /** The profile just deleted to Trash and its name, for the Undo the screen offers as it closes; null otherwise. */
    val trashed: Pair<TrashItemId, String>? = null,
    /**
     * True when the profile says it has a password but the app's secure store holds none, as after a restore from a backup
     * (X3-007): the screen asks for the password again instead of saying one is saved.
     */
    val passwordLost: Boolean = false,
) {
    /** True when the person has changed something the screen would lose by closing: the editor asks before it discards it. */
    val dirty: Boolean get() = loaded && !done && draft != original
}

/**
 * The profile editor (M7 phase 7.1, FR-SND-008): one profile's choices, checked before it is saved.
 *
 * The destination list is the one the share sheet offers, so a profile can never name a destination the person cannot send to. A
 * password is taken only for a PDF. A profile switched to another format keeps its saved password unused (A10b-101), so switching
 * back to PDF protects the files again instead of quietly sending them open; only Remove deletes it.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ProfileEditorViewModel(
    private val uploads: Set<UploadDestination>,
    private val policy: DestinationPolicy,
    private val profiles: ProfileStore,
    /** The one Trash (Milestone R D3): a deleted profile waits there for 30 days. */
    private val trash: TrashRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(ProfileEditorState())
    val state: StateFlow<ProfileEditorState> = _state.asStateFlow()

    /** Reads profile [profileId], or starts a new one when it is null or no longer exists. Runs once per editor. */
    fun load(profileId: Long?) {
        if (_state.value.loaded) return
        viewModelScope.launchSafely("ProfileEditor.load") {
            val existing = profileId?.let { profiles.get(it) }
            val destinations = uploads.filter { it.isOffered() && policy.allows(it.id) }.sortedBy { it.order }
            val start = existing?.let { draftOf(it) } ?: ProfileDraft(destinationId = destinations.firstOrNull()?.id)
            // A vault that cannot be read is treated as holding nothing: the person is asked again rather than told it is saved.
            val lost = existing != null && runCatching { profiles.passwordLost(existing) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(true)
            _state.value = ProfileEditorState(
                loaded = true,
                isNew = existing == null,
                draft = start,
                original = start,
                destinations = destinations,
                passwordLost = existing?.hasPassword == true && lost,
            )
        }
    }

    /**
     * Puts back a draft the screen kept in its saved state, after the process was ended while the editor was open. Only the screen calls
     * it, and only while nothing has been typed into this ViewModel yet.
     */
    fun restoreDraft(draft: ProfileDraft) {
        _state.update { it.copy(draft = draft) }
    }

    fun setName(value: String) = edit { it.copy(name = value) }

    fun setDestination(destinationId: String) = edit { it.copy(destinationId = destinationId) }

    fun setSubfolder(value: String) = edit { it.copy(subfolder = value) }

    /** Chooses a format. A compression preset that does not make that format is dropped, so the profile never asks for one. */
    fun setFormat(formatId: String) = edit { draft ->
        val format = ExportFormat.fromId(formatId)
        draft.copy(
            format = format.id,
            compressionPresetId = draft.compressionPresetId?.takeIf { id -> ExportPresets.forFormat(format).any { it.id == id } },
        )
    }

    fun setNamingTemplate(value: String) = edit { it.copy(namingTemplate = value) }

    fun setCompression(presetId: String?) = edit { it.copy(compressionPresetId = presetId) }

    fun setPassword(value: String) = edit { it.copy(password = value, clearPassword = false) }

    /** Removes the saved password when the profile is saved. */
    fun removePassword() = edit { it.copy(password = "", clearPassword = true) }

    fun setConflict(choice: ConflictPolicy) = edit { it.copy(conflict = choice) }

    /** Saves the profile, or records what is wrong with it. */
    fun save() {
        val current = _state.value
        // A new profile has no id until it is written, so a second tap before the first write lands would write it again.
        if (current.saving) return
        val problems = problemsOf(current.draft, current.destinations)
        if (problems.isNotEmpty()) {
            _state.update { it.copy(submitted = true, problems = problems) }
            return
        }
        val draft = current.draft
        _state.update { it.copy(saving = true, saveFailed = false) }
        viewModelScope.launchSafely("ProfileEditor.save") {
            val format = ExportFormat.fromId(draft.format)
            val presetId = draft.compressionPresetId?.takeIf { id -> ExportPresets.forFormat(format).any { it.id == id } }
            val passwordChange = passwordChangeOf(draft, format)
            // A write that fails (the database or the password vault) leaves the form open with the words saying so, rather than
            // holding "saving" until the screen is left: the person can try again.
            val saved = try {
                profiles.save(
                    DestinationProfile(
                        id = draft.id,
                        name = draft.name.trim(),
                        destinationId = draft.destinationId.orEmpty(),
                        subfolder = draft.subfolder.trim().takeIf { it.isNotEmpty() },
                        format = format.id,
                        namingTemplate = draft.namingTemplate.trim().takeIf { it.isNotEmpty() },
                        compressionPresetId = presetId,
                        hasPassword = draft.hasPassword,
                        conflict = draft.conflict.name,
                        order = 0,
                        createdAt = 0,
                    ),
                    passwordChange,
                )
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                OsLog.w("ProfileEditor", "the profile could not be saved: ${failed::class.simpleName}")
                false
            }
            _state.update { if (saved) it.copy(done = true) else it.copy(saving = false, saveFailed = true) }
        }
    }

    /**
     * Deletes the profile to Trash at once (Y1 + Y2), and the screen closes with Undo. Its password stays in the vault until
     * Trash lets the profile go. A profile not yet saved has nothing to delete.
     */
    fun delete() {
        val id = _state.value.draft.id
        if (id == 0L) return
        viewModelScope.launchSafely("ProfileEditor.delete") {
            val item = profiles.deleteToTrash(id, trash)
            _state.update { it.copy(done = true, trashed = item?.let { went -> went.id to went.title }) }
        }
    }

    /** The snackbar's Undo: a plain suspend call, so it still puts the profile back after the editor has closed. */
    suspend fun putBack(item: TrashItemId): Boolean = trash.putBack(item)

    private fun edit(change: (ProfileDraft) -> ProfileDraft) {
        _state.update { current ->
            val draft = change(current.draft)
            current.copy(
                draft = draft,
                problems = if (current.submitted) problemsOf(draft, current.destinations) else emptySet(),
            )
        }
    }

    private fun draftOf(profile: DestinationProfile) = ProfileDraft(
        id = profile.id,
        name = profile.name,
        destinationId = profile.destinationId,
        subfolder = profile.subfolder.orEmpty(),
        format = profile.format,
        namingTemplate = profile.namingTemplate.orEmpty(),
        compressionPresetId = profile.compressionPresetId,
        hasPassword = profile.hasPassword,
        conflict = ProfileStore.conflictOf(profile),
    )

    companion object {
        /** Characters a folder name may not carry at a document provider. */
        private const val INVALID_NAME_CHARS = "\\:*?\"<>|"

        /** What is wrong with [draft], given the destinations the person may choose from. */
        fun problemsOf(draft: ProfileDraft, destinations: List<UploadDestination>): Set<ProfileProblem> {
            val problems = mutableSetOf<ProfileProblem>()
            if (draft.name.isBlank()) problems += ProfileProblem.NAME
            if (destinations.none { it.id == draft.destinationId }) problems += ProfileProblem.DESTINATION
            if (!subfolderIsSafe(draft.subfolder)) problems += ProfileProblem.SUBFOLDER
            if (!templateIsClosed(draft.namingTemplate)) problems += ProfileProblem.TEMPLATE
            val pdf = ExportFormat.fromId(draft.format) == ExportFormat.PDF
            if (pdf && draft.password.isNotEmpty() && PdfPasswords.problem(draft.password, draft.password) != null) {
                problems += ProfileProblem.PASSWORD
            }
            return problems
        }

        /** A subfolder is folders separated by a slash; none may be a dot-segment or carry a character a folder name may not. */
        fun subfolderIsSafe(value: String): Boolean = value.split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .all { part -> part != "." && part != ".." && part.none { it in INVALID_NAME_CHARS } }

        /**
         * What a save does to the saved password (A10b-101). Only a PDF is protected, but a profile switched to another format keeps
         * its password, unused, so switching back to PDF protects again; a password is removed only when the person removed it. A new
         * password is taken only for a PDF, the one format whose field is shown and checked.
         */
        fun passwordChangeOf(draft: ProfileDraft, format: ExportFormat): PasswordChange = when {
            draft.clearPassword -> if (draft.hasPassword) PasswordChange.Clear else PasswordChange.Keep
            format == ExportFormat.PDF && draft.password.isNotEmpty() -> PasswordChange.Set(draft.password)
            else -> PasswordChange.Keep
        }

        /** The braces of a naming template come in pairs. The tokens themselves are left to the name, which keeps an unknown one as typed. */
        fun templateIsClosed(value: String): Boolean = value.isBlank() || value.count { it == '{' } == value.count { it == '}' }
    }
}

/**
 * Destination profiles in Trash (Milestone R D3). Put back returns the profile under its own id, so a rule or a queued send
 * that names it works again; Delete forever removes its password from the vault.
 */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class ProfileTrashHandler(private val profiles: ProfileStore) : TrashKindHandler {
    override val kind: String = TrashKinds.DESTINATION_PROFILE
    override val labelRes: Int = R.string.os_feature_sendto_impl_trash_kind_profile

    override suspend fun putBack(item: TrashItem): Boolean = profiles.putBack(item)

    override suspend fun deleteForever(item: TrashItem) {
        profiles.deleteForever(item)
    }
}
