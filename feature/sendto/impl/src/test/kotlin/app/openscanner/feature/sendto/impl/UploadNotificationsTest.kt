// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openscanner.feature.sendto.api.DestinationIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The send notifications as the system receives them (phase 2.4, FR-SND-007): the quiet progress notice that is a foreground
 * notice, and the result notices the system posts only when the permission allows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class UploadNotificationsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notifications = UploadNotifications(context)

    private fun manager() = shadowOf(context.getSystemService(NotificationManager::class.java))

    private fun posted() = manager().allNotifications

    private fun titleOf(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    @Test
    fun `a send in progress is an ongoing foreground notice with its percent`() {
        val info = notifications.progress(UploadNotice.Sending("Invoice.pdf", "Google Drive", percent = 40))
        assertEquals(UploadNotifications.PROGRESS_ID, info.notificationId)
        assertTrue(info.notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(UploadNotifications.CHANNEL_PROGRESS, info.notification.channelId)
        assertEquals(40, info.notification.extras.getInt(Notification.EXTRA_PROGRESS))
        assertFalse(info.notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals("Sending Invoice.pdf", titleOf(info.notification))
    }

    @Test
    fun `a send whose size is not known yet shows an indeterminate progress`() {
        val info = notifications.progress(UploadNotice.Sending("Invoice.pdf", "Google Drive", percent = null))
        assertTrue(info.notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }

    @Test
    fun `a sent file is announced once, on the results channel, in the words for its destination`() {
        notifications.post(7L, UploadNotice.Sent("Invoice.pdf", "Google Drive"))
        assertEquals(1, posted().size)
        val notification = requireNotNull(manager().getNotification(UploadNotifications.resultIdFor(7L)))
        assertEquals(UploadNotifications.CHANNEL_RESULTS, notification.channelId)
        assertEquals("Sent to Google Drive", titleOf(notification))
        assertNotNull(notification.contentIntent)
    }

    @Test
    fun `a failed send says it could not be sent, and points at the Sending list`() {
        notifications.post(8L, UploadNotice.NeedsAttention("Invoice.pdf", "Google Drive", signIn = false))
        assertEquals("Could not share Invoice.pdf", titleOf(posted().single()))
    }

    @Test
    fun `a send that needs a sign-in asks for one in its own words`() {
        notifications.post(9L, UploadNotice.NeedsAttention("Invoice.pdf", "Google Drive", signIn = true))
        assertEquals("Sign in to Google Drive", titleOf(posted().single()))
    }

    @Test
    fun `a send in progress is never posted as a result`() {
        notifications.post(10L, UploadNotice.Sending("Invoice.pdf", "Google Drive", percent = 10))
        assertTrue(posted().isEmpty())
    }

    @Test
    fun `no notice is posted for a send that has no notice`() {
        notifications.post(11L, null)
        assertTrue(posted().isEmpty())
    }

    @Test
    @Config(sdk = [33])
    fun `without the notification permission from API 33 nothing is posted`() {
        assertFalse(notifications.canPost())
        notifications.post(12L, UploadNotice.Sent("Invoice.pdf", DestinationIds.DRIVE))
        assertTrue(posted().isEmpty())
    }

    @Test
    fun `each send has its own result notification`() {
        assertNotEquals(UploadNotifications.resultIdFor(1L), UploadNotifications.resultIdFor(2L))
    }
}
