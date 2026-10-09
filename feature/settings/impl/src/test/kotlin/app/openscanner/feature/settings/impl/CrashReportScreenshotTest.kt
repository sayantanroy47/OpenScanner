// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The saved crash report, and the screen with none, in every variant of the matrix (M1 1.25-03). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CrashReportScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val report = """
        OpenScanner crash report
        Time: 2026-10-09T09:41:07Z
        App: OpenScanner 1.0.0 (1000000), debug
        Android: 16 (API 36)
        Tier: T0_LITE
        Thread: DefaultDispatcher-worker-1

        Exception: java.lang.IllegalStateException
            at app.openscanner.core.domain.export.ExportDocument.build(ExportDocument.kt:81)
            at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:100)

        Recent events:
          2026-10-09T09:41:06.900Z I/Export pdf: 12 pages, 3145728 bytes
    """.trimIndent()

    private fun show(text: String?, name: String) {
        screenshot.setContent {
            CrashReportContent(text = text, onBack = {}, onShare = {}, onDelete = {})
        }
        screenshot.capture(name)
    }

    @Test
    fun withAReport() = show(report, "crash_report")

    @Test
    fun withNone() = show(null, "crash_report_none")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
