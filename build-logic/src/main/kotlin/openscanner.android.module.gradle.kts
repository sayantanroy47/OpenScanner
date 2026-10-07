// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.namespaceFor
import app.openscanner.buildlogic.prepareLibraryUnitTests

plugins {
    // Every module that uses @Serializable needs this. Without it the annotation compiles, the
    // generated serializer does not exist, and the failure appears at the first navigation or the
    // first DataStore read rather than at build time.
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.android.library")
    id("openscanner.quality")
}

/** Namespace and the shared Android policy; see `openscanner.android.library`. */
configureAndroidLibrary(namespace = namespaceFor(path))

/**
 * The host test lane. This plugin applies `com.android.library` directly rather than through
 * `openscanner.android.library`, so it has to ask for the setup itself: without it a module's tests
 * compile against no JUnit at all, which is a whole-module failure rather than a missing assertion.
 */
prepareLibraryUnitTests()
