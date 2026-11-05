// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.CompressFit
import app.openscanner.core.domain.pdf.CompressPreset
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfOpenResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class CompressViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var tools: FakePdfToolApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Scan", sizeBytes = 3_000_000L))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(3)) }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the original size is shown from the document`() {
        val model = CompressViewModel(id, tools)

        assertThat(model.state.value.originalBytes).isEqualTo(3_000_000L)
        assertThat(model.state.value.title).isEqualTo("Scan")
    }

    @Test
    fun `the default choice is made when the document opens, so a size is on the page at once`() {
        tools.predictedBytes = 1_100_000L

        val model = CompressViewModel(id, tools)

        assertThat(model.state.value.quality).isEqualTo(CompressQuality.BALANCED)
        assertThat(model.state.value.colour).isEqualTo(CompressColour.IN_COLOUR)
        assertThat(model.state.value.chosen).isEqualTo(CompressPreset.BALANCED.setting)
        assertThat(model.state.value.predictedBytes).isEqualTo(1_100_000L)
    }

    @Test
    fun `choosing a quality sets its setting and predicts the size before anything is written`() {
        tools.predictedBytes = 777_000L
        val model = CompressViewModel(id, tools)

        model.onAction(CompressAction.ChooseQuality(CompressQuality.SMALLEST))

        assertThat(model.state.value.quality).isEqualTo(CompressQuality.SMALLEST)
        assertThat(model.state.value.chosen).isEqualTo(CompressPreset.SMALLEST.setting)
        assertThat(model.state.value.predictedBytes).isEqualTo(777_000L)
        assertThat(tools.compressCalls).isEmpty()
    }

    @Test
    fun `a colour is written into the setting of the chosen quality`() {
        val model = CompressViewModel(id, tools)

        model.onAction(CompressAction.ChooseQuality(CompressQuality.SMALLEST))
        model.onAction(CompressAction.ChooseColour(CompressColour.BLACK_AND_WHITE))

        assertThat(model.state.value.colour).isEqualTo(CompressColour.BLACK_AND_WHITE)
        assertThat(model.state.value.chosen)
            .isEqualTo(CompressChoice(CompressQuality.SMALLEST, CompressColour.BLACK_AND_WHITE).setting)
    }

    @Test
    fun `switching to the target mode clears the choice and asks for a target`() {
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseQuality(CompressQuality.SMALLEST))

        model.onAction(CompressAction.ChooseTarget)

        assertThat(model.state.value.targetMode).isTrue()
        assertThat(model.state.value.chosen).isNull()
        assertThat(model.state.value.predictedBytes).isNull()
    }

    @Test
    fun `leaving the target mode by choosing a quality picks that quality again`() {
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseTarget)

        model.onAction(CompressAction.ChooseQuality(CompressQuality.BALANCED))

        assertThat(model.state.value.targetMode).isFalse()
        assertThat(model.state.value.chosen).isEqualTo(CompressPreset.BALANCED.setting)
    }

    @Test
    fun `a target applies the setting the search found and its predicted size`() {
        tools.fitResult = OsResult.success(CompressFit.Fits(PdfCompression(110, 60), predictedBytes = 900_000L))
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseTarget)
        model.onAction(CompressAction.SetTargetMb("1"))

        model.onAction(CompressAction.ApplyTarget)

        assertThat(tools.fitCalls.single()).isEqualTo(1_048_576L)
        assertThat(model.state.value.chosen).isEqualTo(PdfCompression(110, 60))
        assertThat(model.state.value.predictedBytes).isEqualTo(900_000L)
        assertThat(model.state.value.targetReached).isTrue()
    }

    @Test
    fun `when no setting reaches the target, the smallest is chosen and the shortfall is said`() {
        tools.fitResult = OsResult.success(CompressFit.Closest(PdfCompression(50, 30), predictedBytes = 2_000_000L))
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseTarget)
        model.onAction(CompressAction.SetTargetMb("0.5"))

        model.onAction(CompressAction.ApplyTarget)

        assertThat(model.state.value.targetReached).isFalse()
        assertThat(model.state.value.chosen).isEqualTo(PdfCompression(50, 30))
    }

    @Test
    fun `a target that is not a positive size is refused and nothing is searched`() {
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseTarget)
        model.onAction(CompressAction.SetTargetMb("big"))

        model.onAction(CompressAction.ApplyTarget)

        assertThat(tools.fitCalls).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(CompressViewModel.REASON_TARGET)
    }

    @Test
    fun `compressing writes the chosen setting as a new document`() {
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseQuality(CompressQuality.BEST))

        model.onAction(CompressAction.Compress)

        assertThat(tools.compressCalls).containsExactly(CompressPreset.HIGH_QUALITY.setting)
        assertThat(model.state.value.resultDocumentId).isEqualTo("compressed")
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `compressing reports the pages it has written, so the screen can show how far it has got`() {
        tools.compressProgress = 2 to 5
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseQuality(CompressQuality.BEST))

        model.onAction(CompressAction.Compress)

        assertThat(model.state.value.progressDone).isEqualTo(2)
        assertThat(model.state.value.progressTotal).isEqualTo(5)
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `compressing in the target mode, before a size is found, writes nothing`() {
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseTarget)

        model.onAction(CompressAction.Compress)

        assertThat(tools.compressCalls).isEmpty()
    }

    @Test
    fun `a failed write shows its reason and keeps the setting for another try`() {
        tools.compressResult = OsResult.failure(OsError.Failed("pdf_write_failed"))
        val model = CompressViewModel(id, tools)
        model.onAction(CompressAction.ChooseQuality(CompressQuality.SMALLEST))

        model.onAction(CompressAction.Compress)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_write_failed")
        assertThat(model.state.value.chosen).isEqualTo(CompressPreset.SMALLEST.setting)
        assertThat(model.state.value.resultDocumentId).isNull()
    }

    @Test
    fun `a locked document asks for its password before it can be compressed`() {
        tools.inspectAnswer = { _, password -> if (password == "pw") PdfOpenResult.Opened(testInfo(3)) else PdfOpenResult.PasswordRequired }
        val model = CompressViewModel(id, tools)
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.PASSWORD_REQUIRED)

        model.onAction(CompressAction.Unlock("pw"))
        model.onAction(CompressAction.ChooseQuality(CompressQuality.BALANCED))
        model.onAction(CompressAction.Compress)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(tools.compressCalls).hasSize(1)
    }

    @Test
    fun `the target is turned into bytes with the megabyte as the unit`() {
        assertThat(CompressViewModel.targetBytesOf("2")).isEqualTo(2_097_152L)
        assertThat(CompressViewModel.targetBytesOf("0")).isEqualTo(0L)
    }
}
