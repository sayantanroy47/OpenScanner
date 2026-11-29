// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    // Contributes `DriveDestination` to the app's `Set<UploadDestination>` (ADR-0014).
    id("openscanner.metro")
}

/*
 * The OAuth client id and its redirect scheme are derived once in the root build script (`openscanner.driveClientId`, owner-
 * provided and never in the repository). The app sets the manifest placeholder from the same value: a library's own
 * placeholders are not merged into the app, so the scheme in this module's manifest is resolved there.
 */
val driveClientId: String = rootProject.extra["openscanner.driveClientId"] as String
val driveRedirectScheme: String = rootProject.extra["openscanner.driveRedirectScheme"] as String

android {
    buildFeatures { buildConfig = true }

    defaultConfig {
        buildConfigField("String", "DRIVE_CLIENT_ID", "\"$driveClientId\"")
        buildConfigField("String", "DRIVE_REDIRECT_SCHEME", "\"$driveRedirectScheme\"")
        // The redirect activity's intent filter names the scheme; the module's own test manifest needs it too, not only the app's.
        manifestPlaceholders["driveRedirectScheme"] = driveRedirectScheme
    }
}

dependencies {
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:security"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    // Google Docs and Google Sheets read the document's text and tables from the library (FR-SND-014).
    implementation(project(":core:data"))
    implementation(project(":core:domain"))
    implementation(project(":engine:ocr:table"))
    implementation(project(":engine:office"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // The KTX toUri (the form of Uri.parse) builds the sign-in link.
    implementation(libs.androidx.core)
}
