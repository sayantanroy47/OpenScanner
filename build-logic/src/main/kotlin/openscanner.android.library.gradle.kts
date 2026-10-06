import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.applyUnitTestLauncher
import app.openscanner.buildlogic.namespaceFor
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.withType

plugins {
    id("com.android.library")
}

configureAndroidLibrary(namespace = namespaceFor(path))
applyUnitTestLauncher()

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Dfile.encoding=UTF-8")
}
