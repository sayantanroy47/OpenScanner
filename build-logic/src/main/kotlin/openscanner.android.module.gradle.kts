import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.namespaceFor

plugins {
    // Every module that uses @Serializable needs this. Without it the annotation compiles, the
    // generated serializer does not exist, and the failure appears at the first navigation or the
    // first DataStore read rather than at build time.
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.android.library")
}

/** Namespace and the shared Android policy; see `openscanner.android.library`. */
configureAndroidLibrary(namespace = namespaceFor(path))
