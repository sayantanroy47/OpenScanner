import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.namespaceFor
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.withType

plugins {
    id("com.android.library")
}

configureAndroidLibrary(namespace = namespaceFor(path))

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Dfile.encoding=UTF-8")
}
