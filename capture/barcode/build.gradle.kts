// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    implementation(project(":feature:camera:api"))
    implementation(project(":core:model"))
}
