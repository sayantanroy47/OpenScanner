// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.registerGateTasks

/**
 * The repository root's own convention: the two gates that span every module.
 *
 * It exists because a convention plugin's functions are not visible to the root build file — the
 * classpath that carries them is the one `includeBuild("build-logic")` gives to *subprojects*. Putting
 * the gates in a precompiled script plugin is what lets the root apply them by id, and keeps the logic
 * in Kotlin with the rest of the build rather than in script code.
 *
 * A precompiled script plugin whose plugins block declares none of its own has `Project` as its
 * receiver, not `Gradle`, so the build invocation is passed explicitly.
 */
gradle.registerGateTasks()
