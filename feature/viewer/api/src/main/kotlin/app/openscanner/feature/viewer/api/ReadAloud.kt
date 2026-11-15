// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.api

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.BreakIterator
import java.util.Locale

/** A span of one reflow block that is spoken as one utterance. [start] and [end] are UTF-16 offsets into the block's text. */
data class Utterance(val block: Int, val start: Int, val end: Int)

/**
 * Cuts reflow text into utterances (FR-OCR-017, FR-VWR-010): at sentence ends, and at a space once a piece reaches
 * [MAX_UTTERANCE_CHARS], because a speech engine takes a bounded text per call. Every utterance is a span of one block, so a word
 * the engine reports can be found again in the block and on the page.
 *
 * Sentence ends come from the platform's sentence breaker for the text's language, and a full stop after a title or a Latin
 * abbreviation does not end a sentence (A7b-016). A sentence's trailing spaces are not spoken.
 */
object ReadAloudPlan {
    const val MAX_UTTERANCE_CHARS: Int = 3000

    /** Words that take a full stop without ending a sentence: titles and Latin abbreviations. A single capital and a stop is an initial. */
    private val ABBREVIATIONS = setOf("Dr", "Mr", "Mrs", "Ms", "Mx", "Prof", "St", "Jr", "Sr", "vs", "Fig", "e.g", "i.e")

    /** The language of the scripts that name one language. Latin and Cyrillic are shared by many languages, so they name none. */
    private val SCRIPT_LANGUAGES: Map<Character.UnicodeScript, Locale> = mapOf(
        Character.UnicodeScript.DEVANAGARI to Locale.forLanguageTag("hi"),
        Character.UnicodeScript.ARABIC to Locale.forLanguageTag("ar"),
        Character.UnicodeScript.HAN to Locale.forLanguageTag("zh"),
        Character.UnicodeScript.HANGUL to Locale.forLanguageTag("ko"),
        Character.UnicodeScript.HIRAGANA to Locale.forLanguageTag("ja"),
        Character.UnicodeScript.KATAKANA to Locale.forLanguageTag("ja"),
        Character.UnicodeScript.GREEK to Locale.forLanguageTag("el"),
        Character.UnicodeScript.HEBREW to Locale.forLanguageTag("he"),
        Character.UnicodeScript.THAI to Locale.forLanguageTag("th"),
        Character.UnicodeScript.BENGALI to Locale.forLanguageTag("bn"),
        Character.UnicodeScript.TAMIL to Locale.forLanguageTag("ta"),
        Character.UnicodeScript.TELUGU to Locale.forLanguageTag("te"),
    )

    /**
     * The utterances of [blocks] from block [fromBlock] on, in reading order. A block is the text of one unit a reader is at: a reflow
     * block of a PDF, or the recognised text of a scanned page.
     */
    fun utterances(blocks: List<String>, fromBlock: Int = 0): List<Utterance> {
        val out = ArrayList<Utterance>()
        for (index in blocks.indices) {
            if (index < fromBlock) continue
            out += split(index, blocks[index])
        }
        return out
    }

    /**
     * One block's text cut into sentences, then into pieces no longer than the limit. Blank spans are not spoken. [locale] decides
     * where sentences end; by default it is the text's own language, or the device's when the text does not name one.
     */
    fun split(block: Int, text: String, locale: Locale = languageOf(text) ?: Locale.getDefault()): List<Utterance> {
        val out = ArrayList<Utterance>()
        var start = skipSpaces(text, 0)
        for (end in sentenceEnds(text, locale)) {
            var cursor = start
            // A sentence longer than one speech call takes is cut at the last space before the limit, or at the limit itself.
            while (end - cursor > MAX_UTTERANCE_CHARS) {
                val limit = cursor + MAX_UTTERANCE_CHARS
                val space = text.lastIndexOf(' ', startIndex = limit - 1).takeIf { it > cursor }
                val cut = space?.plus(1) ?: limit
                add(out, block, text, cursor, cut)
                cursor = skipSpaces(text, cut)
            }
            add(out, block, text, cursor, end)
            // The next utterance begins at its first word, not at the space that separated the sentences.
            start = skipSpaces(text, end)
        }
        return out
    }

    /** Where each sentence of [text] ends, exclusive, in order; the last is the text's length. Empty for an empty text. */
    fun sentenceEnds(text: String, locale: Locale): List<Int> {
        if (text.isEmpty()) return emptyList()
        val breaks = BreakIterator.getSentenceInstance(locale)
        breaks.setText(text)
        val ends = ArrayList<Int>()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            if (end == text.length || !endsWithAbbreviation(text, end)) ends += end
            end = breaks.next()
        }
        return ends
    }

    /** The language of [text], judged from the script of its letters when that script names one language; null when unsure. */
    fun languageOf(text: String): Locale? {
        val counts = HashMap<Character.UnicodeScript, Int>()
        text.codePoints().forEach { codePoint ->
            if (Character.isLetter(codePoint)) {
                val script = Character.UnicodeScript.of(codePoint)
                counts[script] = (counts[script] ?: 0) + 1
            }
        }
        val dominant = counts.maxByOrNull { it.value }?.key ?: return null
        return SCRIPT_LANGUAGES[dominant]
    }

    /** True when the word before a stop at [end] is an abbreviation, so that stop does not end the sentence. */
    private fun endsWithAbbreviation(text: String, end: Int): Boolean {
        var last = end
        while (last > 0 && text[last - 1].isWhitespace()) last--
        if (last == end) return false
        var first = last
        while (first > 0 && !text[first - 1].isWhitespace()) first--
        val word = text.substring(first, last)
        if (!word.endsWith('.')) return false
        val bare = word.dropLast(1)
        return bare in ABBREVIATIONS || (bare.length == 1 && bare[0].isUpperCase())
    }

    private fun skipSpaces(text: String, from: Int): Int {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at
    }

    private fun add(out: MutableList<Utterance>, block: Int, text: String, start: Int, end: Int) {
        var stop = end
        while (stop > start && text[stop - 1].isWhitespace()) stop--
        if (stop <= start) return
        out += Utterance(block, start, stop)
    }
}

/** The speech engine, as the controller uses it. The Android engine is [AndroidSpeaker]; tests use a fake. */
interface Speaker {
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

        /** Another app took the audio (a call, a navigation prompt): speech should stop and wait to be resumed. */
        fun onFocusLost() = Unit
    }
}

/** Where read aloud is. [block] and [start]/[end] locate the word being spoken in the reflow text; -1 when nothing is. */
data class ReadAloudUi(
    val status: ReadAloudStatus = ReadAloudStatus.IDLE,
    val rate: Float = 1f,
    val voice: String? = null,
    val voices: List<String> = emptyList(),
    val block: Int = -1,
    val start: Int = -1,
    val end: Int = -1,
)

enum class ReadAloudStatus { UNAVAILABLE, IDLE, SPEAKING, PAUSED }

/**
 * Reads reflow text aloud, with the word being spoken located for the screen (FR-VWR-010, FR-OCR-017).
 *
 * The speech engine has no pause, so pausing stops it and remembers the offset; resuming speaks from that offset. A callback from
 * an utterance that is no longer current (the person skipped, changed speed, or paused) is ignored, by its id. Speed and voice
 * changes take effect at once, from the word being spoken.
 */
class ReadAloudController(
    private val speaker: Speaker,
    /** The text of each block, in reading order; an utterance is a span of one of them. */
    private val blocks: List<String>,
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
            // The last utterance is said: the audio focus is given back now, not held until the next read.
            speaker.stop()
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
        speaker.stop()
        mutable.update { it.copy(status = statusWhenStopped(), block = -1, start = -1, end = -1) }
    }

    override fun onFocusLost() = pause()

    private fun statusWhenStopped(): ReadAloudStatus =
        if (speaker.ready) ReadAloudStatus.IDLE else ReadAloudStatus.UNAVAILABLE

    /** Speaks from [offset] to the end of the current utterance, under a new id. */
    private fun speakCurrent() {
        val current = plan.getOrNull(index) ?: return
        val from = maxOf(offset, current.start)
        if (from >= current.end) return
        val text = blocks[current.block].substring(from, current.end)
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
class AndroidSpeaker(context: Context) : Speaker {
    private var listener: Speaker.Listener? = null
    private var isReady = false
    private var engine: TextToSpeech? = null
    private val audio: AudioManager? = context.applicationContext.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null

    /** The language the engine was last set to, so it is changed only when the text changes language. */
    private var appliedLocale: Locale? = null

    /** The voice the engine was last given by name, or null for its own. Choosing the default again must reach the engine. */
    private var appliedVoice: String? = null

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
        val tts = engine
        if (tts == null) {
            // Released: the engine will not call back for this id, so the controller is told now.
            onMain { it.onFailed(id) }
            return
        }
        takeFocus()
        // The text's own language is spoken with its own voice, where the engine has one; the device language otherwise (A7b-015).
        val locale = ReadAloudPlan.languageOf(text) ?: Locale.getDefault()
        // Setting the language also gives the engine that language's own voice, so a voice chosen before is replaced by it when the
        // person chooses the default (null) again; a named voice is then set after the language.
        if (locale != appliedLocale || voice != appliedVoice) {
            if (tts.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) tts.setLanguage(Locale.getDefault())
            appliedLocale = locale
            appliedVoice = voice
            if (voice != null) tts.voices?.firstOrNull { it.name == voice }?.let { tts.voice = it }
        }
        tts.setSpeechRate(rate)
        // A refused speech is not reported by the engine, so the controller is told now rather than waiting for a finish that never comes.
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) onMain { it.onFailed(id) }
    }

    override fun stop() {
        engine?.stop()
        giveFocusBack()
    }

    /** Asks for the audio as speech that may duck other audio, so music goes quiet under the voice (A7b-014). */
    private fun takeFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    onMain { it.onFocusLost() }
                }
            }
            .build()
        focus = request
        audio?.requestAudioFocus(request)
    }

    private fun giveFocusBack() {
        val request = focus ?: return
        focus = null
        audio?.abandonAudioFocusRequest(request)
    }

    override fun setListener(listener: Speaker.Listener?) {
        this.listener = listener
    }

    override fun release() {
        engine?.stop()
        giveFocusBack()
        engine?.shutdown()
        engine = null
        isReady = false
    }
}
