// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    // The maker is a composable contract, so the module needs the Compose compiler; it holds no screen of its own.
    id("openscanner.android.compose")
}

dependencies {
    // The kinds a signature is made as (signature, initials, stamp): the engine's pure contract.
    api(project(":engine:signature:api"))
    api(platform(libs.compose.bom))
    api(libs.compose.runtime)
    api(libs.compose.ui)
}
