// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

/**
 * How this build reaches Box (FR-SND-009): the client id and secret, and the addresses it talks to.
 *
 * Box's token endpoint takes the client secret even for a native app, so the secret is owner-provided and ships in the build, as
 * the root build script documents. Anyone who unpacks the APK can read it; it is therefore only as private as the Box app's own
 * settings allow, and a Box app that is not meant for public distribution should not be shipped this way.
 *
 * The addresses are fields rather than constants so a test can point the whole destination at a loopback server. The app only uses
 * [fromBuildConfig].
 */
data class BoxSettings(
    /** The client id of the Box app, or empty when the build was made without one. */
    val clientId: String,
    /** The client secret of the Box app, or empty. Both must be present for Box to be offered. */
    val clientSecret: String,
    val authorizationEndpoint: String = AUTHORIZATION_ENDPOINT,
    val tokenEndpoint: String = TOKEN_ENDPOINT,
    val revokeEndpoint: String = REVOKE_ENDPOINT,
    val apiBase: String = API_BASE,
    val uploadBase: String = UPLOAD_BASE,
) {
    /** False unless both the id and the secret are present: the destination is then not offered at all. */
    val isConfigured: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    /** The scheme the consent page redirects to, which the manifest's placeholder declares. */
    val redirectScheme: String get() = schemeFor(clientId)

    /** The redirect URI sent in the authorization request and again in the code exchange; Box compares the two when present. */
    val redirectUri: String get() = "$redirectScheme://$REDIRECT_HOST"

    companion object {
        const val AUTHORIZATION_ENDPOINT = "https://account.box.com/api/oauth2/authorize"
        const val TOKEN_ENDPOINT = "https://api.box.com/oauth2/token"
        const val REVOKE_ENDPOINT = "https://api.box.com/oauth2/revoke"
        const val API_BASE = "https://api.box.com/2.0"
        const val UPLOAD_BASE = "https://upload.box.com/api/2.0"

        /** The host of the redirect. The scheme is the app's own, so no other app can receive the reply. */
        const val REDIRECT_HOST = "auth"

        /** The scheme a build without a client id declares, so its manifest stays valid. Nothing redirects to it. */
        const val UNCONFIGURED_SCHEME = "app.openscanner.box.unconfigured"

        /** Box's scheme for a client id: `boxsdk-<client id>`, lower case, as the root build script derives it. */
        fun schemeFor(clientId: String): String {
            val id = clientId.trim()
            if (id.isEmpty()) return UNCONFIGURED_SCHEME
            return "boxsdk-" + id.lowercase()
        }

        /** What this build was configured with (`openscanner.boxClientId` and `openscanner.boxClientSecret`). */
        fun fromBuildConfig(): BoxSettings =
            BoxSettings(clientId = BuildConfig.BOX_CLIENT_ID, clientSecret = BuildConfig.BOX_CLIENT_SECRET)
    }
}
