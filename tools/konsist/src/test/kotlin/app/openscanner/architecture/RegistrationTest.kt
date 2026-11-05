// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.architecture

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The registration rules (M1 plan 1.1-06).
 *
 * ADR-0014 makes a contribution an ordinary class that the shell *finds*. There is no annotation
 * processor and no service loader, which is the point — a graph that needs no code generation is a graph
 * that cannot break a build for a reason unrelated to the code — but the cost is that forgetting to list
 * a contribution is silent. A settings section that is never constructed and an `EntryInstaller` that is
 * never called both look exactly like a file that works.
 *
 * These two rules make forgetting loud, and they are the reason the shell's list can stay hand-written
 * instead of becoming generated.
 *
 * Both read declarations from source text rather than through Konsist's typed declaration API: the
 * question is "does this class implement that interface", and a text match on the supertype list answers
 * it without depending on which `KoClassDeclaration` accessor the pinned Konsist version exposes.
 */
class RegistrationTest {
    @Test
    fun `every EntryInstaller is contributed or registered`() {
        // A new implementation that nothing collects compiles, ships, and does nothing: its screens have no
        // route, which reads as a navigation bug rather than as a missing line.
        //
        // **Two ways to be collected, and the rule accepts both (1.1-19).** A `@ContributesIntoSet`
        // annotation is found by Metro at compile time; a construction in `ShellContributions` is the older,
        // hand-written way. The eight installers moved to the first during 1.1-19, so a rule that only knew
        // about the second would now fail on all of them.
        val declarations = declareImplementationsOf("EntryInstaller")

        // Non-empty, and that assertion is not decoration: see this class's KDoc on the comment bug that
        // made every rule here vacuous until 1.1-19.
        assertTrue(
            declarations.size >= 8,
            "The scan found only ${declarations.size} `EntryInstaller` implementations, but the build has " +
                "at least eight. A rule that inspects nothing passes for ever.",
        )

        val shellText = sourceTextOf("app/shell/ShellContributions.kt")
        val missed = declarations
            .filterNot { name -> declarationFileOf(name).contains("@ContributesIntoSet") }
            .filterNot { name -> shellText.contains(name) }
            .sorted()

        assertTrue(
            missed.isEmpty(),
            "Every `EntryInstaller` must carry `@ContributesIntoSet(AppScope::class)` or be constructed " +
                "in `appContainerEntryInstallers`, or its screens have no route (ADR-0014). Missing: $missed",
        )
    }

    @Test
    fun `the graph is built in exactly one place`() {
        // **A rule rather than a comment, because the bug it prevents is silent.** `OpenScannerShell`
        // called `createAppGraph(container)` directly during 1.1-19, which built a *second* graph. Every
        // `@SingleIn(AppScope::class)` binding then existed twice — two navigators, two capture states, two
        // views of the file store — and it compiled, ran, and looked correct because each binding happened
        // to delegate to the same container instance. It would have become a real bug the moment a binding
        // stopped delegating, which is the kind of change nobody thinks to re-check.
        //
        // `createAppGraph` is the call that builds one, and the rule counts *call sites* rather than the
        // definition. The definition lives in `AppGraph.kt` beside the graph it builds; what must not
        // happen is a second call.
        //
        // **Comments are stripped, and the rule failed on its own message before that was added**: a KDoc
        // in `OpenScannerShell.kt` explaining "calling `createAppGraph(container)` here would build a second
        // graph" was counted as a call. The same trap as this class's other rule, in the opposite direction
        // — there a comment made a rule pass, here it made one fail.
        val callers = ProjectShape.productionFiles()
            .filter { file -> !file.path.replace('\\', '/').endsWith("app/AppGraph.kt") }
            .filter { file -> callsFunction(withoutComments(file.text), "createAppGraph") }
            .map { it.path.replace('\\', '/').substringAfterLast('/') }
            .sorted()

        assertEquals(
            listOf("OpenScannerApplication.kt"),
            callers,
            "Only `OpenScannerApplication` may build a graph, so there is one per process. " +
                "Read `application.graph` instead of building another — a second graph duplicates every " +
                "`@SingleIn(AppScope::class)` binding, and it compiles and appears to work.",
        )
    }

    @Test
    fun `every navigation key has a serializer`() {
        // Navigation 3 restores the back stack through the `SerializersModule` in `EntryInstaller.kt`. A
        // `NavKey` that is not registered there works until the process is killed, at which point the
        // back stack cannot be deserialised and the app opens on the wrong screen — a failure that only
        // ever appears after process death, which is why it is a rule rather than a review note.
        val declarations = declareImplementationsOf("NavKey")
        val navigationText = sourceTextOf(
            "core/navigation/src/main/kotlin/app/openscanner/core/navigation/EntryInstaller.kt",
        )

        val unregistered = declarations.filterNot { navigationText.contains("subclass($it::class)") }.sorted()

        assertTrue(
            unregistered.isEmpty(),
            "Every `NavKey` must be registered with `subclass(...)` in `AppRouteSerializers`, or the " +
                "back stack cannot be restored after process death (ADR-0001). Missing: $unregistered",
        )
    }

    /**
     * The names of every non-abstract class declaring [interfaceName] as a supertype.
     *
     * **This no longer matches the whole declaration with one regex, and that is the fix.** The original
     * pattern required the declaration and its supertype on the *same line*, because its supertype group
     * stops at a line end. Most of this project's installers declare theirs across lines:
     *
     * ```
     * class CameraEntries(
     *     private val navigator: AppNavigator,
     * ) : EntryInstaller {
     * ```
     *
     * So the pattern matched only the head, captured an empty supertype, and the `contains` filter dropped
     * it. The only matches it ever produced *with* a non-empty supertype were the ones inside KDoc, where
     * the whole declaration is on one line — and those were then dropped for being comments. The returned
     * list was therefore always empty, and an empty list makes `filterNot` return empty, so the rule passed
     * while inspecting nothing. It would have kept passing after 1.1-19 moved every installer to
     * `@ContributesIntoSet`, which is the change it existed to catch.
     *
     * **What replaces it:** a file contributes an implementation when its comment-stripped text names the
     * interface in a supertype position, and the name comes from the file's own `class`/`object` head. Two
     * simple facts instead of one that needs the declaration on a single line.
     */
    private fun declareImplementationsOf(interfaceName: String): List<String> =
        ProjectShape.productionFiles()
            .flatMap { file ->
                val code = withoutComments(file.text)
                DECLARATIONS.findAll(code)
                    .filter { match ->
                        // Group 0 is the whole head: keyword, name, supertypes and the opening brace.
                        val head = match.value
                        !head.contains("interface") && !head.contains("abstract")
                    }
                    .filter { match ->
                        // The head is where a supertype can appear. Confining the search to it is what keeps
                        // `DockDestination(val route: NavKey, ...)` — a constructor *property* — and
                        // `override fun EntryProviderScope<NavKey>.install()` from reading as supertypes;
                        // both were false positives before the search was scoped this way. The primary constructor is in the head
                        // too, so only what follows it is searched.
                        val supertypes = match.value.substringAfterLast(')')
                        Regex(""":\s*$interfaceName\s*[{(,]""").containsMatchIn(supertypes) ||
                            Regex(""":\s*$interfaceName\s*$""", RegexOption.MULTILINE).containsMatchIn(supertypes)
                    }
                    .map { match -> match.groupValues[1] }
                    .toList()
            }
            .toList()

    /** The file a declaration was found in, so a rule can read its annotations. */
    private fun declarationFileOf(name: String): String =
        ProjectShape.productionFiles()
            .firstOrNull { file ->
                Regex("""(?m)^\s*(?:@\w+(?:\([^)]*\))?\s+)*(?:class|object)\s+$name\b""")
                    .containsMatchIn(withoutComments(file.text))
            }
            ?.text
            ?: error("$name was found as a declaration but its file could not be located")

    /**
     * Source with line and block comments removed, newlines preserved.
     *
     * Newlines are kept so `(?m)^` still means what it meant, and so a line number in a failure message
     * still points at the line the reader will find.
     */
    private fun withoutComments(text: String): String {
        val noBlocks = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL).replace(text) { match ->
            match.value.map { if (it == '\n') it else ' ' }.joinToString("")
        }
        return noBlocks.lines().joinToString("\n") { line ->
            // A line comment, but not the `//` inside a string literal: no source in this repository has
            // one, and a rule that silently mis-parses a URL is worse than one that cannot see it.
            val index = line.indexOf("//")
            if (index >= 0 && line.substring(0, index).count { it == '"' } % 2 == 0) {
                line.substring(0, index)
            } else {
                line
            }
        }
    }

    /**
     * Whether [text] calls [name] — as opposed to merely naming it.
     *
     * Three things have to be excluded, and each one bit this rule on the way here: a **definition**
     * (`fun createAppGraph(`), a **comment** (stripped by the caller), and a **string literal**. The last is
     * the subtle one: `ShellContributions` contains the sentence
     * `"…or that \`createAppGraph()\` was not called at all."` and a substring check counted it as a call.
     *
     * So a candidate match only counts when it is followed by `(`, is not preceded by `fun `, and has an
     * even number of double quotes before it on its line — the standard "am I inside a string" test.
     */
    private fun callsFunction(text: String, name: String): Boolean =
        text.lines().any { line ->
            val index = line.indexOf("$name(")
            if (index < 0) return@any false
            val before = line.substring(0, index)
            // `<name>(` preceded by `fun ` is a declaration; an odd quote count means a string literal.
            !before.trimEnd().endsWith("fun") && before.count { it == '"' } % 2 == 0
        }

    private fun sourceTextOf(pathSuffix: String): String =
        ProjectShape.productionFiles()
            .firstOrNull { it.path.replace('\\', '/').endsWith(pathSuffix) }
            ?.text
            ?: error("$pathSuffix not found, so the rule cannot check anything")

    private companion object {
        /**
         * A class or object declaration through to its supertype list.
         *
         * Group 1 is the declaration keyword and its modifiers, group 2 the simple name, group 3 the
         * supertypes. The supertype group stops at `{` **or at a line end**, which is what lets a
         * constructor span lines:
         *
         * ```
         * data object ShellEntries : EntryInstaller {
         * class CameraEntries(
         *     private val navigator: AppNavigator,
         * ) : EntryInstaller {
         * ```
         *
         * Both match. A declaration that names no supertype gives an empty group 3 and is filtered out by
         * the `contains` check rather than by a second pattern.
         *
         * **Leading whitespace before the declaration is allowed, and its absence was the second half of
         * the bug that made this file vacuous.** `LibraryEntries`'s declaration is indented under a
         * multi-line `constructor(`, so an anchor of `^class` did not match it — while the KDoc form
         * ` * class LibraryEntries ...` did match, with an empty supertype group. So the only matches the
         * pattern ever produced were the ones inside comments, and the filter then discarded all of them.
         * `\s*` after the anchor is what lets a real declaration through.
         */
        val DECLARATION = Regex(
            """(?m)^\s*((?:(?:public|internal|private|open|sealed|data|value|abstract|enum)\s+)*""" +
                """(?:class|object))\s+(\w+)[^\r\n{]*?((?::[^{\r\n]*)?)\{?""",
        )

        /**
         * [DECLARATION], but capturing the **whole head** rather than its three parts.
         *
         * The head runs from the declaration keyword to its opening brace, across lines when the
         * declaration spans them. That span is what a supertype search needs: it is broad enough to include
         * `) : EntryInstaller {` on a continuation line, and narrow enough to exclude the class *body*, so a
         * type appearing in a method or a property cannot read as a supertype.
         */
        val DECLARATIONS = Regex(
            """(?m)^\s*(?:(?:public|internal|private|open|sealed|data|value|abstract|enum)\s+)*""" +
                """(?:class|object)\s+(\w+)[^{]*\{""",
        )

        /**
         * An `interface` or `abstract class` head: the seam itself, not a contribution to it.
         *
         * A second pattern rather than a modifier on [DECLARATION], because the two answer different
         * questions. [DECLARATION] finds *names*; this one asks whether a file is a seam, and a file that
         * declares `EntryInstaller` itself must not be counted as one of its implementations.
         */
        val ABSTRACT_DECLARATION = Regex(
            """(?m)^\s*(?:@\w+(?:\([^)]*\))?\s*)*(?:interface|abstract\s+class)\s""",
        )
    }
}
