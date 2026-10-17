// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.database.UploadJobState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sends get a notice, what it says, and the percent it shows (phase 2.4, FR-SND-007). Pure values, so no device is needed. */
class UploadNoticeTest {
    private fun job(
        state: UploadJobState,
        done: Long = 0L,
        total: Long = 0L,
        name: String = "Invoice.pdf",
    ) = UploadJob(
        id = 1L,
        documentId = "doc-1",
        destinationId = "folder",
        contentHash = "h",
        displayName = name,
        state = state,
        inboxRemove = false,
        attempts = 1,
        remoteId = null,
        remoteSize = null,
        resumeToken = null,
        bytesDone = done,
        bytesTotal = total,
        reasonKey = null,
        nextAttemptAt = null,
        createdAt = 0L,
        updatedAt = 0L,
    )

    @Test
    fun `a queued, running or waiting send is a send in progress`() {
        for (state in listOf(UploadJobState.QUEUED, UploadJobState.RUNNING, UploadJobState.WAITING)) {
            assertTrue(state.name, UploadNotice.forJob(job(state), "Google Drive") is UploadNotice.Sending)
        }
    }

    @Test
    fun `a sent file says where it went`() {
        assertEquals(
            UploadNotice.Sent("Invoice.pdf", "Google Drive"),
            UploadNotice.forJob(job(UploadJobState.SENT), "Google Drive"),
        )
    }

    @Test
    fun `a failed send needs attention, and is not a sign-in`() {
        assertEquals(
            UploadNotice.NeedsAttention("Invoice.pdf", "Google Drive", signIn = false),
            UploadNotice.forJob(job(UploadJobState.FAILED), "Google Drive"),
        )
    }

    @Test
    fun `a send that needs a sign-in asks for one`() {
        assertEquals(
            UploadNotice.NeedsAttention("Invoice.pdf", "Google Drive", signIn = true),
            UploadNotice.forJob(job(UploadJobState.NEEDS_SIGN_IN), "Google Drive"),
        )
    }

    @Test
    fun `a cancelled send gets no notice, since the person cancelled it`() {
        assertNull(UploadNotice.forJob(job(UploadJobState.CANCELLED), "Google Drive"))
    }

    @Test
    fun `the percent sent is the whole part of the fraction`() {
        assertEquals(25, UploadNotice.percentOf(job(UploadJobState.RUNNING, done = 1L, total = 4L)))
        assertEquals(37, UploadNotice.percentOf(job(UploadJobState.RUNNING, done = 3L, total = 8L)))
        assertEquals(100, UploadNotice.percentOf(job(UploadJobState.RUNNING, done = 4L, total = 4L)))
    }

    @Test
    fun `the percent is clamped, and unknown while the total is not known`() {
        assertEquals(100, UploadNotice.percentOf(job(UploadJobState.RUNNING, done = 9L, total = 8L)))
        assertNull(UploadNotice.percentOf(job(UploadJobState.RUNNING, done = 0L, total = 0L)))
    }

    @Test
    fun `a sending notice carries the percent it was given`() {
        val notice = UploadNotice.forJob(job(UploadJobState.RUNNING, done = 1L, total = 2L), "Google Drive")
        assertEquals(UploadNotice.Sending("Invoice.pdf", "Google Drive", percent = 50), notice)
    }
}

/** Whether the app asks for permission to post notifications before the first send (FR-SND-007). */
class NotificationPermissionTest {
    @Test
    fun `before API 33 no permission is needed, so none is asked for`() {
        assertFalse(NotificationPermission.shouldAsk(sdkInt = 26, granted = false, asked = false))
        assertFalse(NotificationPermission.shouldAsk(sdkInt = 32, granted = false, asked = false))
    }

    @Test
    fun `from API 33 the permission is asked for when it is not granted and has not been asked for`() {
        assertTrue(NotificationPermission.shouldAsk(sdkInt = 33, granted = false, asked = false))
        assertTrue(NotificationPermission.shouldAsk(sdkInt = 34, granted = false, asked = false))
    }

    @Test
    fun `a granted permission, or one already asked for, is not asked for again`() {
        assertFalse(NotificationPermission.shouldAsk(sdkInt = 34, granted = true, asked = false))
        assertFalse(NotificationPermission.shouldAsk(sdkInt = 34, granted = false, asked = true))
    }
}
