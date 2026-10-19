// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup

/** One group of the Tools hub and the tools in it, in the order they are shown. */
data class ToolSection(val group: ToolGroup, val tools: List<ToolDescriptor>)

/** The rules the Tools hub shows its tools by. Pure, so they are tested without a device. */
object ToolsCatalog {
    /**
     * The groups that have at least one tool, in [ToolGroup] order, each with its tools in their own order.
     *
     * A group with no working tool is left out, so the hub never shows an empty heading for a phase that is not built yet.
     */
    fun sectionsOf(tools: Collection<ToolDescriptor>): List<ToolSection> {
        val byGroup = tools.groupBy { it.group }
        return ToolGroup.entries.mapNotNull { group ->
            val inGroup = byGroup[group].orEmpty()
            if (inGroup.isEmpty()) {
                null
            } else {
                ToolSection(group, inGroup.sortedWith(compareBy<ToolDescriptor> { it.order }.thenBy { it.id }))
            }
        }
    }

    /** The tools marked as recommended, in the same order as the groups read. */
    fun recommendedOf(tools: Collection<ToolDescriptor>): List<ToolDescriptor> =
        tools.filter { it.recommended }.sortedWith(compareBy<ToolDescriptor> { it.order }.thenBy { it.id })

    /**
     * The recent tools, in the order they were used, skipping any id that no longer names a tool.
     *
     * The list is capped by the caller's usage store; this only resolves ids and drops the unknown ones.
     */
    fun recentOf(recentIds: List<String>, tools: Collection<ToolDescriptor>): List<ToolDescriptor> {
        val byId = tools.associateBy { it.id }
        return recentIds.distinct().mapNotNull { byId[it] }
    }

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
