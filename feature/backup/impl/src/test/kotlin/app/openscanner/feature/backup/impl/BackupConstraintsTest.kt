// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import androidx.work.NetworkType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

// Conscrypt off: Robolectric would install it as a JCE provider for the whole test JVM, and the plain-JVM crypto tests that run after
// this one then fail inside the JDK's provider verification (see core:security's SharedPreferencesSecretSourceTest).

/** What a scheduled backup waits for (FR-SND-013): Wi-Fi and a charger for a cloud destination, enough battery for a folder. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class BackupConstraintsTest {
    @Test
    fun `a backup to a cloud destination waits for an unmetered network and a charger`() {
        val constraints = BackupConstraints.of(cloud = true)
        assertThat(constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(constraints.requiresCharging()).isTrue()
        assertThat(constraints.requiresStorageNotLow()).isTrue()
    }

    @Test
    fun `a backup to a folder needs no network, only battery and storage that are not low`() {
        val constraints = BackupConstraints.of(cloud = false)
        assertThat(constraints.requiredNetworkType).isEqualTo(NetworkType.NOT_REQUIRED)
        assertThat(constraints.requiresCharging()).isFalse()
        assertThat(constraints.requiresBatteryNotLow()).isTrue()
        assertThat(constraints.requiresStorageNotLow()).isTrue()
    }
}
