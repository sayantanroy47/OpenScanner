// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

/**
 * How this build reaches Google (FR-SND-006): the OAuth client id and the addresses it talks to.
 *
 * The addresses are fields rather than constants so a test can point the whole destination at a loopback server. The
 * app only ever uses [fromBuildConfig].
 */
data class DriveSettings(
    /** The OAuth client id, or empty when the build was made without one. */
    val clientId: String,
    val authorizationEndpoint: String = AUTHORIZATION_ENDPOINT,
    val tokenEndpoint: String = TOKEN_ENDPOINT,
    val revokeEndpoint: String = REVOKE_ENDPOINT,
    val apiBase: String = API_BASE,
    val uploadBase: String = UPLOAD_BASE,
) {
    /** False when there is no client id: the destination is then not offered at all. */
    val isConfigured: Boolean get() = clientId.isNotBlank()

    /** The scheme the consent page redirects to, which the manifest's placeholder declares. */
    val redirectScheme: String get() = schemeFor(clientId)

    /** The redirect URI sent in the authorization request and again in the code exchange; Google compares the two. */
    val redirectUri: String get() = "$redirectScheme:$REDIRECT_PATH"

    companion object {
        const val AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"
        const val API_BASE = "https://www.googleapis.com/drive/v3"
        const val UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"

        /** Only files this app created or opened: the narrowest Drive scope, and the one FR-SND-006 names. */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"

        const val REDIRECT_PATH = "/oauth2redirect"

        /** The scheme a build without a client id declares, so its manifest stays valid. Nothing redirects to it. */
        const val UNCONFIGURED_SCHEME = "app.openscanner.drive.unconfigured"

        private const val CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"
        private const val SCHEME_PREFIX = "com.googleusercontent.apps."

        /**
         * Google's reversed client id: `123-abc.apps.googleusercontent.com` becomes
         * `com.googleusercontent.apps.123-abc`.
         * Lower case, because an intent filter's scheme is matched case-sensitively and Android lower-cases what it
         * receives.
         */
        fun schemeFor(clientId: String): String {
            val id = clientId.trim()
            if (id.isEmpty()) return UNCONFIGURED_SCHEME
            return SCHEME_PREFIX + id.removeSuffix(CLIENT_ID_SUFFIX).lowercase()
        }

        /** What this build was configured with (`openscanner.driveClientId`). */
        fun fromBuildConfig(): DriveSettings = DriveSettings(clientId = BuildConfig.DRIVE_CLIENT_ID)
    }
}
