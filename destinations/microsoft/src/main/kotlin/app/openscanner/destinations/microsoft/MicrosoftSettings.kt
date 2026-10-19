// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

/**
 * How this build reaches Microsoft (FR-SND-009): the application id and the addresses the sign-in talks to.
 *
 * The addresses are fields rather than constants so a test can point the whole destination at a loopback server. The
 * app only
 * ever uses [fromBuildConfig]. One registration serves OneDrive, SharePoint and OneNote, so there is one redirect for
 * all three.
 */
data class MicrosoftSettings(
    /** The application (client) id, or empty when the build was made without one. */
    val clientId: String,
    val authorizationEndpoint: String = AUTHORIZATION_ENDPOINT,
    val tokenEndpoint: String = TOKEN_ENDPOINT,
    val graphBase: String = GRAPH_BASE,
    /**
     * Address prefixes an upload session may live at besides Microsoft's own hosts. Empty in the app; a test names its
     * server.
     */
    val trustedSessionPrefixes: List<String> = emptyList(),
) {
    /** False when there is no client id: the three destinations are then not offered at all. */
    val isConfigured: Boolean get() = clientId.isNotBlank()

    /** The scheme the sign-in page redirects to, which the manifest's placeholder declares. */
    val redirectScheme: String get() = schemeFor(clientId)

    /**
     * The redirect URI sent in the authorization request and again in the code exchange; Microsoft compares the two.
     */
    val redirectUri: String get() = "$redirectScheme://$REDIRECT_HOST"

    companion object {
        /** The `common` endpoints: a personal Microsoft account and a work or school account both sign in here. */
        const val AUTHORIZATION_ENDPOINT = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        const val TOKEN_ENDPOINT = "https://login.microsoftonline.com/common/oauth2/v2.0/token"
        const val GRAPH_BASE = "https://graph.microsoft.com/v1.0"

        const val REDIRECT_HOST = "auth"

        /** The scheme of a registration's redirect, `msal<client id>`, as Microsoft's own libraries name it. */
        private const val SCHEME_PREFIX = "msal"

        /** The scheme a build without a client id declares, so its manifest stays valid. Nothing redirects to it. */
        const val UNCONFIGURED_SCHEME = "app.openscanner.microsoft.unconfigured"

        /**
         * `msal` followed by the client id in lower case, which is how the root build script derives the same value. An
         * intent
         * filter's scheme is matched case-sensitively and Android lower-cases what it receives.
         */
        fun schemeFor(clientId: String): String {
            val id = clientId.trim()
            if (id.isEmpty()) return UNCONFIGURED_SCHEME
            return SCHEME_PREFIX + id.lowercase()
        }

        /** What this build was configured with (`openscanner.microsoftClientId`). */
        fun fromBuildConfig(): MicrosoftSettings = MicrosoftSettings(clientId = BuildConfig.MICROSOFT_CLIENT_ID)
    }
}
