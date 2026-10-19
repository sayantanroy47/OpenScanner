// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

/**
 * How this build reaches Dropbox (FR-SND-009): the app key and the addresses it talks to.
 *
 * The addresses are fields rather than constants so a test can point the whole destination at a loopback server. The app only
 * ever uses [fromBuildConfig].
 */
data class DropboxSettings(
    /** The app key of the Dropbox app, or empty when the build was made without one. */
    val appKey: String,
    val authorizationEndpoint: String = AUTHORIZATION_ENDPOINT,
    val tokenEndpoint: String = TOKEN_ENDPOINT,
    val rpcBase: String = RPC_BASE,
    val contentBase: String = CONTENT_BASE,
) {
    /** False when there is no app key: the destination is then not offered at all. */
    val isConfigured: Boolean get() = appKey.isNotBlank()

    /** The scheme the consent page redirects to, which the manifest's placeholder declares. */
    val redirectScheme: String get() = schemeFor(appKey)

    /** The redirect URI sent in the authorization request and again in the code exchange; Dropbox compares the two. */
    val redirectUri: String get() = "$redirectScheme://$REDIRECT_HOST"

    companion object {
        const val AUTHORIZATION_ENDPOINT = "https://www.dropbox.com/oauth2/authorize"
        const val TOKEN_ENDPOINT = "https://api.dropboxapi.com/oauth2/token"
        const val RPC_BASE = "https://api.dropboxapi.com/2"
        const val CONTENT_BASE = "https://content.dropboxapi.com/2"

        /** The host of the redirect. The scheme is the app's own, so no other app can receive the reply. */
        const val REDIRECT_HOST = "auth"

        /** The scheme a build without an app key declares, so its manifest stays valid. Nothing redirects to it. */
        const val UNCONFIGURED_SCHEME = "app.openscanner.dropbox.unconfigured"

        /** Dropbox's scheme for an app key: `db-<app key>`, lower case, as the Dropbox console registers it. */
        fun schemeFor(appKey: String): String {
            val key = appKey.trim()
            if (key.isEmpty()) return UNCONFIGURED_SCHEME
            return "db-" + key.lowercase()
        }

        /** What this build was configured with (`openscanner.dropboxAppKey`). */
        fun fromBuildConfig(): DropboxSettings = DropboxSettings(appKey = BuildConfig.DROPBOX_APP_KEY)
    }
}
