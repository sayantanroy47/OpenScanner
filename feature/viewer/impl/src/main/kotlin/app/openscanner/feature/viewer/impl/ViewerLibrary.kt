// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.pdf.PdfViewStateRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import app.openscanner.core.datastore.annotation.PenPresetSettings
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.annot.PdfColor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File

/**
 * What the viewer needs from the library: a PDF document's title and file, the view mode it was last shown in (M3 3.1), and the
 * colours and widths annotate mode last used (M3 3.3).
 *
 * An interface so the ViewModel can be tested without a database; [DocumentViewerLibrary] is the one implementation the app
 * uses.
 */
interface ViewerLibrary {
    suspend fun title(id: DocumentId): String?

    /** The PDF file of the document, or null when there is none to read. */
    suspend fun pdfFile(id: DocumentId): File?

    suspend fun viewMode(id: DocumentId): PdfViewMode

    suspend fun setViewMode(id: DocumentId, mode: PdfViewMode)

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
    private val styleStore: TypedSettingsStore<AnnotationStyleSettings>,
) : ViewerLibrary {
    override suspend fun title(id: DocumentId): String? = documents.document(id)?.title

    override suspend fun pdfFile(id: DocumentId): File? = documents.pdfFile(id)

    override suspend fun viewMode(id: DocumentId): PdfViewMode = viewStates.viewMode(id)

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = viewStates.setViewMode(id, mode)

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
    )
}

internal fun RecentStyles.toSettings(): AnnotationStyleSettings = AnnotationStyleSettings(
    colors = colors.map { hexOf(it) },
    widths = widths,
    favourites = favourites.map { presetToSettings(it) },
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

/** `RRGGBB` as a colour, or null when the text is not six hexadecimal digits. */
internal fun colorFromHex(text: String): PdfColor? {
    if (text.length != 6) return null
    val value = text.toIntOrNull(16) ?: return null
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
