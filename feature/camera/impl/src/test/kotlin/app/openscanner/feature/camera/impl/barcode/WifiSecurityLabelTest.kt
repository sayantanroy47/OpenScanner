// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.engine.barcode.WifiSecurity
import app.openscanner.feature.camera.impl.R
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A Wi-Fi code names its security in words a person reads (A1c-027), each kind its own words. */
class WifiSecurityLabelTest {
    @Test
    fun `each security kind has its own plain words`() {
        val words = WifiSecurity.entries.map { wifiSecurityRes(it) }
        assertThat(words).containsNoDuplicates()
        assertThat(wifiSecurityRes(WifiSecurity.WPA3)).isEqualTo(R.string.os_feature_camera_impl_barcode_security_wpa3)
        assertThat(wifiSecurityRes(WifiSecurity.OPEN)).isEqualTo(R.string.os_feature_camera_impl_barcode_security_open)
    }
}
