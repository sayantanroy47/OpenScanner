// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

/**
 * One bookmark: its title, the zero-based page it opens, and its depth in the tree (0 at the top).
 */
data class OutlineEntry(val title: String, val pageIndex: Int, val depth: Int = 0) {
    init {
        require(pageIndex >= 0) { "A bookmark opens a page that exists" }
        require(depth >= 0) { "A bookmark's depth is zero or more" }
    }
}

/**
 * The bookmark tree of a PDF, held as one list in reading order: each entry carries its depth, and a node's children are the
 * entries after it that are deeper, up to the next entry that is not (M3 5.2, FR-PDF-022).
 *
 * Every edit here returns a new list and keeps the list valid: the first entry is at depth 0, and no entry is more than one
 * level deeper than the entry before it. An edit that would break that is refused by returning the list unchanged, so the
 * editor never has to repair a tree it has been handed.
 */
object Outline {
    /** Deepest level a bookmark may nest to. Readers show more than this poorly, and a deeper tree is almost always a mistake. */
    const val MAX_DEPTH = 8

    /** Titles are cut to this many characters, the most a viewer's bookmark panel shows on one line. */
    const val MAX_TITLE_CHARACTERS = 255

    /** The index one past the last descendant of [index]: the entries from [index] up to it are its subtree. */
    fun subtreeEnd(entries: List<OutlineEntry>, index: Int): Int {
        var end = index + 1
        while (end < entries.size && entries[end].depth > entries[index].depth) end++
        return end
    }

    /** The index of the sibling before [index] (same depth, no shallower entry between), or null when there is none. */
    fun previousSibling(entries: List<OutlineEntry>, index: Int): Int? {
        val depth = entries[index].depth
        for (k in index - 1 downTo 0) {
            if (entries[k].depth < depth) return null
            if (entries[k].depth == depth) return k
        }
        return null
    }

    /**
     * Adds a bookmark. With [afterIndex] null it is a new top-level entry at the end. Otherwise it is inserted after the
     * subtree of [afterIndex]: as its next sibling, or as its last child when [asChild] is set.
     */
    fun add(entries: List<OutlineEntry>, afterIndex: Int?, title: String, pageIndex: Int, asChild: Boolean = false): List<OutlineEntry> {
        val cleaned = cleanTitle(title) ?: return entries
        if (afterIndex == null) {
            return entries + OutlineEntry(cleaned, pageIndex, 0)
        }
        if (afterIndex !in entries.indices) return entries
        val depth = entries[afterIndex].depth + if (asChild) 1 else 0
        if (depth > MAX_DEPTH) return entries
        val at = subtreeEnd(entries, afterIndex)
        return entries.toMutableList().apply { add(at, OutlineEntry(cleaned, pageIndex, depth)) }
    }

    /** Renames the bookmark at [index]. A blank title is refused. */
    fun rename(entries: List<OutlineEntry>, index: Int, title: String): List<OutlineEntry> {
        val cleaned = cleanTitle(title) ?: return entries
        if (index !in entries.indices) return entries
        return entries.toMutableList().apply { this[index] = this[index].copy(title = cleaned) }
    }

    /** Points the bookmark at [index] at another page. */
    fun retarget(entries: List<OutlineEntry>, index: Int, pageIndex: Int): List<OutlineEntry> {
        if (index !in entries.indices || pageIndex < 0) return entries
        return entries.toMutableList().apply { this[index] = this[index].copy(pageIndex = pageIndex) }
    }

    /**
     * Makes the bookmark at [index] a child of its previous sibling, taking its own subtree with it. Refused when it has no
     * previous sibling, or when the deeper level would pass [MAX_DEPTH].
     */
    fun nest(entries: List<OutlineEntry>, index: Int): List<OutlineEntry> {
        if (index !in entries.indices) return entries
        if (previousSibling(entries, index) == null) return entries
        if (entries[index].depth + 1 > MAX_DEPTH) return entries
        return shiftSubtree(entries, index, +1)
    }

    /** Lifts the bookmark at [index] and its subtree one level out. Refused at the top. */
    fun outdent(entries: List<OutlineEntry>, index: Int): List<OutlineEntry> {
        if (index !in entries.indices || entries[index].depth == 0) return entries
        return shiftSubtree(entries, index, -1)
    }

    /** Moves the bookmark at [index] and its subtree above its previous sibling. Refused when there is none. */
    fun moveUp(entries: List<OutlineEntry>, index: Int): List<OutlineEntry> {
        if (index !in entries.indices) return entries
        val sibling = previousSibling(entries, index) ?: return entries
        val end = subtreeEnd(entries, index)
        return entries.subList(0, sibling) + entries.subList(index, end) + entries.subList(sibling, index) +
            entries.subList(end, entries.size)
    }

    /** Moves the bookmark at [index] and its subtree below its next sibling. Refused when there is none. */
    fun moveDown(entries: List<OutlineEntry>, index: Int): List<OutlineEntry> {
        if (index !in entries.indices) return entries
        val end = subtreeEnd(entries, index)
        if (end >= entries.size || entries[end].depth != entries[index].depth) return entries
        val nextEnd = subtreeEnd(entries, end)
        return entries.subList(0, index) + entries.subList(end, nextEnd) + entries.subList(index, end) +
            entries.subList(nextEnd, entries.size)
    }

    /**
     * Deletes the bookmark at [index]. With [keepChildren] its children take its place one level up, so deleting a section
     * heading keeps its sections; without it, the whole subtree goes.
     */
    fun delete(entries: List<OutlineEntry>, index: Int, keepChildren: Boolean = true): List<OutlineEntry> {
        if (index !in entries.indices) return entries
        val end = subtreeEnd(entries, index)
        return if (keepChildren) {
            val lifted = (index + 1 until end).map { entries[it].copy(depth = entries[it].depth - 1) }
            entries.subList(0, index) + lifted + entries.subList(end, entries.size)
        } else {
            entries.subList(0, index) + entries.subList(end, entries.size)
        }
    }

    /**
     * The list as a valid tree: the first entry at depth 0, no entry deeper than the one before it plus one, no depth past
     * [MAX_DEPTH], and no blank titles. A list built by hand or read from a file that broke those rules is repaired this way.
     */
    fun normalise(entries: List<OutlineEntry>): List<OutlineEntry> {
        val out = ArrayList<OutlineEntry>(entries.size)
        for (entry in entries) {
            val title = cleanTitle(entry.title) ?: continue
            val limit = if (out.isEmpty()) 0 else minOf(out.last().depth + 1, MAX_DEPTH)
            out += entry.copy(title = title, depth = entry.depth.coerceIn(0, limit))
        }
        return out
    }

    private fun shiftSubtree(entries: List<OutlineEntry>, index: Int, by: Int): List<OutlineEntry> {
        val end = subtreeEnd(entries, index)
        return entries.mapIndexed { i, entry ->
            if (i in index until end) entry.copy(depth = entry.depth + by) else entry
        }
    }

    /** The title trimmed and cut, or null when nothing is left of it. */
    fun cleanTitle(title: String): String? {
        val trimmed = title.replace(Regex("\\s+"), " ").trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.length <= MAX_TITLE_CHARACTERS) return trimmed
        // Never cut between the two halves of a character outside the BMP (an emoji, a CJK extension ideograph): a lone half is
        // not text, and the writer would store it as a broken character (A4a-009).
        val end = if (Character.isHighSurrogate(trimmed[MAX_TITLE_CHARACTERS - 1])) MAX_TITLE_CHARACTERS - 1 else MAX_TITLE_CHARACTERS
        return trimmed.substring(0, end)
    }
}

/**
 * The indices a PDF writer needs to link a bookmark list into the `/Outlines` dictionary: each entry's parent, siblings, first
 * and last child, and how many visible descendants it has. An index of -1 means "none"; the root's links are the top level.
 */
class OutlineLinks(
    val parent: IntArray,
    val previous: IntArray,
    val next: IntArray,
    val first: IntArray,
    val last: IntArray,
    val descendants: IntArray,
    val topFirst: Int,
    val topLast: Int,
    val topCount: Int,
) {
    companion object {
        /** The links of [entries], which must be valid (see [Outline.normalise]). */
        fun of(entries: List<OutlineEntry>): OutlineLinks {
            val n = entries.size
            val parent = IntArray(n) { -1 }
            val stack = ArrayDeque<Int>()
            for (i in 0 until n) {
                while (stack.isNotEmpty() && entries[stack.last()].depth >= entries[i].depth) stack.removeLast()
                parent[i] = stack.lastOrNull() ?: -1
                stack.addLast(i)
            }
            // Children grouped by parent; index n stands for the root.
            val children = Array(n + 1) { ArrayList<Int>() }
            for (i in 0 until n) children[if (parent[i] < 0) n else parent[i]].add(i)

            val previous = IntArray(n) { -1 }
            val next = IntArray(n) { -1 }
            val first = IntArray(n) { -1 }
            val last = IntArray(n) { -1 }
            for (group in children) {
                group.forEachIndexed { position, child ->
                    previous[child] = group.getOrElse(position - 1) { -1 }
                    next[child] = group.getOrElse(position + 1) { -1 }
                }
            }
            for (i in 0 until n) {
                val kids = children[i]
                if (kids.isNotEmpty()) {
                    first[i] = kids.first()
                    last[i] = kids.last()
                }
            }
            // Descendants are counted from the bottom up: a child's index is always after its parent's.
            val descendants = IntArray(n)
            for (i in n - 1 downTo 0) {
                descendants[i] = children[i].sumOf { 1 + descendants[it] }
            }
            val top = children[n]
            return OutlineLinks(
                parent = parent,
                previous = previous,
                next = next,
                first = first,
                last = last,
                descendants = descendants,
                topFirst = top.firstOrNull() ?: -1,
                topLast = top.lastOrNull() ?: -1,
                topCount = top.sumOf { 1 + descendants[it] },
            )
        }
    }
}

/**
 * Bookmarks generated from a document's headings (FR-AI-017): each heading becomes an entry that opens its page, nested by its
 * level. They are a proposal, previewed and then written or dropped; nothing is written by generating them.
 */
object AutoBookmarks {
    /** A document shorter than this has nothing a table of contents would help find; it gets no generated outline. */
    const val MIN_PAGES = 10

    /** A generated outline stops here: past it the headings are too many to be navigation. */
    const val MAX_ENTRIES = 400

    /** A heading found on a page: its zero-based page, its level (1 the largest), and its text. */
    data class Heading(val pageIndex: Int, val level: Int, val title: String)

    fun eligible(pageCount: Int): Boolean = pageCount >= MIN_PAGES

    /**
     * The bookmarks for [headings] (in document order): level 1 at the top, level 2 under it, and so on. Headings on pages the
     * document does not have are dropped, and so are blank ones; the result is normalised so it is always a valid tree.
     */
    fun fromHeadings(headings: List<Heading>, pageCount: Int): List<OutlineEntry> {
        if (!eligible(pageCount)) return emptyList()
        val entries = headings
            .filter { it.pageIndex in 0 until pageCount }
            .mapNotNull { heading ->
                val title = Outline.cleanTitle(heading.title) ?: return@mapNotNull null
                OutlineEntry(title, heading.pageIndex, (heading.level - 1).coerceIn(0, Outline.MAX_DEPTH))
            }
            .take(MAX_ENTRIES)
        return Outline.normalise(entries)
    }
}
