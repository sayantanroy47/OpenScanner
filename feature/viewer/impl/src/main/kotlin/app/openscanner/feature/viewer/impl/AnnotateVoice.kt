// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Records a voice comment with the microphone (FR-ANN-010). The recording goes to the app's cache as AAC in an MP4 container; when it
 * stops, the bytes are read back and the file is removed, so the cache keeps nothing. The approach follows the voice note recorder of
 * the shelves feature, which this module does not depend on.
 *
 * Nothing is recorded until [start] is called, which the panel does only after the person has granted the microphone permission.
 */
internal class VoiceCommentRecorder(private val context: Context) {
    /**
     * Guards [recorder] and [file]. A stop, which runs on the IO thread, and a cancel, which runs on the main thread, can both come
     * while the recorder is in use; the lock makes only one of them take it, so it is stopped and released once.
     */
    private val lock = Any()
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    /**
     * Set by [close]. A start that is still preparing when the panel has gone is stopped at once, so the microphone is never left
     * recording with no screen to stop it.
     */
    @Volatile
    private var closed = false

    /** Starts recording. False when the microphone could not be opened, or the recorder was closed meanwhile; nothing is left behind. */
    fun start(): Boolean {
        if (synchronized(lock) { recorder != null }) return true
        val target = File(folder(), "${UUID.randomUUID()}.m4a")
        val candidate = newRecorder()
        return try {
            candidate.setAudioSource(MediaRecorder.AudioSource.MIC)
            candidate.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            candidate.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            candidate.setAudioEncodingBitRate(BIT_RATE)
            candidate.setAudioSamplingRate(SAMPLING_RATE)
            candidate.setOutputFile(target.absolutePath)
            candidate.prepare()
            candidate.start()
            val kept = synchronized(lock) {
                if (closed) {
                    false
                } else {
                    recorder = candidate
                    file = target
                    true
                }
            }
            if (!kept) {
                runCatching { candidate.stop() }
                candidate.release()
                target.delete()
            }
            kept
        } catch (refused: IOException) {
            candidate.release()
            target.delete()
            false
        } catch (refused: RuntimeException) {
            candidate.release()
            target.delete()
            false
        }
    }

    /**
     * Stops the recording and returns its bytes, and removes the file. Empty when nothing was running, or when the recorder refused to
     * finish (a recording stopped within a moment of starting often is refused).
     */
    fun stop(): ByteArray {
        val (running, target) = take() ?: return ByteArray(0)
        val bytes = runCatching {
            running.stop()
            target?.readBytes()
        }.getOrNull() ?: ByteArray(0)
        running.release()
        target?.delete()
        return bytes
    }

    /** Stops and throws the recording away: the person cancels it. */
    fun cancel() {
        val (running, target) = take() ?: return
        runCatching { running.stop() }
        running.release()
        target?.delete()
    }

    /**
     * Throws away any recording and refuses every start after it: the panel calls it when it leaves the screen, so a start that is still
     * preparing on another thread is stopped as soon as it begins.
     */
    fun close() {
        closed = true
        cancel()
    }

    /**
     * Takes the recorder and its file out of this recorder, so the caller alone stops and releases them: a stop and a cancel that
     * overlap cannot both use the same recorder. Null when nothing is running.
     */
    private fun take(): Pair<MediaRecorder, File?>? = synchronized(lock) {
        val running = recorder ?: return null
        val target = file
        recorder = null
        file = null
        running to target
    }

    private fun folder(): File = File(context.cacheDir, FOLDER).apply { mkdirs() }

    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
}

/**
 * Plays a voice comment (FR-ANN-010) from a temporary copy of its bytes, which is removed when playback ends, stops, or the player is
 * released. One comment plays at a time.
 */
internal class VoiceCommentPlayer(private val context: Context) {
    /** Guards [player], [file] and [stops]: a start runs on the IO thread while a stop can come from the main thread. */
    private val lock = Any()
    private var player: MediaPlayer? = null
    private var file: File? = null

    /** Counts the stops. A start that a stop overtook while its copy was prepared does not play, so a clip stopped at once stays silent. */
    private var stops = 0

    /** Starts [audio]. [onFinished] runs when it ends or cannot be played. False when it could not start. */
    fun play(audio: ByteArray, onFinished: () -> Unit): Boolean {
        stop()
        val generation = synchronized(lock) { stops }
        val folder = File(context.cacheDir, FOLDER).apply { mkdirs() }
        val target = File(folder, "${UUID.randomUUID()}.m4a")
        val next = MediaPlayer()
        val ready = try {
            target.writeBytes(audio)
            next.setDataSource(target.absolutePath)
            next.setOnCompletionListener {
                stop()
                onFinished()
            }
            next.setOnErrorListener { _, _, _ ->
                stop()
                onFinished()
                true
            }
            next.prepare()
            true
        } catch (refused: IOException) {
            false
        } catch (refused: RuntimeException) {
            false
        }
        val kept = ready && synchronized(lock) {
            if (stops != generation) {
                false
            } else {
                player = next
                file = target
                true
            }
        }
        if (!kept) {
            abandon(next, target)
            // A stop that came while the copy was prepared ended this start on purpose: that is not a failure to play.
            return synchronized(lock) { stops != generation }
        }
        return try {
            next.start()
            true
        } catch (refused: RuntimeException) {
            stop()
            false
        }
    }

    /** Stops whatever is playing or starting, and removes its copy. */
    fun stop() {
        val (current, copy) = synchronized(lock) {
            stops++
            val taken = player to file
            player = null
            file = null
            taken
        }
        if (current != null) {
            runCatching { current.stop() }
            current.release()
        }
        copy?.delete()
    }

    private fun abandon(next: MediaPlayer, target: File) {
        next.release()
        target.delete()
    }
}

/** The elapsed time of a recording as a clock reads it: minutes, a colon, and two digits of seconds. */
internal fun formatElapsed(seconds: Int): String {
    val clamped = seconds.coerceAtLeast(0)
    return "${clamped / SECONDS_PER_MINUTE}:${(clamped % SECONDS_PER_MINUTE).toString().padStart(2, '0')}"
}

private const val FOLDER = "annotate-voice"
private const val BIT_RATE = 64_000
private const val SAMPLING_RATE = 44_100
private const val SECONDS_PER_MINUTE = 60
