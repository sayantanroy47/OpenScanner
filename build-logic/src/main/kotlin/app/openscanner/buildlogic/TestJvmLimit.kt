// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import org.gradle.api.Project
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.testing.Test

/** Holds no state: Gradle only counts the tasks that use it. */
abstract class TestJvmLimit : BuildService<BuildServiceParameters.None>

/**
 * Caps how many `Test` tasks run at once across the whole build (`openscanner.maxTestJvms`, default 2).
 *
 * Each test task forks a 2 GB JVM. With `org.gradle.parallel` every worker could start one, which on a
 * 16 GB machine running the emulator exhausted RAM. One shared service, registered once per build, makes
 * Gradle queue the rest.
 */
internal fun Project.limitConcurrentTestJvms(test: Test) {
    val limit = gradle.sharedServices.registerIfAbsent("openscannerTestJvmLimit", TestJvmLimit::class.java) {
        maxParallelUsages.set(
            providers.gradleProperty("openscanner.maxTestJvms").map(String::toInt).orElse(2),
        )
    }
    test.usesService(limit)
}
