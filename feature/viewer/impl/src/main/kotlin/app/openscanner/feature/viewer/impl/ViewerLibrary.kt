// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.pdf.PdfPasswordRepository
import app.openscanner.core.data.pdf.PdfReadingRepository
import app.openscanner.core.data.pdf.PdfReadingState
import app.openscanner.core.data.pdf.PdfViewStateRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import app.openscanner.core.datastore.annotation.PenPresetSettings
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.annot.PdfColor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import java.io.File

/**
 * What the viewer needs from the library: a PDF document's title and file, how it was last shown and read (M3 3.1, 3.2), and the
 * colours and widths annotate mode last used (M3 3.3).
 *
 * An interface so the ViewModel can be tested without a database; [DocumentViewerLibrary] is the one implementation the app
 * uses. The passwords are keyed by [PdfPasswordRepository] keys, so a library document and an outside file are kept apart.
 */
interface ViewerLibrary {
    suspend fun title(id: DocumentId): String?

    /** The document itself, for the tools that apply to it (phase 3.5 reachability); null when there is no such document. */
    suspend fun document(id: DocumentId): Document?

    /** The PDF file of the document, or null when there is none to read. */
    suspend fun pdfFile(id: DocumentId): File?

    /** Keeps a version of the document's file before a change to it, named for [tool] (FR-LIB-012). False when none could be kept. */
    suspend fun snapshotBeforeChange(id: DocumentId, tool: String): Boolean

    suspend fun viewMode(id: DocumentId): PdfViewMode

    suspend fun setViewMode(id: DocumentId, mode: PdfViewMode)

    /** Keeps a copy of the PDF as it is now, as a version, before it is edited (FR-VWR-014). False when it could not be kept. */
    suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean

    /** A working copy of the PDF to edit, or null when there is none. The original is not touched by editing the copy. */
    suspend fun editCopy(id: DocumentId): File?

    /**
     * Replaces the PDF with [edited], atomically, and records its new page count and size (FR-VWR-014). False when it failed; the
     * original is kept then. [edited] is consumed on success.
     */
    suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean

    /** Removes a working copy that will not be used. */
    suspend fun discardEditCopy(copy: File)

    /** Trim margins on or off for the document, remembered with its view (FR-VWR-012). */
    suspend fun trimMargins(id: DocumentId): Boolean

    suspend fun setTrimMargins(id: DocumentId, trim: Boolean)

    /** One value each time the document's file is written over, so the viewer reads the pages again (M3 3.4, FR-SIG-004). */
    fun fileChanges(id: DocumentId): Flow<Unit>

    /** How the document was last read: its theme, the place it was left at and the keep-awake switch. */
    suspend fun reading(id: DocumentId): PdfReadingState

    suspend fun setTheme(id: DocumentId, theme: PdfReadingTheme)

    suspend fun setKeepAwake(id: DocumentId, keepAwake: Boolean)

    suspend fun savePosition(id: DocumentId, position: PdfReadingPosition)

    /** The password remembered under [key], or null when none is. */
    suspend fun rememberedPassword(key: String): String?

    suspend fun rememberPassword(key: String, password: String)

    suspend fun forgetPassword(key: String)

    /** The colours and widths annotate mode used last, or the starting palette when there are none. */
    suspend fun annotationStyles(): RecentStyles

    suspend fun saveAnnotationStyles(styles: RecentStyles)
}

@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class DocumentViewerLibrary(
    private val documents: DocumentRepository,
    private val viewStates: PdfViewStateRepository,
    private val changes: DocumentFileChanges,
    private val readings: PdfReadingRepository,
    private val passwords: PdfPasswordRepository,
    private val styleStore: TypedSettingsStore<AnnotationStyleSettings>,
) : ViewerLibrary {
    override suspend fun title(id: DocumentId): String? = documents.document(id)?.title

    override suspend fun document(id: DocumentId): Document? = documents.document(id)

    override suspend fun pdfFile(id: DocumentId): File? = documents.pdfFile(id)

    override suspend fun snapshotBeforeChange(id: DocumentId, tool: String): Boolean =
        documents.documentVersions.snapshotPdf(id.value, tool) != null

    override suspend fun viewMode(id: DocumentId): PdfViewMode = viewStates.viewMode(id)

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = viewStates.setViewMode(id, mode)

    override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean =
        documents.documentVersions.snapshotPdf(id.value, reason) != null

    override suspend fun editCopy(id: DocumentId): File? = documents.editCopy(id)

    override suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean =
        documents.replacePdfFile(id, edited, pageCount).isSuccess

    override suspend fun discardEditCopy(copy: File) {
        documents.discardEditCopy(copy)
    }

    override suspend fun trimMargins(id: DocumentId): Boolean = viewStates.trimMargins(id)

    override suspend fun setTrimMargins(id: DocumentId, trim: Boolean) = viewStates.setTrimMargins(id, trim)

    override fun fileChanges(id: DocumentId): Flow<Unit> = changes.changes(id)

    override suspend fun reading(id: DocumentId): PdfReadingState = readings.state(id)

    override suspend fun setTheme(id: DocumentId, theme: PdfReadingTheme) = readings.setTheme(id, theme)

    override suspend fun setKeepAwake(id: DocumentId, keepAwake: Boolean) = readings.setKeepAwake(id, keepAwake)

    override suspend fun savePosition(id: DocumentId, position: PdfReadingPosition) = readings.savePosition(id, position)

    override suspend fun rememberedPassword(key: String): String? = passwords.remembered(key)

    override suspend fun rememberPassword(key: String, password: String) = passwords.remember(key, password)

    override suspend fun forgetPassword(key: String) = passwords.forget(key)

    override suspend fun annotationStyles(): RecentStyles = styleStore.get().toRecentStyles()

    override suspend fun saveAnnotationStyles(styles: RecentStyles) = styleStore.set(styles.toSettings())
}

/** The settings as the annotate mode reads them: unreadable colours and widths are dropped, and an empty list gets the palette. */
internal fun AnnotationStyleSettings.toRecentStyles(): RecentStyles {
    val colors = this.colors.mapNotNull { colorFromHex(it) }.distinct().take(RecentStyles.MAX_COLORS)
    val widths = this.widths.filter { it > 0f && it.isFinite() }.distinct().take(RecentStyles.MAX_WIDTHS)
    val favourites = this.favourites.mapNotNull { presetFromSettings(it) }.distinct().take(RecentStyles.MAX_FAVOURITES)
    return RecentStyles(
        colors = colors.ifEmpty { RecentStyles.DEFAULT_COLORS },
        widths = widths.ifEmpty { RecentStyles.DEFAULT_WIDTHS },
        favourites = favourites,
        reviewer = RecentStyles().withReviewer(this.reviewer).reviewer,
    )
}

internal fun RecentStyles.toSettings(): AnnotationStyleSettings = AnnotationStyleSettings(
    colors = colors.map { hexOf(it) },
    widths = widths,
    favourites = favourites.map { presetToSettings(it) },
    reviewer = reviewer,
)

/** A saved preset as the viewer reads it: null when its tool, colour, width or opacity is not one the viewer can use. */
internal fun presetFromSettings(saved: PenPresetSettings): PenPreset? {
    val tool = runCatching { AnnotateTool.valueOf(saved.tool) }.getOrNull() ?: return null
    val color = colorFromHex(saved.color) ?: return null
    if (!(saved.width > 0f && saved.width.isFinite())) return null
    if (!(saved.opacity in 0f..1f)) return null
    val fill = saved.fill?.let { colorFromHex(it) ?: return null }
    return PenPreset(tool, color, saved.width, saved.opacity, fill)
}

internal fun presetToSettings(preset: PenPreset): PenPresetSettings = PenPresetSettings(
    tool = preset.tool.name,
    color = hexOf(preset.color),
    width = preset.width,
    opacity = preset.opacity,
    fill = preset.fill?.let { hexOf(it) },
)

/** `RRGGBB` as a colour, or null when the text is not six hexadecimal digits. A sign is not a digit, so `+00FF00` is refused. */
internal fun colorFromHex(text: String): PdfColor? {
    if (text.length != 6 || !text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    val value = text.toInt(16)
    return PdfColor(
        red = ((value shr 16) and 0xFF) / 255f,
        green = ((value shr 8) and 0xFF) / 255f,
        blue = (value and 0xFF) / 255f,
    )
}

/** A colour as `RRGGBB`, the form [colorFromHex] reads back. */
internal fun hexOf(color: PdfColor): String {
    fun channel(value: Float): Int = (value * 255f + 0.5f).toInt().coerceIn(0, 255)
    val packed = (channel(color.red) shl 16) or (channel(color.green) shl 8) or channel(color.blue)
    return "%06X".format(packed)
}
