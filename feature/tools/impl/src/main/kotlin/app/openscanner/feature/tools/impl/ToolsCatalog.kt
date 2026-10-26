// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup

/**
 * One group of the Tools lists and the tools in it (R.6, T1's six groups).
 *
 * [tools] are the tools shown in the group; [folded] are the rest, behind the group's "more" line.
 */
data class ToolSection(
    val group: ToolGroup,
    val tools: List<ToolDescriptor>,
    val folded: List<ToolDescriptor> = emptyList(),
)

/** The rules the Tools screens show their tools by. Pure, so they are tested without a device. */
object ToolsCatalog {
    /** How many tools a group shows before its "more" line (T1: six plain tools per group). */
    const val MAX_VISIBLE: Int = 6

    /**
     * The tools that stay out of the Tools lists: the IDs and cards shelf is reached from Find ("Show a card", R.4), as the calls in the
     * Milestone R roadmap give it. Search still finds it through Find.
     */
    val FIND_ONLY_IDS: Set<String> = setOf("shelves.cards")

    /**
     * The six jobs that start from nothing, the top of the Tools stop (T2): Images to PDF, Convert a file, Import, Merge documents,
     * Share with a computer, Copy library to a folder. A job whose tool is not contributed in this build is left out.
     */
    val JOB_IDS: List<String> = listOf(
        "convert.images-to-pdf",
        "convert.file",
        "scan.import",
        "organize.pdf-merge",
        "transfer.computer",
        "organize.export-library",
    )

    /**
     * The id a tool was known by before it merged into another. The recent list stores ids, so a merged tool keeps its place under
     * the id it has now; an id with no tool now (the search tool, which Find replaced) drops out of the list.
     */
    private val ALIASES: Map<String, String> = mapOf(
        "organize.pdf-pages" to "organize.pdf-workbench",
    )

    /** The id [id] now names, following a merge. */
    fun canonicalId(id: String): String = ALIASES[id] ?: id

    /** The tools the lists show, once the rules that hide some are applied: no advanced tool and no Find-only tool. */
    private fun listed(tools: Collection<ToolDescriptor>): List<ToolDescriptor> =
        tools.filter { it.advancedOf == null && it.id !in FIND_ONLY_IDS }

    /**
     * The groups that have at least one listed tool, in [ToolGroup] order. Each group's tools are in their own order, the first
     * [MAX_VISIBLE] that are not folded are visible, and the rest sit in [ToolSection.folded].
     *
     * A group with no working tool is left out, so no heading shows for a phase that is not built yet.
     */
    fun sectionsOf(tools: Collection<ToolDescriptor>): List<ToolSection> {
        val byGroup = listed(tools).groupBy { it.group }
        return ToolGroup.entries.mapNotNull { group ->
            val inGroup = byGroup[group].orEmpty().sortedWith(compareBy<ToolDescriptor> { it.order }.thenBy { it.id })
            if (inGroup.isEmpty()) {
                null
            } else {
                val (folded, open) = inGroup.partition { it.folded }
                ToolSection(
                    group = group,
                    tools = open.take(MAX_VISIBLE),
                    folded = open.drop(MAX_VISIBLE) + folded,
                )
            }
        }
    }

    /** The tools that live inside another tool (Expert compression under Make smaller), in their order. Search finds them too. */
    fun advancedOf(tools: Collection<ToolDescriptor>): List<ToolDescriptor> =
        tools.filter { it.advancedOf != null }.sortedWith(compareBy<ToolDescriptor> { it.order }.thenBy { it.id })

    /** The five job tools, in the order [JOB_IDS] gives, skipping any the build does not contribute. */
    fun jobsOf(tools: Collection<ToolDescriptor>): List<ToolDescriptor> {
        val byId = tools.associateBy { it.id }
        return JOB_IDS.mapNotNull { byId[it] }
    }

    /**
     * The recent tools, in the order they were used, skipping any id that no longer names a tool. Merged ids are followed to the tool
     * they became (see [canonicalId]). A job already shown above the list is left out, so Recent never repeats the jobs (R.6 fix).
     *
     * The list is capped by the caller's usage store; this only resolves ids and drops the unknown ones.
     */
    fun recentOf(recentIds: List<String>, tools: Collection<ToolDescriptor>): List<ToolDescriptor> {
        val byId = tools.associateBy { it.id }
        return recentIds
            .map { canonicalId(it) }
            .distinct()
            .filter { it !in JOB_IDS }
            .mapNotNull { byId[it] }
    }

    /**
     * Every tool the search over all tools can find: the listed tools, the advanced ones and the Find-only one, in one order. The
     * search matches each tool's name, line and group.
     */
    fun searchable(tools: Collection<ToolDescriptor>): List<ToolDescriptor> =
        tools.sortedWith(compareBy<ToolDescriptor> { it.group.ordinal }.thenBy { it.order }.thenBy { it.id })

    /**
     * True when every word of [query] appears in one of [texts], ignoring case. A blank query matches everything.
     *
     * Words are matched as substrings, so "scan" finds "Scan a document" and "Scanning" alike.
     */
    fun matches(query: String, texts: List<String>): Boolean {
        val words = query.trim().lowercase().split(whitespace).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val haystack = texts.joinToString(separator = " ").lowercase()
        return words.all { haystack.contains(it) }
    }

    private val whitespace = Regex("\\s+")
}
