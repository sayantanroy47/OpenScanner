// Root build file. All real configuration lives in build-logic convention plugins
// (ADR-0014); this file only sets build-wide switches and applies the
// build-wide quality plugins.

plugins {
    alias(libs.plugins.dependencyanalysis)
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room3) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    // `checkModuleGraph` and `verifyAll` (M1 plan 1.1-07, 1.1-12), kept in Kotlin with the rest of the
    // build rather than in this file.
    id("openscanner.root")
}

// `openscanner.native = prebuilt | source` (ADR-0013). Each engine moves to `source` in the ROADMAP
// Milestone 1 phase that builds it; no prebuilt native artifact ships in a release.
val nativeProvider = providers.gradleProperty("openscanner.native").orElse("prebuilt")
extra["openscanner.native"] = nativeProvider.get()

// The Google Drive OAuth client id (phase 2.4, FR-SND-006). It belongs to whoever publishes the build, so it is never in the
// repository: `-Popenscanner.driveClientId=...` or the OPENSCANNER_DRIVE_CLIENT_ID environment variable. Empty means the build
// does not offer Drive. The redirect scheme is derived here once, because the app's manifest placeholder and the Drive
// module's BuildConfig must agree on it.
val driveClientId: String = (
    providers.gradleProperty("openscanner.driveClientId")
        .orElse(providers.environmentVariable("OPENSCANNER_DRIVE_CLIENT_ID"))
        .orNull ?: ""
    ).trim()
require(driveClientId.all { it.isLetterOrDigit() || it in ".-_" }) {
    "openscanner.driveClientId may only hold letters, digits, '.', '-' and '_'"
}
extra["openscanner.driveClientId"] = driveClientId
extra["openscanner.driveRedirectScheme"] = if (driveClientId.isEmpty()) {
    "app.openscanner.drive.unconfigured"
} else {
    // Google's reversed client id: 123-abc.apps.googleusercontent.com becomes com.googleusercontent.apps.123-abc.
    "com.googleusercontent.apps." + driveClientId.removeSuffix(".apps.googleusercontent.com").lowercase()
}

// The other OAuth clients (phase 7.1/7.4, FR-SND-009, FR-SND-014), on the same terms as Drive's: owner-provided, never in the
// repository, empty means the build does not offer that service. `-Popenscanner.<name>=...` or the environment variable.
// Each redirect scheme is derived here once, because the app's manifest placeholder and the module's BuildConfig must agree.
fun oauthValue(property: String, environment: String): String {
    val value = (
        providers.gradleProperty(property).orElse(providers.environmentVariable(environment)).orNull ?: ""
        ).trim()
    require(value.all { it.isLetterOrDigit() || it in ".-_" }) { "$property may only hold letters, digits, '.', '-' and '_'" }
    return value
}

// Microsoft identity platform (OneDrive, SharePoint, OneNote): a public client, redirect `msal<client id>://auth`.
val microsoftClientId = oauthValue("openscanner.microsoftClientId", "OPENSCANNER_MICROSOFT_CLIENT_ID")
extra["openscanner.microsoftClientId"] = microsoftClientId
extra["openscanner.microsoftRedirectScheme"] =
    if (microsoftClientId.isEmpty()) "app.openscanner.microsoft.unconfigured" else "msal" + microsoftClientId.lowercase()

// Dropbox: the app key of a PKCE app, redirect `db-<app key>://`.
val dropboxAppKey = oauthValue("openscanner.dropboxAppKey", "OPENSCANNER_DROPBOX_APP_KEY")
extra["openscanner.dropboxAppKey"] = dropboxAppKey
extra["openscanner.dropboxRedirectScheme"] =
    if (dropboxAppKey.isEmpty()) "app.openscanner.dropbox.unconfigured" else "db-" + dropboxAppKey.lowercase()

// Box: Box's token endpoint wants the client secret as well, so a Box build needs both. Redirect `boxsdk-<client id>://`.
val boxClientId = oauthValue("openscanner.boxClientId", "OPENSCANNER_BOX_CLIENT_ID")
val boxClientSecret = oauthValue("openscanner.boxClientSecret", "OPENSCANNER_BOX_CLIENT_SECRET")
extra["openscanner.boxClientId"] = if (boxClientSecret.isEmpty()) "" else boxClientId
extra["openscanner.boxClientSecret"] = if (boxClientId.isEmpty()) "" else boxClientSecret
extra["openscanner.boxRedirectScheme"] =
    if (boxClientId.isEmpty() || boxClientSecret.isEmpty()) "app.openscanner.box.unconfigured" else "boxsdk-" + boxClientId.lowercase()

// ---------------------------------------------------------------------------------------------
// Auto-wiring (ADR-0014): `app` depends on every feature impl and plug-in module.
// The list is computed once, here, from the module set that settings.gradle.kts discovered, so
// adding a feature needs no edit to app/build.gradle.kts.
// ---------------------------------------------------------------------------------------------
extra["openscanner.autoWiredModules"] = project.allprojects
    .map { it.path }
    .filter { path ->
        (path.startsWith(":feature:") && path.endsWith(":impl")) || path.startsWith(":capture:") ||
            path.startsWith(":destinations:")
    }
    .sorted()

// ---------------------------------------------------------------------------------------------
// Module taxonomy (ADR-0014) — the shape of the whole build, declared as data so
// the Konsist architecture tests and the module generator read one source of truth.
// ---------------------------------------------------------------------------------------------
extra["openscanner.moduleTaxonomy"] = mapOf(
    "app" to setOf("core", "feature", "engine", "capture", "destinations"),
    "core" to setOf("core"),
    "feature" to setOf("core", "engine", "feature-api"),
    "capture" to setOf("feature-api", "engine", "core-ui"),
    // A destination is a plug-in point (ADR-0014): one host `feature:sendto:api`, plus core and engine contracts.
    "destinations" to setOf("core", "feature-api", "engine"),
    "engine" to setOf("core-model", "core-common"),
)

dependencyAnalysis {
    issues {
        all {
            onUnusedDependencies { severity("fail") }
            onUsedTransitiveDependencies { severity("warn") }
            onIncorrectConfiguration { severity("fail") }
            onUnusedAnnotationProcessors { severity("fail") }
            onRedundantPlugins { severity("fail") }
        }
    }
}
