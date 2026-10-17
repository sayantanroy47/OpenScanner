// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.versions

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * The version-retention settings file (FR-LIB-012): its defaults, the counts the Settings row can store, and how the file is
 * read back. The settings store writes the same JSON shape the app writes, so a round trip here is the file's round trip.
 */
class VersionSettingsTest {
    // The factory's own Json settings, so the test reads a file the way the app does.
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `the default keeps ten versions and removes none by age, which is what the app did before the setting`() {
        assertThat(VersionSettings.Default.keep).isEqualTo(10)
        assertThat(VersionSettings.Default.removeOlderThanAgeLimit).isFalse()
        assertThat(VersionSettings.DEFAULT_KEEP).isEqualTo(10)
    }

    @Test
    fun `the row offers the last 5, 10, 25 and 50, and all`() {
        assertThat(VersionSettings.KEEP_CHOICES).containsExactly(5, 10, 25, 50).inOrder()
        assertThat(VersionSettings.KEEP_ALL).isEqualTo(500)
    }

    @Test
    fun `a count is offered only when the row can store it`() {
        assertThat(VersionSettings.isOffered(25)).isTrue()
        assertThat(VersionSettings.isOffered(VersionSettings.KEEP_ALL)).isTrue()
        assertThat(VersionSettings.isOffered(7)).isFalse()
        assertThat(VersionSettings.isOffered(0)).isFalse()
    }

    @Test
    fun `the age limit is thirty days`() {
        assertThat(VersionSettings.AGE_LIMIT_DAYS).isEqualTo(30)
    }

    @Test
    fun `settings survive a write and a read unchanged`() {
        val chosen = VersionSettings(keep = 25, removeOlderThanAgeLimit = true)

        val text = json.encodeToString(VersionSettings.serializer(), chosen)
        val back = json.decodeFromString(VersionSettings.serializer(), text)

        assertThat(back).isEqualTo(chosen)
    }

    @Test
    fun `a file written by an older build with fields missing reads with the defaults for them`() {
        val back = json.decodeFromString(VersionSettings.serializer(), "{}")

        assertThat(back).isEqualTo(VersionSettings.Default)
    }

    @Test
    fun `a field from a newer build is ignored rather than failing the read`() {
        val back = json.decodeFromString(
            VersionSettings.serializer(),
            """{"keep":50,"removeOlderThanAgeLimit":false,"futureField":"x"}""",
        )

        assertThat(back.keep).isEqualTo(50)
    }

    @Test
    fun `text that is not settings fails to read, which the store turns into the defaults`() {
        var failed = false
        try {
            json.decodeFromString(VersionSettings.serializer(), "not json")
        } catch (expected: SerializationException) {
            failed = true
        }

        assertThat(failed).isTrue()
    }
}
