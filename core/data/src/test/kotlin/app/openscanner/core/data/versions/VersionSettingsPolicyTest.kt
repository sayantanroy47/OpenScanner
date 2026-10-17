// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.versions

import app.openscanner.core.datastore.versions.VersionSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * The Settings choice becomes the retention policy the versioning service applies (FR-LIB-012). The mapping is what makes the
 * setting real: a wrong count here keeps the wrong number of versions for every document, silently.
 */
class VersionSettingsPolicyTest {
    @Test
    fun `the default setting is the policy that was hard-wired before the setting existed`() {
        assertThat(VersionSettings.Default.toRetentionPolicy()).isEqualTo(RetentionPolicy.DEFAULT)
    }

    @Test
    fun `each count the row offers keeps exactly that many versions`() {
        VersionSettings.KEEP_CHOICES.forEach { count ->
            assertThat(VersionSettings(keep = count).toRetentionPolicy().keepLast).isEqualTo(count)
        }
    }

    @Test
    fun `all keeps the policy's ceiling, which is the same number the policy declares`() {
        assertThat(VersionSettings(keep = VersionSettings.KEEP_ALL).toRetentionPolicy().keepLast)
            .isEqualTo(RetentionPolicy.MAX_KEEP_LAST)
        assertThat(VersionSettings.KEEP_ALL).isEqualTo(RetentionPolicy.MAX_KEEP_LAST)
    }

    @Test
    fun `no age limit is set when the toggle is off`() {
        assertThat(VersionSettings(removeOlderThanAgeLimit = false).toRetentionPolicy().maxAgeDays).isNull()
    }

    @Test
    fun `the age limit is thirty days when the toggle is on`() {
        val policy = VersionSettings(removeOlderThanAgeLimit = true).toRetentionPolicy()

        assertThat(policy.maxAgeDays).isEqualTo(30)
        assertThat(policy.keepLast).isEqualTo(VersionSettings.DEFAULT_KEEP)
    }

    @Test
    fun `a count below one is clamped to one, so a stored zero keeps the newest version`() {
        assertThat(VersionSettings(keep = 0).toRetentionPolicy().keepLast).isEqualTo(1)
        assertThat(VersionSettings(keep = -4).toRetentionPolicy().keepLast).isEqualTo(1)
    }

    @Test
    fun `a count above the ceiling is clamped to the ceiling rather than throwing`() {
        assertThat(VersionSettings(keep = 9_999).toRetentionPolicy().keepLast).isEqualTo(RetentionPolicy.MAX_KEEP_LAST)
    }

    @Test
    fun `the mapped policy removes the versions beyond the chosen count, oldest first`() {
        val now = TimeUnit.DAYS.toMillis(100)
        val versions = (1..8).map { day ->
            VersionRecord(
                id = "v$day",
                documentId = "doc",
                tool = "edit-pages",
                createdAt = now - TimeUnit.DAYS.toMillis((8 - day).toLong()),
                sizeBytes = 10L,
            )
        }

        val victims = VersionSettings(keep = 5).toRetentionPolicy().victims(versions, now)

        assertThat(victims.map { it.id }).containsExactly("v1", "v2", "v3").inOrder()
    }

    @Test
    fun `the age toggle removes a version older than thirty days even when the count would keep it`() {
        val now = TimeUnit.DAYS.toMillis(100)
        val versions = listOf(
            VersionRecord("new", "doc", "edit-pages", now - TimeUnit.DAYS.toMillis(1), 10L),
            VersionRecord("old", "doc", "edit-pages", now - TimeUnit.DAYS.toMillis(40), 10L),
        )

        val victims = VersionSettings(keep = 50, removeOlderThanAgeLimit = true).toRetentionPolicy().victims(versions, now)

        assertThat(victims.map { it.id }).containsExactly("old")
    }
}
