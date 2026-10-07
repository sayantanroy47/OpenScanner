// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.contract

import androidx.navigation3.runtime.NavKey

/**
 * The camera's public contract (ADR-0014: features talk through `api` modules only).
 *
 * Another feature that needs to start a capture session - the library's Scan orb, the onboarding
 * explainer, a future quick action - depends on this and not on the camera's implementation. That is
 * what keeps the dependency graph acyclic while letting several features open the viewfinder.
 */
interface CameraLauncher {
    /** The route a caller navigates to in order to capture, optionally in a specific mode. */
    fun captureRoute(modeId: String? = null): NavKey
}

/** The mode the camera was opened in, carried by the route. */
interface CameraRouteArgs {
    val modeId: String?
}
