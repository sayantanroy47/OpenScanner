// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The Sending list in the repo's screenshot matrix (phase 2.4, FR-SND-007): one row for each state a person can see.
 *
 * The rows are real queue rows written through [UploadQueueRepository] and read through [SendingViewModel], so the screen draws
 * what the queue holds and not a picture of it.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendingScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun sendingList() {
        val dispatchers = TestDispatchers(eager = true)
        val queue = UploadQueueRepository(FakeUploadJobDao(), dispatchers)
        val folder = ScriptedDestination(id = DestinationIds.FOLDER, labelText = "Save to a folder")
        val drive = ScriptedDestination(id = DestinationIds.DRIVE, labelText = "Google Drive")
        val settings = settingsStore()
        val sendQueue =
            sendQueueOf(
                queue,
                setOf(folder, drive),
                FakeSendSource(File(System.getProperty("java.io.tmpdir").orEmpty())),
                settings,
                RecordingScheduler(),
            )

        runBlocking {
            seed(queue, "Invoice March.pdf", DestinationIds.FOLDER) { it.copy(state = UploadJobState.SENT, remoteId = "r") }
            seed(queue, "Receipt 14.pdf", DestinationIds.DRIVE) {
                it.copy(state = UploadJobState.RUNNING, bytesDone = 3_000_000, bytesTotal = 8_000_000)
            }
            seed(queue, "Lease 2026.pdf", DestinationIds.DRIVE) {
                it.copy(state = UploadJobState.NEEDS_SIGN_IN, reasonKey = SendQueue.REASON_SIGN_IN)
            }
            seed(queue, "Contract.pdf", DestinationIds.FOLDER) {
                it.copy(state = UploadJobState.FAILED, reasonKey = ReasonKeys.FOLDER_PERMISSION_LOST)
            }
            seed(queue, "Notes.pdf", DestinationIds.FOLDER) { it.copy(state = UploadJobState.QUEUED) }
        }

        val factory = TestViewModelFactory(
            SendingViewModel::class to {
                SendingViewModel(queue, sendQueue, setOf(folder, drive), DestinationPolicy.ALLOW_ALL, profileStore(), settingsStore())
            },
        )
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                SendingScreen(onBack = {})
            }
        }
        screenshot.capture("sending_list")
    }

    /** Writes one row, then changes it by [change]. The queue's own update path is the one a worker uses. */
    private suspend fun seed(
        queue: UploadQueueRepository,
        name: String,
        destination: String,
        change: (app.openscanner.core.data.send.UploadJob) -> app.openscanner.core.data.send.UploadJob,
    ) {
        val job = queue.enqueue(documentId = name, destinationId = destination, contentHash = "rev-$name", displayName = name).job
        queue.update(job.id, "rev-$name", change)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
