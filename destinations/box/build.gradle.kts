// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    // Contributes `BoxDestination` to the app's `Set<UploadDestination>` (ADR-0014).
    id("openscanner.metro")
}

/*
 * The client id, the client secret and the redirect scheme are derived once in the root build script (`openscanner.boxClientId`
 * and `openscanner.boxClientSecret`, owner-provided and never in the repository). Box's token endpoint wants the secret even from a
 * native app, so a build without both is not offered Box. The app sets the manifest placeholder from the same value: a library's own
 * placeholders are not merged into the app.
 */
val boxClientId: String = rootProject.extra["openscanner.boxClientId"] as String
val boxClientSecret: String = rootProject.extra["openscanner.boxClientSecret"] as String
val boxRedirectScheme: String = rootProject.extra["openscanner.boxRedirectScheme"] as String

android {
    buildFeatures { buildConfig = true }

    defaultConfig {
        buildConfigField("String", "BOX_CLIENT_ID", "\"$boxClientId\"")
        buildConfigField("String", "BOX_CLIENT_SECRET", "\"$boxClientSecret\"")
        buildConfigField("String", "BOX_REDIRECT_SCHEME", "\"$boxRedirectScheme\"")
        // The redirect activity's intent filter names the scheme; the module's own test manifest needs it too, not only the app's.
        manifestPlaceholders["boxRedirectScheme"] = boxRedirectScheme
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
