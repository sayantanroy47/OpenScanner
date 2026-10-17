// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.api

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.ViewerRoute

/**
 * The viewer's public contract for the rest of the app (M3 3.1): which documents it opens.
 *
 * A PDF document has no pages for the document screen to show, so any feature that is about to open one asks this first and
 * goes to the viewer when it returns a route. Null means the document screen is the right place.
 */
fun pdfViewerRouteFor(document: Document): ViewerRoute? =
    if (document.kind == DocumentKind.PDF) ViewerRoute(document.id.value) else null
