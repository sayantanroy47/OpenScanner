// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * The PDF engine versions (ARD 7.4).
 *
 * They live next to the interface rather than inside an implementation, because the version is part
 * of every export and render cache key and the *caller* stores it. Bumping one invalidates the
 * affected caches lazily instead of shipping a file that no longer matches what the app draws.
 */
object PdfEngineVersion {
    /** The in-tree writer: single-pass, DCT passthrough, deterministic (Phase 4). */
    const val HANDWRITTEN = "handwritten-pdf-1"

    /** The MuPDF-backed writer, which Phase 13 makes the default (ADR-0002). */
    const val MUPDF = "mupdf-1.28.5"
}
