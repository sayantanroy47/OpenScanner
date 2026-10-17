// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    // The form model (fields, options, scripts) and the page text the label finder reads.
    api(project(":engine:pdf:api"))
}
