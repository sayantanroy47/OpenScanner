// SPDX-License-Identifier: AGPL-3.0-or-later
@file:Suppress("MatchingDeclarationName")

package app.openscanner.architecture

import com.lemonappdev.konsist.api.Konsist

/**
 * The repository's shape, as the architecture tests see it (ADR-0014).
 *
 * Derived from the file's path rather than from its `package` line, because a package declaration
 * carries no separator between a module and a sub-package: `app.openscanner.engine.imaging.native_`
 * and a hypothetical `...imaging.native_.filters` are the same prefix. `src/` is the one reliable
 * boundary — everything before it is the Gradle project path.
 */
object ProjectShape {
    /**
     * The top-level directories that hold this repository's sources. Every rule reads these and nothing else.
     *
     * `Konsist.scopeFromProject()` and `scopeFromProduction()` walk the whole repository root, and Konsist skips only
     * build output and `.gradle` directories. The root also holds `.claude/worktrees/`, one full checkout per agent run
     * with its own copy of every source file (tens of thousands of `.kt` files on the machine where the test JVM exited),
     * so a whole-root scan read far more source than the test JVM's 2 GB heap was sized for. Scanning only the source
     * trees keeps the sweep to the repository's own code.
     */
    private val SOURCE_ROOTS = listOf("app", "build-logic", "capture", "core", "destinations", "engine", "feature", "tools")

    /** Every Kotlin file under [SOURCE_ROOTS], production and test alike. */
    fun sourceFiles() = SOURCE_ROOTS.flatMap { Konsist.scopeFromDirectory(it).files }

    /** The files every rule sweeps: production source only, so a test fixture is never a violation. */
    fun productionFiles() = sourceFiles().filter { it.path.replace('\\', '/').contains("/src/main/") }

    /**
     * The module a file belongs to, as a Gradle path: `:core:designsystem`.
     *
     * The package root is the anchor, and the module is the segment that precedes it. Nothing here tries
     * to find the repository root, which is the whole point: `KoFile.path` is absolute, and on Windows
     * the drive letter is glued to the first directory rather than being its own segment
     * (`B:/Github Projects/...`), so `B:` cannot be stripped as one. Working backwards from
     * `app/openscanner/` instead needs no knowledge of where the repository lives.
     *
     * Two layouts exist:
     *
     * ```
     * <repo>/core/designsystem/src/main/kotlin/app/openscanner/...   -> :core:designsystem
     * <repo>/app/src/main/kotlin/app/openscanner/...                 -> :app
     * ```
     *
     * Returns null for a file outside a module: a build script, or anything whose path does not carry
     * the package root.
     */
    fun moduleOf(filePath: String): String? {
        val normalised = filePath.replace('\\', '/')
        val cut = normalised.indexOf(PACKAGE_ROOT)
        if (cut <= 0) return null

        // The module is the single segment just before `.../src/<source set>/<language>/`, so the
        // segment before the package root is the *package*, not the module: `.../theme/app/openscanner`
        // means the module ends two segments earlier. Walk back over `src`, the source set and the
        // language instead of counting.
        val before = normalised.substring(0, cut).trimEnd('/')
        val segments = before.split('/').filter { it.isNotBlank() }
        val srcIndex = segments.indexOfLast { it == "src" }
        if (srcIndex <= 0) return null

        // `<module>` is one, two or three segments: `app`, `core:designsystem`, `feature:editor:impl`.
        // The module root is whichever ancestor is named in MODULE_ROOTS, and everything from it to the
        // end is the module path.
        val tail = segments.subList(0, srcIndex)
        val rootIndex = tail.indexOfLast { it in MODULE_ROOTS }
        val moduleSegments = if (rootIndex >= 0) tail.subList(rootIndex, tail.size) else tail.takeLast(1)
        if (moduleSegments.isEmpty()) return null
        return moduleSegments.joinToString(separator = ":", prefix = ":")
    }

    /** The directories `settings.gradle.kts` auto-discovers modules under, plus the standalone ones. */
    private val MODULE_ROOTS = setOf("core", "engine", "feature", "capture", "destinations")

    private const val PACKAGE_ROOT = "app/openscanner/"

    /** One of `core`, `engine`, `feature`, `capture`, `app`, or null for anything else. */
    fun kindOf(module: String): String? = when (module.trimStart(':').split(':').firstOrNull()) {
        "core" -> "core"
        "engine" -> "engine"
        "capture" -> "capture"
        "destinations" -> "destination"
        "app" -> "app"
        "feature" -> if (module.endsWith(":api")) "feature-api" else "feature-impl"
        else -> null
    }
}
