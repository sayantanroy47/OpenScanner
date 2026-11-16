// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ComicToPdf
import app.openscanner.core.domain.convert.ConversionException
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.FlowSource
import app.openscanner.core.domain.convert.FlowToPdf
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.ImagesToPdfOptions
import app.openscanner.core.domain.convert.XpsToPdf
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.navigation.FlowKind
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowMargin
import app.openscanner.engine.flow.FlowPaper
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI

/** What the flowed-text screen shows. */
data class FlowToPdfUiState(
    /** The kind of input this screen takes, from the tool that opened it. */
    val kind: FlowKind = FlowKind.PLAIN_TEXT,
    /** How many pictures of a web page were left out because they are on another site, once [phase] is Done (A5-013). */
    val picturesSkipped: Int = 0,
    /** The file the person chose, copied into the app. Null until one is chosen, and always null for a web page. */
    val source: StagedFile? = null,
    /** The address of a web page, as typed. */
    val url: String = "",
    val layout: FlowLayout = FlowLayout(),
    /** The page size of a comic: its own pictures' size, or one of the two papers. */
    val comicPageSize: ImagePageSize = ImagePageSize.ORIGINAL,
    val phase: ConvertPhase = ConvertPhase.Choosing,
) {
    /** True when the screen has what it needs to make the PDF. */
    val canCreate: Boolean
        get() = if (kind == FlowKind.WEB) url.isNotBlank() else source != null
}

/** Everything the flowed-text screen can ask for. */
sealed interface FlowToPdfAction {
    /** Shows the screen for [kind]. A different kind clears what was chosen for the last one. */
    data class Open(val kind: FlowKind) : FlowToPdfAction

    data class Picked(val uri: Uri) : FlowToPdfAction

    data class SetUrl(val text: String) : FlowToPdfAction

    data class SetPaper(val paper: FlowPaper) : FlowToPdfAction

    data class SetMargin(val margin: FlowMargin) : FlowToPdfAction

    data class SetFontSize(val sizePt: Float) : FlowToPdfAction

    data class SetComicPageSize(val size: ImagePageSize) : FlowToPdfAction

    data object Create : FlowToPdfAction

    /** Stops the PDF being made: nothing is added to the library, and the chosen file stays chosen. */
    data object Stop : FlowToPdfAction

    /** Back to choosing, after a failure or a finished PDF. */
    data object Reset : FlowToPdfAction
}

/**
 * The flowed-text tools (FR-CNV-011): a text, Markdown, HTML, EPUB, FB2, comic or web page in, one PDF added to the library.
 *
 * The file is copied when it is picked, and the conversion runs on a background dispatcher. The PDF is queued as an import, so the library
 * gets it the same way it gets any PDF. A web page is fetched only when the person taps to make the PDF, which is the approval the egress
 * client needs. Nothing here navigates or touches the screen.
 */
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class FlowToPdfViewModel
    @Inject
    constructor(
        private val picks: PickedFiles,
        private val flow: FlowToPdf,
        private val comic: ComicToPdf,
        private val xps: XpsToPdf,
        private val workspace: ConversionWorkspace,
        private val queue: ImportQueue,
        private val dispatchers: AppDispatchers,
    ) : ViewModel() {
        private val state = MutableStateFlow(FlowToPdfUiState())

        val uiState: StateFlow<FlowToPdfUiState> = state.asStateFlow()

        fun onAction(action: FlowToPdfAction) {
            when (action) {
                is FlowToPdfAction.Open -> open(action.kind)
                is FlowToPdfAction.Picked -> pick(action.uri)
                is FlowToPdfAction.SetUrl -> state.update { it.copy(url = action.text) }
                is FlowToPdfAction.SetPaper -> layout { it.copy(paper = action.paper) }
                is FlowToPdfAction.SetMargin -> layout { it.copy(margin = action.margin) }
                is FlowToPdfAction.SetFontSize -> layout { it.copy(fontSizePt = action.sizePt) }
                is FlowToPdfAction.SetComicPageSize -> state.update { it.copy(comicPageSize = action.size) }
                FlowToPdfAction.Create -> create()
                FlowToPdfAction.Stop -> if (state.value.phase == ConvertPhase.Working) work?.cancel()
                FlowToPdfAction.Reset -> state.update { it.copy(phase = ConvertPhase.Choosing) }
            }
        }

        private fun open(kind: FlowKind) {
            val current = state.value
            if (current.kind == kind) return
            val previous = current.source
            state.value = FlowToPdfUiState(kind = kind)
            // A conversion that is still reading its source owns that file: it is deleted when the conversion succeeds, not here.
            if (previous != null && current.phase != ConvertPhase.Working) viewModelScope.launch(dispatchers.io) { previous.file.delete() }
        }

        private fun layout(change: (FlowLayout) -> FlowLayout) {
            state.update { it.copy(layout = change(it.layout)) }
        }

        private fun pick(uri: Uri) {
            // The file a running conversion reads must not be swapped out from under it.
            if (state.value.phase == ConvertPhase.Working) return
            viewModelScope.launch {
                val staged = picks.copy(listOf(uri)).firstOrNull()
                if (staged == null) {
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE)) }
                    return@launch
                }
                // The file replaced is read after the copy, in the same step that installs the new one, so two picks in a row
                // each delete the file the other one replaced rather than the same old file.
                val previous = state.getAndUpdate { it.copy(source = staged, phase = ConvertPhase.Choosing) }.source
                if (previous != null) withContext(dispatchers.io) { previous.file.delete() }
            }
        }

        /** The PDF being made, so [FlowToPdfAction.Stop] can stop it. */
        private var work: Job? = null

        private fun create() {
            val current = state.value
            if (!current.canCreate || current.phase == ConvertPhase.Working) return
            state.update { it.copy(phase = ConvertPhase.Working) }
            work = viewModelScope.launch {
                val destination = workspace.newFile("pdf")
                try {
                    val title = titleOf(current)
                    var picturesSkipped = 0
                    val path = when (current.kind) {
                        FlowKind.COMIC -> {
                            val source = current.source ?: throw ConversionException(ConversionFailure.UNREADABLE_FILE)
                            comic.convert(source.file, title, ImagesToPdfOptions(pageSize = current.comicPageSize), destination).path
                        }

                        FlowKind.XPS -> {
                            val source = current.source ?: throw ConversionException(ConversionFailure.UNREADABLE_FILE)
                            xps.convert(source.file, title, destination).path
                        }

                        else -> {
                            flow.convert(sourceOf(current), current.layout, destination).let { made ->
                                picturesSkipped = made.picturesSkipped
                                made.path
                            }
                        }
                    }
                    // From here the PDF is the library's: a stop that arrives now must not take the file from under the queued import.
                    withContext(NonCancellable) {
                        val queued = queue.enqueue(
                            ImportRequest(
                                files = listOf(StagedFile(File(path), "$title.pdf")),
                                title = title,
                            ),
                        )
                        if (queued == null) {
                            // Nothing will ever read the PDF now, so its copy in the workspace is removed rather than left behind.
                            withContext(dispatchers.io) { File(path).delete() }
                            state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.QUEUE_FAILED)) }
                        } else {
                            withContext(dispatchers.io) { current.source?.file?.delete() }
                            state.update { it.copy(phase = ConvertPhase.Done, picturesSkipped = picturesSkipped) }
                        }
                    }
                } catch (failure: ConversionException) {
                    // A PDF half made before the failure is removed from the workspace: nothing reads it again.
                    withContext(NonCancellable + dispatchers.io) { destination.delete() }
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    // Stopped before the PDF was queued: a PDF that was already in place is removed, and the source stays chosen.
                    withContext(NonCancellable + dispatchers.io) { destination.delete() }
                    state.update { if (it.phase == ConvertPhase.Working) it.copy(phase = ConvertPhase.Cancelled) else it }
                    throw cancelled
                } catch (memory: OutOfMemoryError) {
                    // A comic or a page set too large for memory is too large to convert; an Error is not an Exception, so it is named here.
                    withContext(NonCancellable + dispatchers.io) { destination.delete() }
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.ARCHIVE_TOO_LARGE)) }
                } catch (unexpected: Exception) {
                    // Anything else must not leave the screen on Working: it is reported as a failed write.
                    withContext(NonCancellable + dispatchers.io) { destination.delete() }
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.WRITE_FAILED)) }
                }
            }
        }

        /** The source the conversion reads, for a text, book or web kind. */
        private fun sourceOf(current: FlowToPdfUiState): FlowSource {
            if (current.kind == FlowKind.WEB) return FlowSource.Web(webAddress(current.url))
            val file = current.source?.file ?: throw ConversionException(ConversionFailure.UNREADABLE_FILE)
            return when (current.kind) {
                FlowKind.PLAIN_TEXT -> FlowSource.PlainText(file)
                FlowKind.MARKDOWN -> FlowSource.Markdown(file)
                FlowKind.HTML -> FlowSource.Html(file)
                FlowKind.EPUB -> FlowSource.Epub(file)
                FlowKind.FB2 -> FlowSource.Fb2(file)
                FlowKind.MOBI -> FlowSource.Mobi(file)
                FlowKind.WEB, FlowKind.COMIC, FlowKind.XPS -> throw ConversionException(ConversionFailure.UNREADABLE_FILE)
            }
        }

        /**
         * The address to fetch, as typed: an address typed without its scheme ("example.com/page", as a browser takes it) is read as https,
         * which is the only scheme fetched. It was sent as typed, refused as not https, and the person was told the page could not be fetched.
         */
        private fun webAddress(typed: String): String = typed.trim().let { if (it.contains("://")) it else "https://$it" }

        /** The PDF's title: the file's name without its extension, or the web page's host. */
        private fun titleOf(current: FlowToPdfUiState): String {
            if (current.kind == FlowKind.WEB) {
                // An address typed without its scheme has no host to read, so the scheme is added before it is parsed.
                val address = webAddress(current.url)
                val host = runCatching { URI(address).host }.getOrNull()
                return host?.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE
            }
            val name = current.source?.displayName.orEmpty()
            return name.substringBeforeLast('.').ifBlank { DEFAULT_TITLE }
        }

        private companion object {
            const val DEFAULT_TITLE = "Document"
        }
    }
