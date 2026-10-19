// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import app.openscanner.core.enterprise.EnterprisePolicy
import app.openscanner.feature.sendto.api.DestinationPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * `core:enterprise` may not name a feature, so it repeats the ids of the destinations that never use the network (M7 7.6). The
 * two lists must say the same thing, or the offline build would refuse a local destination or allow a cloud one.
 */
class LocalDestinationsTest {
    @Test
    fun `the enterprise policy's local destinations are the send API's`() {
        assertThat(EnterprisePolicy.LOCAL_DESTINATION_IDS).isEqualTo(DestinationPolicy.LOCAL_ONLY_IDS)
    }
}
