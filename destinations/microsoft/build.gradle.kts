// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    // The library and section pickers are Compose screens, so this module takes the Compose convention.
    id("openscanner.android.compose")
    // Contributes the OneDrive, SharePoint and OneNote destinations and their picker entries to the app's graph (ADR-0014).
    id("openscanner.metro")
}

/*
 * The application (client) id and its redirect scheme are derived once in the root build script (`openscanner.microsoftClientId`,
 * owner-provided and never in the repository). The app sets the manifest placeholder from the same value: a library's own
 * placeholders are not merged into the app, so the scheme in this module's manifest is resolved there.
 */
val microsoftClientId: String = rootProject.extra["openscanner.microsoftClientId"] as String
val microsoftRedirectScheme: String = rootProject.extra["openscanner.microsoftRedirectScheme"] as String

android {
    buildFeatures { buildConfig = true }

    defaultConfig {
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"$microsoftClientId\"")
        buildConfigField("String", "MICROSOFT_REDIRECT_SCHEME", "\"$microsoftRedirectScheme\"")
        // The redirect activity's intent filter names the scheme; the module's own test manifest needs it too, not only the app's.
        manifestPlaceholders["microsoftRedirectScheme"] = microsoftRedirectScheme
    }
}

dependencies {
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:security"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    // The KTX toUri (the form of Uri.parse) builds the sign-in link.
    implementation(libs.androidx.core)
    implementation(project(":core:navigation"))
    implementation(project(":core:ui"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
