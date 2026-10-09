// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.widget

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.openscanner.app.LaunchRoutes
import app.openscanner.app.R

/**
 * Four taps to the camera, one per mode, from the home screen (M1 1.13-02, FR-UX-003).
 *
 * Each button is the same intent the launcher shortcuts use ([LaunchRoutes.scanIntent]), so the widget needs no code of its own
 * beyond drawing them. It holds no state and reads nothing from the library, which keeps it from ever being stale.
 */
class QuickScanWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent { QuickScanContent(context.packageName) }
    }
}

/** The modes the widget offers, in the order it draws them. */
internal val QUICK_MODES = listOf(
    "document" to R.string.widget_mode_document,
    "idcard" to R.string.widget_mode_idcard,
    "receipt" to R.string.widget_mode_receipt,
    "barcode" to R.string.widget_mode_barcode,
)

@Composable
internal fun QuickScanContent(packageName: String) {
    Column(
        GlanceModifier
            .fillMaxSize()
            .background(PAPER)
            .cornerRadius(WIDGET_RADIUS)
            .padding(12.dp),
    ) {
        Text(
            text = androidx.glance.LocalContext.current.getString(R.string.widget_quick_title),
            style = TextStyle(color = INK, fontSize = 14.sp, fontWeight = FontWeight.Bold),
        )
        Spacer(GlanceModifier.height(8.dp))
        Row(GlanceModifier.fillMaxWidth()) {
            QUICK_MODES.forEachIndexed { index, (mode, label) ->
                if (index > 0) Spacer(GlanceModifier.width(8.dp))
                Box(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .height(52.dp)
                        .background(SURFACE)
                        .cornerRadius(BUTTON_RADIUS)
                        .clickable(actionStartActivity(LaunchRoutes.scanIntent(packageName, modeId = mode))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = androidx.glance.LocalContext.current.getString(label),
                        style = TextStyle(color = ACCENT, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    )
                }
            }
        }
    }
}

class QuickScanWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuickScanWidget()
}

@SuppressLint("RestrictedApi")
internal val PAPER = ColorProvider(R.color.widget_paper)

@SuppressLint("RestrictedApi")
internal val INK = ColorProvider(R.color.widget_ink)

@SuppressLint("RestrictedApi")
internal val INK_MUTED = ColorProvider(R.color.widget_ink_muted)

@SuppressLint("RestrictedApi")
internal val ACCENT = ColorProvider(R.color.widget_accent)

@SuppressLint("RestrictedApi")
internal val SURFACE = ColorProvider(R.color.widget_surface)
internal val WIDGET_RADIUS = 20.dp
internal val BUTTON_RADIUS = 14.dp
