// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:navigation"))
    api(project(":core:ui"))
    api(libs.navigation3.runtime)
    api(project(":engine:imaging:api"))
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
}
