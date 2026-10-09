// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.domain.diagnostics.DiagnosticsProvider
import app.openscanner.core.domain.diagnostics.DiagnosticsReport
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The diagnostics screen in every variant of the matrix, and what its view model does with a report (M1 1.25-02). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DiagnosticsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private val report = DiagnosticsReport(
        listOf(
            DiagnosticsReport.Section(
                "Device",
                listOf(
                    "App: OpenScanner 1.0.0 (1000000), debug",
                    "Android: 16 (API 36)",
                    "Phone: Google sdk_gphone64_x86_64",
                    "Tier: T0_LITE in use; T0_LITE automatic; auto chosen",
                ),
            ),
            DiagnosticsReport.Section(
                "Background work",
                listOf("OcrBackfillWorker: 0 running, 1 waiting, 12 done, 0 failed, 0 cancelled"),
            ),
            DiagnosticsReport.Section(
                DiagnosticsReport.LOG,
                listOf(
                    "2026-10-09T09:41:07.123Z I/Export pdf: 12 pages",
                    "2026-10-09T09:41:09.004Z W/Worker ocr_backfill: 3 pages left",
                ),
            ),
        ),
    )

    @Test
    fun withAReport() {
        screenshot.setContent {
            DiagnosticsContent(
                state = DiagnosticsUiState(loading = false, report = report),
                onBack = {},
                onRefresh = {},
                onShare = {},
            )
        }
        screenshot.capture("diagnostics_report")
    }

    @Test
    fun theViewModelReadsTheReportOnOpeningAndAgainWhenAsked() {
        var reads = 0
        val provider = object : DiagnosticsProvider {
            override suspend fun report(): DiagnosticsReport {
                reads++
                return report
            }
        }

        val viewModel = DiagnosticsViewModel(provider)

        assertThat(viewModel.uiState.value.loading).isFalse()
        assertThat(viewModel.uiState.value.report).isEqualTo(report)
        viewModel.refresh()
        assertThat(reads).isEqualTo(2)
    }

    @Test
    fun theReportIsPlainTextASectionAtATime() {
        val text = report.asText()

        assertThat(text).contains("== Device\nApp: OpenScanner 1.0.0 (1000000), debug\n")
        assertThat(text).contains("== Log\n2026-10-09T09:41:07.123Z I/Export pdf: 12 pages\n")
        assertThat(text.lines().count { it.startsWith("== ") }).isEqualTo(3)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
