// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.configureAndroidLibrary
import app.openscanner.buildlogic.namespaceFor
import com.android.build.api.dsl.LibraryExtension
import org.gradle.kotlin.dsl.configure

plugins {
    // Every module that uses @Serializable needs this. Without it the annotation compiles, the
    // generated serializer does not exist, and the failure appears at the first navigation or the
    // first DataStore read rather than at build time.
    id("org.jetbrains.kotlin.plugin.serialization")
    id("openscanner.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

extensions.configure<LibraryExtension> {
    buildFeatures {
        compose = true
    }
}
