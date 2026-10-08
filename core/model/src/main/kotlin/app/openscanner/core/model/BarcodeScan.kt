// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * One thing the barcode mode read, as the history shows it (M1 1.7-09).
 *
 * [symbology] is the engine's `Symbology.name`; the model keeps it as a string so `core` does not depend on an engine
 * and a symbology added later reads back as the same text it was written as.
 */
data class BarcodeScan(
    val id: String,
    val text: String,
    val symbology: String,
    val scannedAtEpochMillis: Long,
)
