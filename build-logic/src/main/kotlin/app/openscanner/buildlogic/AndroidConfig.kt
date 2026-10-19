// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import org.gradle.api.JavaVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Shared Android configuration for every module (ARD §17, ADR-0014).
 *
 * SDK levels, Java/Kotlin target and the `foss`/`play` flavor dimension are declared once here and
 * inherited by every module, so a module build file only states what makes it different.
 */
internal object AndroidConfig {
    const val COMPILE_SDK = 37
    const val TARGET_SDK = 36
    const val MIN_SDK = 26

    /** Android bytecode stays at Java 17 even though JDK 24 builds it (D1, ROADMAP §2.2). */
    val JAVA_VERSION = JavaVersion.VERSION_17
    val JVM_TARGET = JvmTarget.JVM_17

    /** ADR-0006: `foss` (no proprietary dependencies) and `play`. */
    const val FLAVOR_DIMENSION = "store"

    /**
     * The third flavour (D12, FR-SEC-014): `foss` with no `INTERNET` permission at all, so the merged manifest cannot reach the
     * network. Its name is the one `checkOfflineManifest` and the classpath gate look for, so it is declared once here.
     */
    const val OFFLINE_FLAVOR = "fossOffline"

    /**
     * The NDK every native module builds with (ADR-0013).
     *
     * Pinned rather than inherited from AGP, because this is the first release that emits
     * **16 KB-page-aligned** shared libraries and Play requires that alignment. AGP's own default moves with
     * the AGP version, so a module relying on it would silently produce a library that fails Play's check
     * after an upgrade — a failure that appears at submission rather than at build time.
     */
    const val NDK_VERSION = "28.2.13676358"

    /** The CMake AGP is told to use, matching what the SDK ships so the version is not left to chance. */
    const val CMAKE_VERSION = "3.22.1"

    /**
     * The ABIs a native module builds for.
     *
     * `arm64-v8a` and `armeabi-v7a` are the phones. **`x86_64` is not an afterthought**: the plan's own
     * acceptance test for 1.1-21 is a round trip *on the emulator*, and the only images installed here are
     * x86_64 — so without it the native code could be built but never run in this repository.
     */
    val NATIVE_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
}
