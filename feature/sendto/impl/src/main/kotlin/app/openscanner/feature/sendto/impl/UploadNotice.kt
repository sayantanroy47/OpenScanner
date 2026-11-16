// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.database.UploadJobState

/**
 * What a send's notification says about it, as a value (phase 2.4, FR-SND-007).
 *
 * The notification is built from this, so which states get a notice, and what the words are about, is decided and tested
 * without a device. A send that was cancelled gets no notice at all: the person did that and does not need telling.
 */
sealed interface UploadNotice {
    val name: String
    val destination: String

    /** A send in progress. [percent] is null while the size is not known yet. */
    data class Sending(
        override val name: String,
        override val destination: String,
        val percent: Int?,
    ) : UploadNotice

    /** The file is at the destination. */
    data class Sent(override val name: String, override val destination: String) : UploadNotice

    /**
     * The send failed, or the destination needs the person to sign in. [signIn] tells the two apart, because the words and the
     * next step differ: a sign-in is one tap, a failure is read in the Sending list.
     */
    data class NeedsAttention(
        override val name: String,
        override val destination: String,
        val signIn: Boolean,
    ) : UploadNotice

    companion object {
        /** The notice for [job], sent to [destination] (the name it shows), or null when the state gets none. */
        fun forJob(job: UploadJob, destination: String): UploadNotice? = when (job.state) {
            UploadJobState.QUEUED, UploadJobState.RUNNING, UploadJobState.WAITING -> {
                Sending(job.displayName, destination, percentOf(job))
            }

            UploadJobState.SENT -> {
                Sent(job.displayName, destination)
            }

            UploadJobState.FAILED -> {
                NeedsAttention(job.displayName, destination, signIn = false)
            }

            UploadJobState.NEEDS_SIGN_IN -> {
                NeedsAttention(job.displayName, destination, signIn = true)
            }

            UploadJobState.CANCELLED -> {
                null
            }
        }

        /** The whole percent sent, from 0 to 100, or null while the total size is not known. */
        fun percentOf(job: UploadJob): Int? = job.progress?.let { (it * PERCENT).toInt().coerceIn(0, PERCENT) }

        const val PERCENT = 100
    }
}

/**
 * Whether the app should ask for permission to post notifications before the first send is queued (FR-SND-007).
 *
 * Android asks for the permission only from API 33; before that a notification needs no permission and nothing is asked. The
 * question is asked once: [asked] is kept in the send settings, so a person who said no is not asked again on every send.
 */
object NotificationPermission {
    /** The first API level that needs the runtime permission. */
    const val RUNTIME_FROM_API = 33

    fun shouldAsk(sdkInt: Int, granted: Boolean, asked: Boolean): Boolean =
        sdkInt >= RUNTIME_FROM_API && !granted && !asked
}
