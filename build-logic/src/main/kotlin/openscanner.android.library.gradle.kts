import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.applyUnitTestLauncher
import app.openscanner.buildlogic.namespaceFor
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.withType

plugins {
    // Every module that uses @Serializable needs this. Without it the annotation compiles, the
    // generated serializer does not exist, and the failure appears at the first navigation or the
    // first DataStore read rather than at build time.
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.android.library")
}

configureAndroidLibrary(namespace = namespaceFor(path))
applyUnitTestLauncher()

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Dfile.encoding=UTF-8")
}
