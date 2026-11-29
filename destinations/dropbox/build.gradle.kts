// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    // Contributes `DropboxDestination` to the app's `Set<UploadDestination>` (ADR-0014).
    id("openscanner.metro")
}

/*
 * The app key and the redirect scheme are derived once in the root build script (`openscanner.dropboxAppKey`, owner-provided and
 * never in the repository). The app sets the manifest placeholder from the same value: a library's own placeholders are not merged
 * into the app, so the scheme in this module's manifest is resolved there.
 */
val dropboxAppKey: String = rootProject.extra["openscanner.dropboxAppKey"] as String
val dropboxRedirectScheme: String = rootProject.extra["openscanner.dropboxRedirectScheme"] as String

android {
    buildFeatures { buildConfig = true }

    defaultConfig {
        buildConfigField("String", "DROPBOX_APP_KEY", "\"$dropboxAppKey\"")
        buildConfigField("String", "DROPBOX_REDIRECT_SCHEME", "\"$dropboxRedirectScheme\"")
        // The redirect activity's intent filter names the scheme; the module's own test manifest needs it too, not only the app's.
        manifestPlaceholders["dropboxRedirectScheme"] = dropboxRedirectScheme
    }
}

dependencies {
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:security"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // The KTX toUri (the form of Uri.parse) builds the sign-in link.
    implementation(libs.androidx.core)
}
