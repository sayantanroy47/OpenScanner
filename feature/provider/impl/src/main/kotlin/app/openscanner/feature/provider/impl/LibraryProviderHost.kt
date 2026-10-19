// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

/**
 * What the documents provider needs from the app (M7 7.5, FR-INT-003). The system creates a provider on its own, outside the graph, so
 * it reaches the library through the application, which implements this interface and returns the read service from its graph.
 * Nothing is built when the provider starts; the first query asks for the service.
 */
interface LibraryProviderHost {
    /** The library, as the provider reads it. */
    val libraryReadService: LibraryReadService
}
