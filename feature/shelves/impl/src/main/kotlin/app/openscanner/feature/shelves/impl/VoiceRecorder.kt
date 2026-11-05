// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** A finished recording: the temporary file it was written to, and how long it ran. */
internal data class Recording(val file: File, val durationMs: Long)

/**
 * Records a voice note with the microphone (M2 6.6, FR-LIB-014).
 *
 * The recording goes to the app's cache first, as AAC in an MP4 container; [NoteRepository.addVoice] copies it into the document's folder and
 * removes it. Nothing is recorded until [start] is called, which the screen does only after the person has granted the microphone permission
 * at the moment they first ask for a voice note.
 */
internal class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt: Long = 0L

    /** True while a recording is running. */
    val isRecording: Boolean get() = recorder != null

    /**
     * Starts recording. False when the microphone could not be opened, in which case nothing is left behind. Opening the microphone can
     * block for a long time on a busy device, so it is done on the IO dispatcher and not on the caller's (library-organise #22).
     */
    suspend fun start(): Boolean {
        if (recorder != null) return true
        val folder = File(context.cacheDir, VOICE_FOLDER).apply { mkdirs() }
        val target = File(folder, "${UUID.randomUUID()}.m4a")
        val candidate = newRecorder()
        val opened = withContext(Dispatchers.IO) {
            try {
                candidate.setAudioSource(MediaRecorder.AudioSource.MIC)
                candidate.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                candidate.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                candidate.setAudioEncodingBitRate(BIT_RATE)
                candidate.setAudioSamplingRate(SAMPLING_RATE)
                candidate.setOutputFile(target.absolutePath)
                candidate.prepare()
                candidate.start()
                true
            } catch (refused: Exception) {
                // prepare() reports a busy microphone or an unwritable file as an IOException, and start() reports a refused
                // recorder as an IllegalStateException; both mean the note cannot be taken, so none of them may reach the screen.
                candidate.release()
                target.delete()
                false
            }
        }
        if (!opened) return false
        recorder = candidate
        file = target
        startedAt = SystemClock.elapsedRealtime()
        return true
    }

    /**
     * Stops the recording and returns it. Null when nothing was running, or when the recorder refused to finish (a recording stopped
     * within a moment of starting often is refused); the file is removed in that case.
     */
    fun stop(): Recording? {
        val running = recorder ?: return null
        val target = file
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        recorder = null
        file = null
        return try {
            running.stop()
            running.release()
            target?.let { Recording(it, elapsed) }
        } catch (refused: RuntimeException) {
            running.release()
            target?.delete()
            null
        }
    }

    /** Stops and throws the recording away, for when the screen leaves while recording. */
    fun cancel() {
        val running = recorder ?: return
        recorder = null
        runCatching { running.stop() }
        running.release()
        file?.delete()
        file = null
    }

    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

    private companion object {
        const val VOICE_FOLDER = "voice"
        const val BIT_RATE = 64_000
        const val SAMPLING_RATE = 44_100
    }
}

/** Plays one voice note at a time. Starting another stops the first. */
internal class VoicePlayer {
    private var player: MediaPlayer? = null

    /** Counts the play requests: a file that finishes preparing after a newer request is dropped, so the last note asked for plays. */
    private var request = 0

    /**
     * Starts [path]. [onFinished] runs when it ends, or when it cannot be played. The file is prepared on the IO dispatcher, since reading
     * and decoding it can block (library-organise #22).
     */
    suspend fun play(path: String, onFinished: () -> Unit) {
        request++
        val mine = request
        stop()
        val next = MediaPlayer()
        val ready = try {
            withContext(Dispatchers.IO) {
                try {
                    next.setDataSource(path)
                    next.prepare()
                    true
                } catch (refused: Exception) {
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            next.release()
            throw cancelled
        }
        if (mine != request) {
            // A newer note was asked for while this one prepared: this player is never started.
            next.release()
            return
        }
        stop()
        if (!ready) {
            next.release()
            onFinished()
            return
        }
        next.setOnCompletionListener {
            stop()
            onFinished()
        }
        next.setOnErrorListener { _, _, _ ->
            stop()
            onFinished()
            true
        }
        next.start()
        player = next
    }

    /** Stops whatever is playing and releases it. */
    fun stop() {
        val current = player ?: return
        player = null
        runCatching { current.stop() }
        current.release()
    }
}
