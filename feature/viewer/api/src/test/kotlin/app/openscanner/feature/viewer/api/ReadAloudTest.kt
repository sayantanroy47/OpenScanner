// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReadAloudTest {
    /** A speech engine that records what it was asked to say and is driven by the test. */
    private class FakeSpeaker(override var ready: Boolean = true, private val voices: List<String> = listOf("Ana", "Ben")) : Speaker {
        val spoken = mutableListOf<Triple<String, String, Float>>()
        var stops = 0
        var released = false
        private var listener: Speaker.Listener? = null

        override fun voiceNames(): List<String> = voices

        override fun speak(id: String, text: String, rate: Float, voice: String?) {
            spoken += Triple(id, text, rate)
        }

        override fun stop() {
            stops++
        }

        override fun setListener(listener: Speaker.Listener?) {
            this.listener = listener
        }

        override fun release() {
            released = true
        }

        fun listener(): Speaker.Listener = checkNotNull(listener)
    }

    /** One block of text, as the controller is given it: a reflow block's text or a scanned page's text. */
    private fun block(text: String): String = text

    @Test
    fun a_short_block_is_one_utterance_per_sentence() {
        val plan = ReadAloudPlan.utterances(listOf(block("One. Two! Three?")))

        assertThat(plan.map { it.start to it.end }).containsExactly(0 to 4, 5 to 9, 10 to 16).inOrder()
    }

    @Test
    fun a_sentence_end_inside_a_word_does_not_split() {
        val plan = ReadAloudPlan.utterances(listOf(block("Version 1.2 is out.")))

        assertThat(plan).hasSize(1)
    }

    @Test
    fun a_very_long_sentence_is_cut_at_a_space_within_the_limit() {
        val word = "word "
        val text = word.repeat((ReadAloudPlan.MAX_UTTERANCE_CHARS / word.length) * 2 + 3).trim()

        val plan = ReadAloudPlan.utterances(listOf(block(text)))

        assertThat(plan.size).isGreaterThan(1)
        plan.forEach { assertThat(it.end - it.start).isAtMost(ReadAloudPlan.MAX_UTTERANCE_CHARS) }
        // Each cut falls on a word boundary, so no utterance begins or ends inside a word.
        plan.forEach { assertThat(text[it.start]).isNotEqualTo(' ') }
    }

    @Test
    fun a_long_run_of_text_with_no_space_is_cut_at_the_limit() {
        val text = "x".repeat(ReadAloudPlan.MAX_UTTERANCE_CHARS + 10)

        val plan = ReadAloudPlan.utterances(listOf(block(text)))

        assertThat(plan.map { it.end - it.start }).containsExactly(ReadAloudPlan.MAX_UTTERANCE_CHARS, 10).inOrder()
    }

    @Test
    fun blank_text_is_not_spoken() {
        assertThat(ReadAloudPlan.utterances(listOf(block("   ")))).isEmpty()
    }

    @Test
    fun the_plan_starts_from_a_block_and_keeps_each_utterance_in_its_block() {
        val blocks = listOf(block("First."), block("Second."), block("Third."))

        val plan = ReadAloudPlan.utterances(blocks, fromBlock = 1)

        assertThat(plan.map { it.block }).containsExactly(1, 2).inOrder()
    }

    @Test
    fun play_speaks_the_first_utterance_at_the_current_rate() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Hello there. Bye now.")))

        controller.play()

        assertThat(speaker.spoken.single().second).isEqualTo("Hello there.")
        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.SPEAKING)
        assertThat(speaker.spoken.single().third).isEqualTo(1f)
    }

    @Test
    fun a_range_callback_moves_the_highlight_to_the_word_being_spoken() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Hello there. Bye now.")))
        controller.play()
        val id = speaker.spoken.single().first

        speaker.listener().onRange(id, start = 6, end = 11)

        val ui = controller.state.value
        assertThat(ui.block).isEqualTo(0)
        assertThat(ui.start).isEqualTo(6)
        assertThat(ui.end).isEqualTo(11)
    }

    @Test
    fun the_next_sentence_is_spoken_when_the_last_one_is_done() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("One. Two.")))
        controller.play()
        speaker.listener().onDone(speaker.spoken[0].first)

        speaker.listener().onDone(speaker.spoken[0].first)
        assertThat(speaker.spoken).hasSize(2)
        assertThat(speaker.spoken[1].second).isEqualTo("Two.")
    }

    @Test
    fun finishing_the_last_utterance_returns_to_idle_with_no_highlight() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Only one.")))
        controller.play()

        speaker.listener().onDone(speaker.spoken.single().first)

        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.IDLE)
        assertThat(controller.state.value.start).isEqualTo(-1)
    }

    @Test
    fun a_callback_from_an_utterance_that_is_no_longer_current_is_ignored() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("One. Two.")))
        controller.play()
        val stale = speaker.spoken[0].first
        controller.setRate(1.5f)

        speaker.listener().onRange(stale, start = 0, end = 3)
        speaker.listener().onDone(stale)

        assertThat(speaker.spoken).hasSize(2)
        // The stale range report did not move the highlight: the new utterance still starts at its first word.
        assertThat(controller.state.value.start).isEqualTo(0)
    }

    @Test
    fun pause_stops_the_engine_and_resume_carries_on_from_the_last_word() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Hello there friend.")))
        controller.play()
        speaker.listener().onRange(speaker.spoken[0].first, start = 6, end = 11)

        controller.pause()
        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.PAUSED)
        assertThat(speaker.stops).isEqualTo(1)

        controller.resume()
        assertThat(speaker.spoken[1].second).isEqualTo("there friend.")
        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.SPEAKING)
    }

    @Test
    fun pause_does_nothing_unless_it_is_speaking() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Text.")))

        controller.pause()

        assertThat(speaker.stops).isEqualTo(0)
        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.IDLE)
    }

    @Test
    fun a_new_speed_takes_effect_from_the_word_being_spoken() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Hello there friend.")))
        controller.play()
        speaker.listener().onRange(speaker.spoken[0].first, start = 6, end = 11)

        controller.setRate(1.5f)

        assertThat(speaker.spoken[1].third).isEqualTo(1.5f)
        assertThat(speaker.spoken[1].second).isEqualTo("there friend.")
    }

    @Test
    fun the_speed_is_kept_within_the_range_the_controls_offer() {
        val controller = ReadAloudController(FakeSpeaker(), listOf(block("Text.")))

        controller.setRate(9f)
        assertThat(controller.state.value.rate).isEqualTo(ReadAloudController.MAX_RATE)

        controller.setRate(0f)
        assertThat(controller.state.value.rate).isEqualTo(ReadAloudController.MIN_RATE)
    }

    @Test
    fun an_engine_that_is_not_ready_says_so_and_speaks_nothing() {
        val speaker = FakeSpeaker(ready = false)
        val controller = ReadAloudController(speaker, listOf(block("Text.")))

        controller.play()

        assertThat(speaker.spoken).isEmpty()
        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.UNAVAILABLE)
    }

    @Test
    fun the_engine_reporting_ready_later_makes_read_aloud_available_and_lists_the_voices() {
        val speaker = FakeSpeaker(ready = false)
        val controller = ReadAloudController(speaker, listOf(block("Text.")))

        speaker.ready = true
        speaker.listener().onReady(true)

        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.IDLE)
        assertThat(controller.state.value.voices).containsExactly("Ana", "Ben").inOrder()
    }

    @Test
    fun a_failed_utterance_ends_the_reading_without_a_highlight() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Text.")))
        controller.play()

        speaker.listener().onFailed(speaker.spoken.single().first)

        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.IDLE)
        assertThat(controller.state.value.block).isEqualTo(-1)
    }

    @Test
    fun stop_forgets_the_place_and_closing_releases_the_engine() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Text.")))
        controller.play()

        controller.stop()
        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.IDLE)
        assertThat(speaker.stops).isGreaterThan(0)

        controller.close()
        assertThat(speaker.released).isTrue()
    }

    @Test
    fun a_title_or_an_abbreviation_does_not_end_a_sentence() {
        val text = "Dr. Smith is here. Bye now."

        val plan = ReadAloudPlan.utterances(listOf(block(text)))

        assertThat(plan.map { text.substring(it.start, it.end) }).containsExactly("Dr. Smith is here.", "Bye now.").inOrder()
    }

    @Test
    fun the_trailing_spaces_of_a_sentence_are_not_part_of_its_utterance() {
        val text = "One.   Two."

        val plan = ReadAloudPlan.utterances(listOf(block(text)))

        assertThat(plan.map { text.substring(it.start, it.end) }).containsExactly("One.", "Two.").inOrder()
    }

    @Test
    fun the_language_of_a_text_comes_from_its_script_when_the_script_names_one() {
        assertThat(ReadAloudPlan.languageOf("नमस्ते दुनिया")?.language).isEqualTo("hi")
        assertThat(ReadAloudPlan.languageOf("Hello there")).isNull()
        assertThat(ReadAloudPlan.languageOf("Привет мир")).isNull()
    }

    @Test
    fun losing_the_audio_focus_pauses_the_reading_until_it_is_resumed() {
        val speaker = FakeSpeaker()
        val controller = ReadAloudController(speaker, listOf(block("Hello there friend.")))
        controller.play()

        speaker.listener().onFocusLost()

        assertThat(controller.state.value.status).isEqualTo(ReadAloudStatus.PAUSED)
        assertThat(speaker.stops).isEqualTo(1)
    }
}
