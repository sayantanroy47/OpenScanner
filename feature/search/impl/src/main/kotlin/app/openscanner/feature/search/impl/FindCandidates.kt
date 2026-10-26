// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import android.content.Context
import app.openscanner.core.navigation.AllToolsRoute
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.SettingsGroupRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolsRoute
import app.openscanner.core.ui.SettingsSection

/** How many months Find offers as tiles: the three newest with documents. */
internal const val FIND_MONTHS: Int = 3

/**
 * Words a tool answers to beyond its name, keyed by the tool's id, so a plain word finds it in Find: "compress" offers Make a PDF
 * smaller. A tool with no entry is found by its name and its line only.
 */
private val toolWords: Map<String, List<String>> = mapOf(
    "optimize.pdf-compress" to listOf("compress", "smaller", "shrink", "size"),
    "pdf.compress" to listOf("compress", "smaller", "shrink", "size"),
    "optimize.pdf-expert" to listOf("compress", "expert", "image", "quality"),
    "pdf.expert-compress" to listOf("compress", "expert", "image", "quality"),
    "organize.pdf-merge" to listOf("merge", "combine", "join"),
    "pdf.merge" to listOf("merge", "combine", "join"),
    "organize.pdf-split" to listOf("split", "separate", "divide"),
    "pdf.split" to listOf("split", "separate", "divide"),
    "secure.pdf-protect" to listOf("password", "lock", "encrypt"),
    "pdf.protect" to listOf("password", "lock", "encrypt"),
    "secure.pdf-unlock" to listOf("password", "unlock", "remove"),
    "pdf.unlock" to listOf("password", "unlock", "remove"),
    "convert.images-to-pdf" to listOf("picture", "photo", "image", "jpg"),
    "convert.pdf-to-images" to listOf("picture", "image", "jpg", "png"),
    "scan.barcode-history" to listOf("barcode", "qr", "history"),
    "sign.pdf-fill-sign" to listOf("sign", "signature", "fill", "form"),
    "edit.pdf-form-designer" to listOf("form", "fields", "fillable"),
)

/**
 * Everything Find can open beyond documents: each tool the Tools hub lists, and each settings section. A tool that works on a document
 * opens All tools with that tool named, which asks which document (the same chooser the Tools stop shows), so it never opens empty; a
 * tool that needs none opens its own screen. A settings section opens its page.
 */
internal fun findActionCandidates(
    context: Context,
    tools: Set<ToolDescriptor>,
    sections: List<Triple<SettingsSection, String, String?>>,
    navigator: AppNavigator,
): List<FindCandidate<() -> Unit>> {
    val toolCandidates = tools.map { tool ->
        FindCandidate(
            title = context.getString(tool.titleRes),
            subtitle = context.getString(tool.subtitleRes),
            words = toolWords[tool.id].orEmpty(),
            value = {
                val route = if (tool.needsDocument) AllToolsRoute(openToolId = tool.id) else tool.routeFor(null) ?: ToolsRoute
                navigator.goTo(route)
            },
            advanced = tool.advancedOf != null,
        )
    }
    val sectionCandidates = sections.map { (section, title, subtitle) ->
        FindCandidate(
            title = title,
            subtitle = subtitle,
            words = section.searchKeywords,
            // A section opens the room it sits in (R.13); the row-level entries are reached through Settings search.
            value = { navigator.goTo(SettingsGroupRoute(groupId = section.group.name)) },
        )
    }
    return toolCandidates + sectionCandidates
}
