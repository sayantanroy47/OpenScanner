// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.widget

import android.content.Context
import androidx.glance.appwidget.updateAll

/** Asking the home-screen widgets to draw themselves again (M1 1.13-02). */
object WidgetUpdates {
    /** Redraws the recent-documents widget, if any is on a home screen; costs nothing when there is none. */
    suspend fun libraryChanged(context: Context) {
        runCatching { RecentDocumentsWidget().updateAll(context) }
    }
}
