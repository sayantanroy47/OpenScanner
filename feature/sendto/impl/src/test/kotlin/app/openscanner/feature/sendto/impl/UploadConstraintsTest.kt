// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.work.NetworkType
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.feature.sendto.api.DestinationIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The network and charging rules a send waits for (FR-SND-007): a folder on the phone needs neither, a cloud destination follows the settings. */
@RunWith(RobolectricTestRunner::class)
class UploadConstraintsTest {
    @Test
    fun `a folder on the phone needs no network and no charger, whatever the settings say`() {
        val constraints = UploadConstraints.forDestination(
            DestinationIds.FOLDER,
            SendToSettings(wifiOnly = true, chargingOnly = true),
        )
        assertEquals(NetworkType.NOT_REQUIRED, constraints.requiredNetworkType)
        assertFalse(constraints.requiresCharging())
    }

    @Test
    fun `a cloud destination waits for an unmetered connection when Wi-Fi only is on`() {
        val constraints = UploadConstraints.forDestination(DestinationIds.DRIVE, SendToSettings(wifiOnly = true))
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
    }

    @Test
    fun `a cloud destination takes any connection when Wi-Fi only is off`() {
        val constraints = UploadConstraints.forDestination(DestinationIds.DRIVE, SendToSettings(wifiOnly = false))
        assertEquals(NetworkType.CONNECTED, constraints.requiredNetworkType)
    }

    @Test
    fun `charging only holds a cloud send until the phone is charging`() {
        val constraints = UploadConstraints.forDestination(DestinationIds.DRIVE, SendToSettings(chargingOnly = true))
        assertTrue(constraints.requiresCharging())
    }

    @Test
    fun `charging only is off by default`() {
        val constraints = UploadConstraints.forDestination(DestinationIds.DRIVE, SendToSettings.Default)
        assertFalse(constraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
    }
}
