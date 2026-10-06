import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.namespaceFor

plugins {
    id("com.android.library")
}

/** Namespace and the shared Android policy; see `openscanner.android.library`. */
configureAndroidLibrary(namespace = namespaceFor(path))
