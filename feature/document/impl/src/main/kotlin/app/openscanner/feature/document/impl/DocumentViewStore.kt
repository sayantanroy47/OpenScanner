// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.document.DocumentViewSettings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** How the document screen shows its pages: one large page with a filmstrip, or the grid (Milestone R D9). */
enum class DocumentLayout {
    PAGES,
    GRID,
    ;

    /** The name this layout is kept under in the settings file. */
    fun toSetting(): String = when (this) {
        PAGES -> DocumentViewSettings.LAYOUT_PAGES
        GRID -> DocumentViewSettings.LAYOUT_GRID
    }

    companion object {
        /** The layout a stored name means. An unknown name, from a newer build, falls back to the pages view. */
        fun fromSetting(value: String): DocumentLayout = when (value) {
            DocumentViewSettings.LAYOUT_GRID -> GRID
            else -> PAGES
        }
    }
}

/**
 * The remembered view of the document screen, per install (Milestone R D9). The screen opens on the pages, and the grid toggle
 * is kept here, so the next document opens the way the person last left it.
 */
@Inject
@SingleIn(AppScope::class)
class DocumentViewStore(private val settings: TypedSettingsStore<DocumentViewSettings>) {
    /**
     * The layout as this process last knew it. A screen starts on it rather than on the pages view, so a document opened on the
     * grid does not show the pages for a frame and then jump; the setting is read after the screen is already up.
     */
    @Volatile
    var latest: DocumentLayout = DocumentLayout.PAGES
        private set

    /** The layout last chosen, or the pages view before anything was chosen. */
    val layout: Flow<DocumentLayout> = settings.flow.map { DocumentLayout.fromSetting(it.layout) }.onEach { latest = it }

    /** Remembers [layout] for the next document, and the next launch. */
    suspend fun setLayout(layout: DocumentLayout) {
        latest = layout
        settings.update { current -> current.copy(layout = layout.toSetting()) }
    }
}
