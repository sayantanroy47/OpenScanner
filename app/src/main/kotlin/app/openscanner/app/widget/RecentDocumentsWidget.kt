// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.openscanner.app.LaunchRoutes
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The last few documents, with their thumbnails, from the home screen (M1 1.13-02).
 *
 * Tapping one opens it. The list is read when the widget is drawn, from the same database the app uses, and the app asks for a
 * redraw whenever the library changes ([WidgetUpdates]), so the widget follows the library without polling. Thumbnails are the
 * small cover files the library already keeps; a document without one shows a plain tile rather than nothing.
 */
class RecentDocumentsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // App Lock hides the library inside the app, so the home screen shows neither titles nor covers while it is on, and nothing
        // is read or decoded for it (R15b-004).
        val container = (context.applicationContext as OpenScannerApplication).container
        val locked = container.appLockController.isLockSet()
        val recent = if (locked) emptyList() else withContext(Dispatchers.IO) { recentOf(context) }
        provideContent { RecentContent(context.packageName, recent, locked = locked) }
    }

    private suspend fun recentOf(context: Context): List<WidgetDocument> {
        val container = (context.applicationContext as OpenScannerApplication).container
        return container.documentRepository.observeRecent(SHOWN).first().map { document ->
            WidgetDocument(
                id = document.id.value,
                title = document.title,
                pages = document.pageCount,
                cover = document.coverThumbPath?.let(::decode),
            )
        }
    }

    private fun decode(path: String): Bitmap? = runCatching {
        File(path).takeIf { it.isFile }?.let {
            BitmapFactory.decodeFile(
                it.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize =
                        2
                },
            )
        }
    }.getOrNull()

    private companion object {
        const val SHOWN = 4
    }
}

/** What the widget draws for one document. */
internal class WidgetDocument(val id: String, val title: String, val pages: Int, val cover: Bitmap?)

@Composable
internal fun RecentContent(packageName: String, recent: List<WidgetDocument>, locked: Boolean = false) {
    val context = androidx.glance.LocalContext.current
    Column(
        GlanceModifier
            .fillMaxSize()
            .background(PAPER)
            .cornerRadius(WIDGET_RADIUS)
            .padding(12.dp),
    ) {
        Text(
            text = context.getString(R.string.widget_recent_title),
            style = TextStyle(color = INK, fontSize = 14.sp, fontWeight = FontWeight.Bold),
        )
        Spacer(GlanceModifier.height(8.dp))
        if (locked) {
            // Nothing of the library is drawn under the lock, even if the caller passed documents (R15b-004).
            Text(
                text = context.getString(R.string.widget_recent_locked),
                style = TextStyle(color = INK_MUTED, fontSize = 12.sp),
            )
        } else if (recent.isEmpty()) {
            Text(
                text = context.getString(R.string.widget_recent_empty),
                style = TextStyle(color = INK_MUTED, fontSize = 12.sp),
            )
        } else {
            Row(GlanceModifier.fillMaxWidth()) {
                recent.forEachIndexed { index, document ->
                    if (index > 0) Spacer(GlanceModifier.width(8.dp))
                    Column(
                        modifier = GlanceModifier
                            .defaultWeight()
                            .clickable(actionStartActivity(LaunchRoutes.openIntent(packageName, document.id))),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val cover = document.cover
                        if (cover != null) {
                            Image(
                                provider = ImageProvider(cover),
                                contentDescription = document.title,
                                modifier = GlanceModifier.size(COVER).cornerRadius(BUTTON_RADIUS),
                            )
                        } else {
                            Spacer(
                                GlanceModifier.size(COVER).background(SURFACE).cornerRadius(BUTTON_RADIUS),
                            )
                        }
                        Text(
                            text = document.title,
                            maxLines = 1,
                            style = TextStyle(color = INK, fontSize = 11.sp),
                        )
                    }
                }
            }
        }
    }
}

class RecentDocumentsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RecentDocumentsWidget()
}

private val COVER = 64.dp
