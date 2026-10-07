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
    // `ktlintCheck` and `ktlintFormat` (1.1-05), on every module rather than on the ones that remember.
    id("openscanner.quality")
}

configureAndroidLibrary(namespace = namespaceFor(path))

// The host test lane, shared by every library: the JDK launcher, the module opens Robolectric needs
// on JDK 24 (1.1-02), Android resources for Robolectric, and the test fixtures' dependencies. A
// module adds its own extra test dependencies on top; it never re-states these.
prepareLibraryUnitTests()
