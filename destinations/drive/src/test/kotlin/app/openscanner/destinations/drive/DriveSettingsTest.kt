// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DriveSettingsTest {
    @Test
    fun `the redirect scheme is the reversed client id`() {
        assertThat(DriveSettings.schemeFor("123-abc.apps.googleusercontent.com"))
            .isEqualTo("com.googleusercontent.apps.123-abc")
    }

    @Test
    fun `a client id given without Google's suffix gives the same scheme`() {
        assertThat(DriveSettings.schemeFor("123-abc")).isEqualTo("com.googleusercontent.apps.123-abc")
    }

    @Test
    fun `the scheme is lower case, as an intent filter needs`() {
        assertThat(DriveSettings.schemeFor("123-ABC.apps.googleusercontent.com"))
            .isEqualTo("com.googleusercontent.apps.123-abc")
    }

    @Test
    fun `the redirect uri is the scheme with the oauth2redirect path`() {
        val settings = DriveSettings("123-abc.apps.googleusercontent.com")

        assertThat(settings.redirectUri).isEqualTo("com.googleusercontent.apps.123-abc:/oauth2redirect")
    }

    @Test
    fun `an empty or blank client id is not configured`() {
        assertThat(DriveSettings("").isConfigured).isFalse()
        assertThat(DriveSettings("   ").isConfigured).isFalse()
        assertThat(DriveSettings("").redirectScheme).isEqualTo(DriveSettings.UNCONFIGURED_SCHEME)
    }

    @Test
    fun `the defaults are Google's real endpoints over TLS`() {
        val settings = DriveSettings("id")

        assertThat(settings.authorizationEndpoint).isEqualTo("https://accounts.google.com/o/oauth2/v2/auth")
        assertThat(settings.tokenEndpoint).isEqualTo("https://oauth2.googleapis.com/token")
        assertThat(settings.apiBase).isEqualTo("https://www.googleapis.com/drive/v3")
        assertThat(settings.uploadBase).isEqualTo("https://www.googleapis.com/upload/drive/v3")
    }

    @Test
    fun `the build's scheme agrees with the Kotlin derivation`() {
        // build.gradle.kts derives the manifest's scheme; DriveSettings derives the redirect uri. They must agree, or
        // Google redirects to a scheme no activity declares.
        assertThat(BuildConfig.DRIVE_REDIRECT_SCHEME).isEqualTo(DriveSettings.schemeFor(BuildConfig.DRIVE_CLIENT_ID))
        assertThat(DriveSettings.fromBuildConfig().redirectScheme).isEqualTo(BuildConfig.DRIVE_REDIRECT_SCHEME)
    }
}
