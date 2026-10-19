// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.feature.sendto.api.DestinationPolicy
import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.IntentDestination
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Which destinations the share sheet lists, and in what order (FR-SND-003, FR-SND-005, FR-SND-006). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SendTargetsViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        uploads: Set<UploadDestination>,
        intents: Set<IntentDestination>,
    ): SendTargetsViewModel {
        val settings = settingsStore()
        val queue = sendQueueOf(
            queue = UploadQueueRepository(FakeUploadJobDao(), TestDispatchers(eager = true)),
            destinations = uploads,
            source = FakeSendSource(File(System.getProperty("java.io.tmpdir").orEmpty())),
            settings = settings,
            scheduler = RecordingScheduler(),
        )
        return SendTargetsViewModel(uploads, intents, queue, settings, DestinationPolicy.ALLOW_ALL, profileStore())
    }

    private fun ids(vm: SendTargetsViewModel, settings: SendToSettings = SendToSettings.Default): List<String> =
        vm.targetsFor(settings).map { it.info.id }

    @Test
    fun `targets are listed in the order their contributions give`() {
        val vm = viewModel(
            uploads = setOf(
                ScriptedDestination(id = DestinationIds.DRIVE, order = 30),
                ScriptedDestination(id = DestinationIds.FOLDER, order = 10),
            ),
            intents = setOf(FakeIntentDestination(DestinationIds.EMAIL, order = 20)),
        )
        assertEquals(listOf(DestinationIds.FOLDER, DestinationIds.EMAIL, DestinationIds.DRIVE), ids(vm))
    }

    @Test
    fun `the email to me preset is hidden until the person sets their own address`() {
        val vm = viewModel(
            uploads = emptySet(),
            intents = setOf(
                FakeIntentDestination(DestinationIds.EMAIL, order = 20),
                FakeIntentDestination(DestinationIds.EMAIL_SELF, order = 21),
            ),
        )
        assertEquals(listOf(DestinationIds.EMAIL), ids(vm))
        assertEquals(
            listOf(DestinationIds.EMAIL, DestinationIds.EMAIL_SELF),
            ids(vm, SendToSettings(emailSelfAddress = "me@example.org")),
        )
    }

    @Test
    fun `a destination that is not offered is not listed, rather than shown as a dead button`() {
        val vm = viewModel(
            uploads = setOf(
                ScriptedDestination(id = DestinationIds.FOLDER, order = 10),
                NotOfferedDestination(id = DestinationIds.DRIVE, order = 30),
            ),
            intents = emptySet(),
        )
        assertEquals(listOf(DestinationIds.FOLDER), ids(vm))
    }

    @Test
    fun `an empty build lists nothing`() {
        assertEquals(emptyList<String>(), ids(viewModel(emptySet(), emptySet())))
    }
}

/** A destination this build cannot offer, such as Drive without a client id. */
internal class NotOfferedDestination(
    override val id: String,
    override val order: Int,
) : UploadDestination {
    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = id

    override fun isOffered(): Boolean = false

    override suspend fun upload(request: UploadRequest): UploadResult = UploadResult.Failed("not_offered")
}
