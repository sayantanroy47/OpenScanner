// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * Every match of a regex in a text, found with **one** matcher (DEFERRALS 1.24-02). Use these instead of `Regex.findAll` and of
 * `Regex.replace(input) { ... }`; the architecture test (`tools/konsist`, `RegexScanTest`) refuses those two in the app's code.
 *
 * Kotlin's `findAll` makes a new `java.util.regex.Matcher` for each match after the first, and so does the lambda form of
 * `replace`. On Android a matcher is ICU's, and making one copies the **whole input** into native memory, which is given back only
 * when the garbage collector finalises the matcher. Over a document's text that is a copy of the document per word found: on the
 * Lite emulator the stages after reading (the suggestions, the reference numbers) took native memory from about 150 MB to 240 MB
 * this way while an export ran, for 100 pages. One matcher copies the input once.
 *
 * The results are ordinary [MatchResult]s, taken as each match is found: [MatchResult.value], [MatchResult.range],
 * [MatchResult.groupValues], [MatchResult.groups] (by number, and by name for a group the pattern names with `(?<name>...)`) and
 * [MatchResult.destructured] read as they do from `findAll`. [MatchResult.next] looks for the next match on its own.
 */
fun Regex.findAllIn(input: CharSequence, startIndex: Int = 0): Sequence<MatchResult> {
    if (startIndex < 0 || startIndex > input.length) {
        throw IndexOutOfBoundsException("Start index out of bounds: $startIndex, input length: ${input.length}")
    }
    return sequence {
        val matcher = toPattern().matcher(input)
        if (!matcher.find(startIndex)) return@sequence
        val names = groupNames(pattern)
        do {
            yield(Snapshot.of(matcher, names, this@findAllIn, input))
        } while (matcher.find())
    }
}

/** [input] with each match of this regex replaced by what [transform] makes of it; one matcher, as [findAllIn]. */
fun Regex.replaceEach(input: CharSequence, transform: (MatchResult) -> CharSequence): String {
    val out = StringBuilder(input.length)
    var last = 0
    for (match in findAllIn(input)) {
        out.append(input, last, match.range.first)
        out.append(transform(match))
        last = match.range.last + 1
    }
    out.append(input, last, input.length)
    return out.toString()
}

/** The names of the pattern's named groups, `(?<name>...)`; lookbehinds (`(?<=`, `(?<!`) are not names. */
private fun groupNames(pattern: String): List<String> = NAMED_GROUP.findAll(pattern).map { it.groupValues[1] }.toList()

// A pattern's own source is short, so finding its group names with the standard call costs nothing.
private val NAMED_GROUP = Regex("""(?<!\\)\(\?<([a-zA-Z][a-zA-Z0-9]*)>""")

/** One match, copied out of the matcher before it moves on. */
private class Snapshot(
    override val value: String,
    override val range: IntRange,
    private val all: List<MatchGroup?>,
    private val named: Map<String, MatchGroup?>,
    private val regex: Regex,
    private val input: CharSequence,
) : MatchResult {
    override val groups: MatchGroupCollection = object : MatchNamedGroupCollection, AbstractCollection<MatchGroup?>() {
        override val size: Int get() = all.size
        override fun iterator(): Iterator<MatchGroup?> = all.iterator()
        override fun get(index: Int): MatchGroup? = all.getOrNull(index)
        override fun get(name: String): MatchGroup? {
            require(name in named) { "No group with name <$name>" }
            return named[name]
        }
    }

    override val groupValues: List<String> = all.map { it?.value.orEmpty() }

    override fun next(): MatchResult? {
        // As `findAll` does: past an empty match the search starts one further on.
        val from = range.last + 1 + if (range.isEmpty()) 1 else 0
        return if (from <= input.length) regex.findAllIn(input, from).firstOrNull() else null
    }

    companion object {
        fun of(matcher: java.util.regex.Matcher, names: List<String>, regex: Regex, input: CharSequence): Snapshot {
            fun groupAt(start: Int, end: Int, value: String?): MatchGroup? =
                if (start < 0 || value == null) null else MatchGroup(value, start until end)
            val all = (0..matcher.groupCount()).map { i -> groupAt(matcher.start(i), matcher.end(i), matcher.group(i)) }
            val named = names.associateWith { name -> groupAt(matcher.start(name), matcher.end(name), matcher.group(name)) }
            return Snapshot(matcher.group(), matcher.start() until matcher.end(), all, named, regex, input)
        }
    }
}
