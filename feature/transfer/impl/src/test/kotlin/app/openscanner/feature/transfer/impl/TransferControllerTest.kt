// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.lan.LanAddress
import app.openscanner.core.security.lan.LanEndpoint
import app.openscanner.core.security.lan.LanOffer
import app.openscanner.core.security.lan.LanServerEvents
import app.openscanner.core.security.lan.LanStopReason
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * One transfer session's life (FR-SND-016): every way it can end stops the server and deletes the session's files, and no server
 * is made without a Wi-Fi address.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransferControllerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val home = requireNotNull(LanAddress.lanOrNull(byteArrayOf(192.toByte(), 168.toByte(), 1, 23), 24))
    private val other = requireNotNull(LanAddress.lanOrNull(byteArrayOf(10, 0, 0, 5), 24))
    private val docs = listOf(DocumentId("a"), DocumentId("b"))

    private class FakeServer(override val endpoint: LanEndpoint) : RunningTransfer {
        var stopped = 0

        override fun stop() {
            stopped++
        }
    }

    private class Harness(root: File) {
        val workRoot = File(root, "transfer")
        var prepareGate: CompletableDeferred<Unit>? = null
        var failExport = false
        var failStart = false
        var prepared = 0
        val started = mutableListOf<FakeServer>()
        var events: LanServerEvents? = null
        var preparedFolder: File? = null
        /** Documents whose export fails: they are left out of the offers, as a document that cannot be made ready is. */
        var unreadable: Set<String> = emptySet()

        val files = TransferFiles { documents, folder ->
            prepared++
            preparedFolder = folder
            prepareGate?.await()
            if (failExport) throw IOException("no pages")
            documents.filterNot { it.value in unreadable }.map { id ->
                val file = File(folder, "${id.value}.pdf").apply { writeText("pdf ${id.value}") }
                LanOffer(title = "Doc ${id.value}", fileName = file.name, mimeType = "application/pdf", file = file, sizeLabel = "1 KB")
            }
        }

        val servers = TransferServers { _, _, listener ->
            if (failStart) throw IOException("cannot bind")
            events = listener
            FakeServer(
                LanEndpoint(
                    url = "https://192.168.1.23:40000/",
                    port = 40000,
                    pin = "123456",
                    fingerprint = FINGERPRINT,
                ),
            ).also { started += it }
        }
    }

    private fun TestScope.controller(harness: Harness): TransferController =
        TransferController(
            files = harness.files,
            servers = harness.servers,
            workRoot = harness.workRoot,
            scope = this,
            io = StandardTestDispatcher(testScheduler),
        )

    @Test
    fun `no Wi-Fi means no server and no export`() = runTest {
        val harness = Harness(temp.root)
        val controller = controller(harness)

        controller.start(wifi = null, documents = docs)
        advanceUntilIdle()

        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.NO_WIFI))
        assertThat(harness.prepared).isEqualTo(0)
        assertThat(harness.started).isEmpty()
    }

    @Test
    fun `start exports, serves, and Stop deletes the files`() = runTest {
        val harness = Harness(temp.root)
        val controller = controller(harness)

        controller.start(home, docs)
        assertThat(controller.phase.value).isEqualTo(TransferPhase.Preparing)
        advanceUntilIdle()

        val serving = controller.phase.value as TransferPhase.Serving
        assertThat(serving.url).isEqualTo("https://192.168.1.23:40000/")
        assertThat(serving.pin).isEqualTo("123456")
        assertThat(serving.fingerprint).isEqualTo(FINGERPRINT)
        assertThat(serving.offered).containsExactly("Doc a", "Doc b").inOrder()
        val folder = requireNotNull(harness.preparedFolder)
        assertThat(folder.listFiles().orEmpty().map { it.name }).containsExactly("a.pdf", "b.pdf")

        controller.stop()
        advanceUntilIdle()

        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.STOPPED))
        assertThat(harness.started.single().stopped).isEqualTo(1)
        assertThat(folder.exists()).isFalse()
    }

    @Test
    fun `a document that cannot be made ready is left out, and the session says how many were left out`() = runTest {
        val harness = Harness(temp.root).apply { unreadable = setOf("b") }
        val controller = controller(harness)

        controller.start(home, docs)
        advanceUntilIdle()

        val serving = controller.phase.value as TransferPhase.Serving
        assertThat(serving.offered).containsExactly("Doc a")
        assertThat(serving.skipped).isEqualTo(1)
    }

    @Test
    fun `the server stopping itself ends the session for its reason`() = runTest {
        val harness = Harness(temp.root)
        val controller = controller(harness)
        controller.start(home, docs)
        advanceUntilIdle()

        requireNotNull(harness.events).onStopped(LanStopReason.TOO_MANY_PINS)
        advanceUntilIdle()

        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.TOO_MANY_PINS))
        assertThat(requireNotNull(harness.preparedFolder).exists()).isFalse()
    }

    @Test
    fun `a Wi-Fi that drops or changes address ends the session`() = runTest {
        val harness = Harness(temp.root)
        val controller = controller(harness)
        controller.start(home, docs)
        advanceUntilIdle()

        controller.onWifi(home)
        assertThat(controller.phase.value).isInstanceOf(TransferPhase.Serving::class.java)

        controller.onWifi(other)
        advanceUntilIdle()
        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.WIFI_LOST))
        assertThat(harness.started.single().stopped).isEqualTo(1)

        // A second session, then the Wi-Fi goes away entirely.
        controller.start(home, docs)
        advanceUntilIdle()
        controller.onWifi(null)
        advanceUntilIdle()
        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.WIFI_LOST))
    }

    @Test
    fun `downloads are counted on the screen`() = runTest {
        val harness = Harness(temp.root)
        val controller = controller(harness)
        controller.start(home, docs)
        advanceUntilIdle()
        val offer = LanOffer("Doc a", "a.pdf", "application/pdf", File("a.pdf"), "1 KB")

        requireNotNull(harness.events).onDownloaded(offer, 1)
        requireNotNull(harness.events).onDownloaded(offer, 2)

        assertThat((controller.phase.value as TransferPhase.Serving).downloads).isEqualTo(2)
    }

    @Test
    fun `an export that fails starts no server and leaves no files`() = runTest {
        val harness = Harness(temp.root).apply { failExport = true }
        val controller = controller(harness)

        controller.start(home, docs)
        advanceUntilIdle()

        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.EXPORT_FAILED))
        assertThat(harness.started).isEmpty()
        assertThat(requireNotNull(harness.preparedFolder).exists()).isFalse()
    }

    @Test
    fun `a server that cannot bind leaves no files`() = runTest {
        val harness = Harness(temp.root).apply { failStart = true }
        val controller = controller(harness)

        controller.start(home, docs)
        advanceUntilIdle()

        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.START_FAILED))
        assertThat(requireNotNull(harness.preparedFolder).exists()).isFalse()
    }

    @Test
    fun `leaving the screen while the files are being made starts no server`() = runTest {
        val harness = Harness(temp.root).apply { prepareGate = CompletableDeferred() }
        val controller = controller(harness)

        controller.start(home, docs)
        advanceUntilIdle()
        assertThat(controller.phase.value).isEqualTo(TransferPhase.Preparing)

        controller.stop()
        requireNotNull(harness.prepareGate).complete(Unit)
        advanceUntilIdle()

        assertThat(controller.phase.value).isEqualTo(TransferPhase.Ended(TransferEnd.STOPPED))
        assertThat(harness.started).isEmpty()
        assertThat(requireNotNull(harness.preparedFolder).exists()).isFalse()
    }

    @Test
    fun `stop with nothing running changes nothing, and dismiss returns to choosing`() = runTest {
        val harness = Harness(temp.root)
        val controller = controller(harness)

        controller.stop()
        assertThat(controller.phase.value).isEqualTo(TransferPhase.Idle)

        controller.start(null, docs)
        controller.dismiss()
        assertThat(controller.phase.value).isEqualTo(TransferPhase.Idle)
    }

    @Test
    fun `what an earlier session left behind is swept at the next start`() = runTest {
        val harness = Harness(temp.root)
        val stale = File(harness.workRoot, "session-from-a-dead-process").apply { mkdirs() }
        File(stale, "old.pdf").writeText("old")
        val controller = controller(harness)

        controller.start(home, docs)
        advanceUntilIdle()

        assertThat(stale.exists()).isFalse()
        controller.stop()
        advanceUntilIdle()
    }

    private companion object {
        const val FINGERPRINT = "3F:9A:1C:00:42:7E:B5:D1:08:6A:C3:2F:91:E4:55:7B:0D:A8:36:FE:12:C9:84:5D:EB:20:7F:3A:99:61:C4:0B"
    }
}
