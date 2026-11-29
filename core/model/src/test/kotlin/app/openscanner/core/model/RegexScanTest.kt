// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** `findAllIn` and `replaceEach` answer exactly as `findAll` and `replace` do; they only make one matcher (DEFERRALS 1.24-02). */
class RegexScanTest {
    private fun MatchResult.snapshot() = listOf(value, range, groupValues, groups.map { it?.value to it?.range })

    private fun assertSameAsFindAll(regex: Regex, input: String, start: Int = 0) {
        val expected = regex.findAll(input, start).map { it.snapshot() }.toList()
        val actual = regex.findAllIn(input, start).map { it.snapshot() }.toList()
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun matches_groups_and_ranges_are_those_of_findAll() {
        val text = "Invoice INV-2026-0042 of 12.03.2026, ref AB/77 and INV-2026-0043; total 1.234,56 EUR"
        assertSameAsFindAll(Regex("""INV-(\d{4})-(\d+)"""), text)
        assertSameAsFindAll(Regex("""\b\w+\b"""), text)
        assertSameAsFindAll(Regex("""(\d+)(?:[.,](\d+))?"""), text)
        assertSameAsFindAll(Regex("""(a)|(b)""", RegexOption.IGNORE_CASE), "ABBA cab")
        assertSameAsFindAll(Regex("""nothing"""), text)
        assertSameAsFindAll(Regex("""\w+"""), text, start = 30)
    }

    @Test
    fun empty_matches_advance_as_findAll_does() {
        assertSameAsFindAll(Regex(""), "abc")
        assertSameAsFindAll(Regex("""\b"""), "one two")
        assertSameAsFindAll(Regex("""x*"""), "axxbx")
        assertSameAsFindAll(Regex("""(?=\d)"""), "a1b22")
    }

    @Test
    fun a_named_group_is_read_by_name() {
        val regex = Regex("""(?<day>\d{2})\.(?<month>\d{2})(?:\.(?<year>\d{4}))?""")
        val text = "on 12.03.2026 and 04.05"
        val expected = regex.findAll(text).map { listOf(it.groups["day"]?.value, it.groups["month"]?.value, it.groups["year"]) }
        val actual = regex.findAllIn(text).map { listOf(it.groups["day"]?.value, it.groups["month"]?.value, it.groups["year"]) }
        assertThat(actual.toList()).isEqualTo(expected.toList())
        assertThat(regex.findAllIn(text).first().groups["year"]?.range).isEqualTo(9..12)
        assertFailsWith<IllegalArgumentException> { regex.findAllIn(text).first().groups["week"] }
        // A lookbehind is not a group name.
        assertSameAsFindAll(Regex("""(?<=\$)(\d+)(?<!0)"""), "\$10 \$25 \$3")
    }

    @Test
    fun destructuring_and_next_read_as_from_findAll() {
        val regex = Regex("""(\w)(\d)""")
        val (letter, digit) = regex.findAllIn("a1 b2").first().destructured
        assertThat(letter to digit).isEqualTo("a" to "1")
        assertThat(regex.findAllIn("a1 b2 c3").first().next()?.value).isEqualTo("b2")
        assertThat(regex.findAllIn("a1").first().next()).isNull()
        assertThat(Regex("").findAllIn("ab").first().next()?.range).isEqualTo(Regex("").findAll("ab").first().next()?.range)
    }

    @Test
    fun replaceEach_is_replace_with_a_lambda() {
        val text = "{name} owes {amount} by {date}; {name} again, and {unknown}"
        val token = Regex("""\{(\w+)\}""")
        val values = mapOf("name" to "Ada", "amount" to "12 EUR", "date" to "3 May")
        val transform: (MatchResult) -> CharSequence = { values[it.groupValues[1]] ?: it.value }
        assertThat(token.replaceEach(text, transform)).isEqualTo(token.replace(text, transform))
        assertThat(Regex("x*").replaceEach("axxb") { "-" }).isEqualTo(Regex("x*").replace("axxb") { "-" })
        assertThat(token.replaceEach("no tokens") { "?" }).isEqualTo("no tokens")
        assertThat(token.replaceEach("") { "?" }).isEmpty()
    }

    @Test
    fun a_start_outside_the_input_is_refused_as_findAll_refuses_it() {
        assertFailsWith<IndexOutOfBoundsException> { Regex("a").findAllIn("abc", 4).toList() }
        assertFailsWith<IndexOutOfBoundsException> { Regex("a").findAllIn("abc", -1).toList() }
        assertThat(Regex("a").findAllIn("abc", 3).toList()).isEmpty()
    }
}
