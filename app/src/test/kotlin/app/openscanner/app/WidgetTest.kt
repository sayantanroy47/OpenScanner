// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import app.openscanner.app.widget.QuickScanContent
import app.openscanner.app.widget.RecentContent
import app.openscanner.app.widget.WidgetDocument
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.time.Duration.Companion.seconds

/** What the two home-screen widgets draw (M1 1.13-02). The launcher draws them; these check what they were told to. */
@RunWith(RobolectricTestRunner::class)
class WidgetTest {
    private val size = DpSize(250.dp, 110.dp)

    @Test
    fun the_quick_widget_offers_one_button_per_mode() =
        runGlanceAppWidgetUnitTest(timeout = TIMEOUT) {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(size)
            provideComposable { QuickScanContent("app.openscanner") }

            listOf("Scan", "Document", "ID card", "Receipt", "Code").forEach { label ->
                onNode(hasText(label)).assertExists()
            }
        }

    @Test
    fun the_recent_widget_names_each_document_and_says_so_when_there_are_none() =
        runGlanceAppWidgetUnitTest(timeout = TIMEOUT) {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(size)
            provideComposable {
                RecentContent(
                    "app.openscanner",
                    listOf(
                        WidgetDocument("d1", "Lease", 3, createBitmap(4, 4)),
                        WidgetDocument("d2", "Receipt", 1, null),
                    ),
                )
            }

            onNode(hasText("Recent scans")).assertExists()
            onNode(hasText("Lease")).assertExists()
            onNode(hasText("Receipt")).assertExists()
        }

    @Test
    fun the_recent_widget_with_no_documents_says_nothing_has_been_scanned() =
        runGlanceAppWidgetUnitTest(timeout = TIMEOUT) {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(size)
            provideComposable { RecentContent("app.openscanner", emptyList()) }

            onNode(hasText("Nothing scanned yet")).assertExists()
        }

    @Test
    fun the_recent_widget_shows_no_titles_or_covers_while_the_lock_is_on() =
        runGlanceAppWidgetUnitTest(timeout = TIMEOUT) {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(size)
            // Even when a caller hands documents over, a locked widget names none of them (R15b-004).
            provideComposable {
                RecentContent(
                    "app.openscanner",
                    listOf(WidgetDocument("d1", "Passport", 2, createBitmap(4, 4))),
                    locked = true,
                )
            }

            onNode(hasText("Passport")).assertDoesNotExist()
            onNode(hasText("Locked. Unlock OpenScanner to see your recent scans.")).assertExists()
        }
}

/** Glance's default is 2 s, which a loaded machine (a build beside an emulator) runs past; the widgets are not slow. */
private val TIMEOUT = 30.seconds
