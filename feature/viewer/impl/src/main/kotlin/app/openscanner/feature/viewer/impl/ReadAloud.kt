// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.openscanner.engine.pdf.viewer.reflow.ReflowBlock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A span of one reflow block that is spoken as one utterance. [start] and [end] are UTF-16 offsets into the block's text. */
internal data class Utterance(val block: Int, val start: Int, val end: Int)

/**
 * Cuts reflow text into utterances (FR-OCR-017, FR-VWR-010): at sentence ends, and at a space once a piece reaches
 * [MAX_UTTERANCE_CHARS], because a speech engine takes a bounded text per call. Every utterance is a span of one block, so a word
 * the engine reports can be found again in the block and on the page.
 */
internal object ReadAloudPlan {
    const val MAX_UTTERANCE_CHARS: Int = 3000

    /** The utterances of [blocks] from block [fromBlock] on, in reading order. */
    fun utterances(blocks: List<ReflowBlock>, fromBlock: Int = 0): List<Utterance> {
        val out = ArrayList<Utterance>()
        for (index in blocks.indices) {
            if (index < fromBlock) continue
            out += split(index, blocks[index].text)
        }
        return out
    }

    /** One block's text cut into sentences, then into pieces no longer than the limit. Blank spans are not spoken. */
    internal fun split(block: Int, text: String): List<Utterance> {
        val out = ArrayList<Utterance>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val sentenceEnd = (ch == '.' || ch == '!' || ch == '?' || ch == ';') &&
                (i + 1 == text.length || text[i + 1].isWhitespace())
            if (sentenceEnd || i + 1 - start >= MAX_UTTERANCE_CHARS) {
                var end = i + 1
                if (!sentenceEnd) {
                    // Too long for one call: cut at the last space before the limit, or at the limit.
                    val space = text.lastIndexOf(' ', startIndex = end - 1).takeIf { it > start }
                    end = space?.plus(1) ?: end
                }
                add(out, block, text, start, end)
                // The next utterance begins at its first word, not at the space that separated the sentences.
                start = end
                while (start < text.length && text[start].isWhitespace()) start++
                i = start
                continue
            }
            i++
        }
        add(out, block, text, start, text.length)
        return out
    }

    private fun add(out: MutableList<Utterance>, block: Int, text: String, start: Int, end: Int) {
        if (text.substring(start, end).isBlank()) return
        out += Utterance(block, start, end)
    }
}

/** The speech engine, as the controller uses it. The Android engine is [AndroidSpeaker]; tests use a fake. */
internal interface Speaker {
    /** The engine has its voices and can speak. */
    val ready: Boolean

    /** Voices the engine can speak with, by name. */
    fun voiceNames(): List<String>

    /** Speaks [text] now, replacing what was being said. Progress is reported to the listener under [id]. */
    fun speak(id: String, text: String, rate: Float, voice: String?)

    fun stop()

    fun setListener(listener: Listener?)

    fun release()

    interface Listener {
        fun onReady(ready: Boolean)
        fun onStarted(id: String)
        /** A word is being spoken: [start] and [end] are offsets into the text passed to [speak]. */
        fun onRange(id: String, start: Int, end: Int)
        fun onDone(id: String)
        fun onFailed(id: String)
    }
}

/** Where read aloud is. [block] and [start]/[end] locate the word being spoken in the reflow text; -1 when nothing is. */
internal data class ReadAloudUi(
    val status: ReadAloudStatus = ReadAloudStatus.IDLE,
    val rate: Float = 1f,
    val voice: String? = null,
    val voices: List<String> = emptyList(),
    val block: Int = -1,
    val start: Int = -1,
    val end: Int = -1,
)

internal enum class ReadAloudStatus { UNAVAILABLE, IDLE, SPEAKING, PAUSED }

/**
 * Reads reflow text aloud, with the word being spoken located for the screen (FR-VWR-010, FR-OCR-017).
 *
 * The speech engine has no pause, so pausing stops it and remembers the offset; resuming speaks from that offset. A callback from
 * an utterance that is no longer current (the person skipped, changed speed, or paused) is ignored, by its id. Speed and voice
 * changes take effect at once, from the word being spoken.
 */
internal class ReadAloudController(
    private val speaker: Speaker,
    private val blocks: List<ReflowBlock>,
) : Speaker.Listener {
    private val mutable = MutableStateFlow(ReadAloudUi(voices = speaker.voiceNames()))
    val state: StateFlow<ReadAloudUi> = mutable.asStateFlow()

    private var plan: List<Utterance> = emptyList()
    private var index = 0
    private var offset = 0
    private var spokenFrom = 0
    private var generation = 0
    private var currentId: String? = null

    init {
        // The engine starts in the background: until it reports, the controller is idle, and play() says so if it is not ready.
        speaker.setListener(this)
    }

    /** Starts from [fromBlock] (the reflow block the person is at). Nothing happens when the engine is not ready or there is no text. */
    fun play(fromBlock: Int = 0) {
        if (!speaker.ready) {
            mutable.update { it.copy(status = ReadAloudStatus.UNAVAILABLE) }
            return
        }
        plan = ReadAloudPlan.utterances(blocks, fromBlock)
        if (plan.isEmpty()) return
        index = 0
        offset = plan[0].start
        speakCurrent()
    }

    /** Stops speaking and keeps the place, so [resume] carries on from the word where it stopped. */
    fun pause() {
        if (mutable.value.status != ReadAloudStatus.SPEAKING) return
        currentId = null
        speaker.stop()
        mutable.update { it.copy(status = ReadAloudStatus.PAUSED) }
    }

    fun resume() {
        if (mutable.value.status != ReadAloudStatus.PAUSED) return
        speakCurrent()
    }

    /** Stops and forgets the place: the next [play] starts again from where it is asked to. */
    fun stop() {
        currentId = null
        speaker.stop()
        plan = emptyList()
        mutable.update { it.copy(status = statusWhenStopped(), block = -1, start = -1, end = -1) }
    }

    /** Changes the speed. A speech in progress carries on from its current word at the new speed. */
    fun setRate(rate: Float) {
        val clamped = rate.coerceIn(MIN_RATE, MAX_RATE)
        mutable.update { it.copy(rate = clamped) }
        if (mutable.value.status == ReadAloudStatus.SPEAKING) speakCurrent()
    }

    /** Changes the voice by name, or back to the engine's default with null. */
    fun setVoice(name: String?) {
        mutable.update { it.copy(voice = name) }
        if (mutable.value.status == ReadAloudStatus.SPEAKING) speakCurrent()
    }

    /** Releases the engine. The controller is not used afterwards. */
    fun close() {
        currentId = null
        speaker.setListener(null)
        speaker.release()
    }

    override fun onReady(ready: Boolean) {
        mutable.update {
            it.copy(
                status = if (ready) ReadAloudStatus.IDLE else ReadAloudStatus.UNAVAILABLE,
                voices = speaker.voiceNames(),
            )
        }
    }

    override fun onStarted(id: String) = Unit

    override fun onRange(id: String, start: Int, end: Int) {
        if (id != currentId) return
        val current = plan.getOrNull(index) ?: return
        // The engine reports offsets into the text it was given, which began at [spokenFrom] in the block.
        val absoluteStart = minOf(spokenFrom + start, current.end)
        val absoluteEnd = minOf(spokenFrom + end, current.end)
        offset = absoluteStart
        mutable.update { it.copy(block = current.block, start = absoluteStart, end = absoluteEnd) }
    }

    override fun onDone(id: String) {
        if (id != currentId) return
        index++
        val next = plan.getOrNull(index)
        if (next == null) {
            currentId = null
            plan = emptyList()
            mutable.update { it.copy(status = ReadAloudStatus.IDLE, block = -1, start = -1, end = -1) }
            return
        }
        offset = next.start
        speakCurrent()
    }

    override fun onFailed(id: String) {
        if (id != currentId) return
        currentId = null
        plan = emptyList()
        mutable.update { it.copy(status = statusWhenStopped(), block = -1, start = -1, end = -1) }
    }

    private fun statusWhenStopped(): ReadAloudStatus =
        if (speaker.ready) ReadAloudStatus.IDLE else ReadAloudStatus.UNAVAILABLE

    /** Speaks from [offset] to the end of the current utterance, under a new id. */
    private fun speakCurrent() {
        val current = plan.getOrNull(index) ?: return
        val from = maxOf(offset, current.start)
        if (from >= current.end) return
        val text = blocks[current.block].text.substring(from, current.end)
        generation++
        val id = "os-$generation"
        currentId = id
        spokenFrom = from
        speaker.speak(id, text, mutable.value.rate, mutable.value.voice)
        mutable.update {
            it.copy(status = ReadAloudStatus.SPEAKING, block = current.block, start = from, end = from)
        }
    }

    companion object {
        const val MIN_RATE: Float = 0.5f
        const val MAX_RATE: Float = 2f
    }
}

/** Android's text-to-speech engine behind [Speaker]. The engine starts asynchronously; [Speaker.Listener.onReady] says when. */
internal class AndroidSpeaker(context: Context) : Speaker {
    private var listener: Speaker.Listener? = null
    private var isReady = false
    private var engine: TextToSpeech? = null

    /**
     * The engine reports from its own thread, and the controller is read and written on the main thread only. Every report is
     * posted to the main thread in the order it arrives, so the controller never sees two of them at once.
     */
    private val main = Handler(Looper.getMainLooper())

    private fun onMain(report: (Speaker.Listener) -> Unit) {
        main.post { listener?.let(report) }
    }

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            main.post {
                isReady = status == TextToSpeech.SUCCESS
                listener?.onReady(isReady)
            }
        }
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                utteranceId?.let { id -> onMain { it.onStarted(id) } }
            }

            override fun onDone(utteranceId: String?) {
                utteranceId?.let { id -> onMain { it.onDone(id) } }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                utteranceId?.let { id -> onMain { it.onFailed(id) } }
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                utteranceId?.let { id -> onMain { it.onRange(id, start, end) } }
            }
        })
    }

    override val ready: Boolean get() = isReady

    override fun voiceNames(): List<String> = engine?.voices?.map { it.name }?.sorted().orEmpty()

    override fun speak(id: String, text: String, rate: Float, voice: String?) {
        val tts = engine ?: return
        tts.setSpeechRate(rate)
        if (voice != null) tts.voices?.firstOrNull { it.name == voice }?.let { tts.voice = it }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    override fun stop() {
        engine?.stop()
    }

    override fun setListener(listener: Speaker.Listener?) {
        this.listener = listener
    }

    override fun release() {
        engine?.stop()
        engine?.shutdown()
        engine = null
    }
}
