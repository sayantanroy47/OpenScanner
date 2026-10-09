// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * The PDF engine version (ARD 7.4).
 *
 * It lives next to the interface rather than inside an implementation, because the version is part of every export and
 * render cache key and the *caller* stores it. Bumping it invalidates the affected caches lazily instead of shipping a
 * file that no longer matches what the app draws.
 */
object PdfEngineVersion {
    /** MuPDF built from `third_party/mupdf` (ADR-0002), with the writer's own revision after the dash. */
    const val MUPDF = "mupdf-1.28.5-1"
}
