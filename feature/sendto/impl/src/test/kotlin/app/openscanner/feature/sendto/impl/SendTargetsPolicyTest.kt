// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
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

/**
 * The share sheet under the destination policy (M7 phase 7.1, D6): a destination the policy refuses is listed as if it were not offered,
 * and a profile's chip appears only where its destination is usable.
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SendTargetsPolicyTest {
    private val folder = ScriptedDestination(id = DestinationIds.FOLDER, order = 1)
    private val drive = ScriptedDestination(id = DestinationIds.DRIVE, order = 2)
    private val uploads = setOf<app.openscanner.feature.sendto.api.UploadDestination>(folder, drive)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(policy: DestinationPolicy, profiles: ProfileStore = profileStore()): SendTargetsViewModel {
        val settings = settingsStore(SendToSettings())
        val queue = sendQueueOf(
            queue = UploadQueueRepository(FakeUploadJobDao(), TestDispatchers(eager = true)),
            destinations = uploads,
            source = FakeSendSource(File(System.getProperty("java.io.tmpdir").orEmpty())),
            settings = settings,
            scheduler = RecordingScheduler(),
            profiles = profiles,
            policy = policy,
        )
        return SendTargetsViewModel(uploads, emptySet(), queue, settings, policy, profiles)
    }

    @Test
    fun `a destination the policy refuses is not listed, as if it were not offered`() {
        val vm = viewModel(DestinationPolicy { it != DestinationIds.DRIVE })
        assertEquals(listOf(DestinationIds.FOLDER), vm.targetsFor(SendToSettings()).map { it.info.id })
    }

    @Test
    fun `every offered destination is listed when the policy allows them all`() {
        val vm = viewModel(DestinationPolicy.ALLOW_ALL)
        assertEquals(listOf(DestinationIds.FOLDER, DestinationIds.DRIVE), vm.targetsFor(SendToSettings()).map { it.info.id })
    }

    @Test
    fun `a profile chip appears only for a profile whose destination the policy allows`() = runBlocking {
        val profiles = profileStore()
        val onFolder = profiles.save(profileOn(DestinationIds.FOLDER, "Accounts"), PasswordChange.Keep)
        profiles.save(profileOn(DestinationIds.DRIVE, "Drive"), PasswordChange.Keep)

        val vm = viewModel(DestinationPolicy { it != DestinationIds.DRIVE }, profiles)

        assertEquals(listOf(DestinationIds.profile(onFolder.id)), vm.state.value.profiles.map { it.destinationId })
        assertEquals(listOf("Accounts"), vm.state.value.profiles.map { it.name })
    }

    private fun profileOn(destination: String, name: String) = DestinationProfile(
        id = 0,
        name = name,
        destinationId = destination,
        subfolder = null,
        format = "pdf",
        namingTemplate = null,
        compressionPresetId = null,
        hasPassword = false,
        conflict = ConflictPolicy.KEEP_BOTH.name,
        order = 0,
        createdAt = 0,
    )
}
