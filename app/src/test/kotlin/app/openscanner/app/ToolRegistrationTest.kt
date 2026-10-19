// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every tool the Tools hub could list is actually contributed to the graph (ADR-0014, the multibinding rule).
 *
 * A `ToolDescriptor` class that lacks its `@ContributesIntoSet` compiles, ships and simply never appears in the hub, which
 * reads as a missing feature rather than a missing line. The graph itself is generated at compile time and cannot be
 * inspected here, so this test reads the feature sources: every class that is a tool must sit in a file whose contributions
 * cover it. Like the Konsist registration rules, it fails if it finds too few classes to mean anything.
 */
class ToolRegistrationTest {
    /**
     * A class whose supertype list names a tool: [ToolDescriptor] itself, or the [CaptureTool] base for the capture modes.
     * The colon must follow the class's own constructor, so a property typed as a tool (`val choice: ToolDescriptor?`)
     * inside another class is not mistaken for a declaration.
     */
    private val declaration = Regex("""(?m)^\s*(abstract\s+)?class\s+(\w+)\s*(?:\([^)]*\))?\s*:\s*(CaptureTool\(|ToolDescriptor\b)""")

    private val contribution = "@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())"

    /** A tool shown only under a policy is provided as a set of zero or one, by an `@ElementsIntoSet` function of `Set<ToolDescriptor>`. */
    private val setContribution = Regex("""@ElementsIntoSet\s+fun\s+\w+\([^)]*\)\s*:\s*Set<ToolDescriptor>""")

    @Test
    fun `every tool descriptor class is contributed to the graph`() {
        val features = File("../feature")
        assertTrue("feature sources not found at ${features.absolutePath}", features.isDirectory)
        val mainSources = features.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.invariantSeparatorsPath.contains("/src/main/") }
            .toList()

        var declaredTotal = 0
        val missed = mainSources.mapNotNull { file ->
            val text = file.readText()
            val declaredHere = declaration.findAll(text).count { it.groupValues[1].isEmpty() }
            declaredTotal += declaredHere
            val contributedHere = text.split(contribution).size - 1 + setContribution.findAll(text).count()
            if (contributedHere < declaredHere) {
                "${file.name}: $declaredHere declared, $contributedHere contributed"
            } else {
                null
            }
        }

        // A scan that inspects too little passes for ever; the tools in this build are well past this count.
        assertTrue("expected at least 20 tool descriptors in the sources, found $declaredTotal", declaredTotal >= 20)
        assertTrue("tool descriptors that the graph does not collect: $missed", missed.isEmpty())
    }
}
