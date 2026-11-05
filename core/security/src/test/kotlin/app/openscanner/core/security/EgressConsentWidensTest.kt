// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which consent changes let more leave the device: the ones a refused write takes back (X7-010). */
class EgressConsentWidensTest {
    @Test
    fun turning_something_on_widens_and_turning_it_off_does_not() {
        assertThat(EgressConsent.DownloadsOnly.widens(EgressConsent.None)).isTrue()
        assertThat(EgressConsent.None.widens(EgressConsent.DownloadsOnly)).isFalse()
        assertThat(EgressConsent.DownloadsAndReports.widens(EgressConsent.Destinations)).isTrue()
        assertThat(EgressConsent.DestinationsOnly.widens(EgressConsent.Destinations)).isFalse()
    }

    @Test
    fun a_sideways_change_widens_because_it_allows_something_new() {
        // Downloads for destinations: downloads are lost, but uploads are gained, so a refused write must not leave uploads allowed.
        assertThat(EgressConsent.DestinationsOnly.widens(EgressConsent.DownloadsOnly)).isTrue()
        assertThat(EgressConsent.DownloadsOnly.widens(EgressConsent.DestinationsOnly)).isTrue()
    }

    @Test
    fun the_same_consent_does_not_widen() {
        EgressConsent.entries.forEach { consent -> assertThat(consent.widens(consent)).isFalse() }
    }
}
