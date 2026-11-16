// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.testing.emptyTrash
import app.openscanner.core.testing.testSealedText
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * The barcode history (M1 1.7-09), empty and with codes of three kinds, in every variant of the matrix.
 *
 * Conscrypt is off because the history seals each code with Tink's AES-GCM; see `SharedPreferencesSecretSourceTest` for why
 * Robolectric's Conscrypt provider breaks that on this JDK.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BarcodeHistoryScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val zone: TimeZone = TimeZone.getDefault()

    @org.junit.After
    fun restoreZone() {
        TimeZone.setDefault(zone)
    }

    private fun screen(seed: suspend (BarcodeHistory) -> Unit = {}) {
        // The rows show the local time of each read; a fixed zone keeps the baseline the same on every machine.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val history =
            BarcodeHistory(FakeDocumentStore().barcodeScans, TestDispatchers(eager = true), sealer = testSealedText(), now = { READ_AT })
        runBlocking { seed(history) }
        val factory = TestViewModelFactory(BarcodeHistoryViewModel::class to { BarcodeHistoryViewModel(history, emptyTrash()) })
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) { BarcodeHistoryScreen(onBack = {}) }
        }
    }

    @Test
    fun historyEmpty() {
        screen()
        screenshot.capture("barcode_history_empty")
    }

    @Test
    fun historyList() {
        screen { history ->
            history.record("https://openscanner.app/help", "QR_CODE")
            history.record("4006381333931", "EAN_13")
            history.record("WIFI:S:Office;T:WPA;P:example;;", "QR_CODE")
        }
        screenshot.capture("barcode_history_list")
    }

    companion object {
        private const val READ_AT = 1_760_000_000_000L

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
