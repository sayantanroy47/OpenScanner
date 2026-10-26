// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.DocumentType

/**
 * What a saved place sends by default (Milestone R, R.9): its format, and the size preset its file is made to.
 *
 * A place keeps these between shares. A profile keeps them on its row; a destination that is not a profile keeps them in the send
 * settings, by destination id. The share sheet's adjust step opens on them and saves the person's changes back to the place.
 */
data class PlaceDefault(val format: ExportFormat, val presetId: String?) {
    /** The size ceiling the sheet's Size segment shows for this default: the preset's cap, or null for Original. */
    val sizeTargetBytes: Long? get() = SharePlaces.capOf(presetId)
}

/** The rules a saved place's defaults follow, kept pure so a test states them without the sheet. */
object SharePlaces {
    /**
     * The Size segments a place offers, in order: Original (no preset), Fits email, Smallest. A place can only keep one of these,
     * because the queue builds its file from a preset; a custom ceiling belongs to a share that is not sent to a place.
     */
    val SIZE_PRESET_IDS: List<String?> = listOf(null, "email_10mb", "smallest")

    /**
     * The Size row's own ceilings, the three the share sheet offers beyond the built-in presets (ShareScreen's SizeTargetRow). A place
     * keeps one by id, as it keeps a preset: the queue builds its file from an id and nothing else, so a ceiling without an id would be
     * dropped on every send.
     */
    private val SIZE_CEILINGS: Map<String, Long> = linkedMapOf(
        "under_1mb" to 1024L * 1024L,
        "under_500kb" to 1024L * 1024L / 2,
        "under_200kb" to 1024L * 1024L / 5,
    )

    /** The cap of the built-in preset or the Size row ceiling [presetId], or null for no preset or one with no cap. */
    fun capOf(presetId: String?): Long? = presetId?.let { id ->
        SIZE_CEILINGS[id] ?: ExportPresets.builtIn().firstOrNull { it.id == id }?.maxBytes
    }

    /**
     * The size ceiling a place's [presetId] names, when it names one of the Size row's ceilings and the format is one a ceiling applies to
     * (a PDF or a picture): the queue builds the file to fit under it. Null for every other id.
     */
    fun ceilingOf(presetId: String?, format: ExportFormat): Long? =
        presetId?.let { SIZE_CEILINGS[it] }?.takeIf { format == ExportFormat.PDF || format == ExportFormat.JPG }

    /**
     * The preset or Size row ceiling whose cap is exactly [sizeTargetBytes], or null when none is: a place keeps only the presets it can
     * rebuild.
     */
    fun presetFor(sizeTargetBytes: Long?): String? = sizeTargetBytes?.let { bytes ->
        SIZE_CEILINGS.entries.firstOrNull { it.value == bytes }?.key
            ?: ExportPresets.builtIn().firstOrNull { it.format == ExportFormat.PDF && it.maxBytes == bytes }?.id
    }

    /** The default of a profile: its own format and compression preset (FR-SND-008). */
    fun ofProfile(profile: DestinationProfile): PlaceDefault =
        PlaceDefault(ProfileStore.formatOf(profile), profile.compressionPresetId)

    /** The default of a destination that is not a profile, from the send settings; a place never set sends [SendQueue.sendFormat]. */
    fun ofDestination(settings: SendToSettings, destinationId: String): PlaceDefault = PlaceDefault(
        format = settings.placeFormats[destinationId]?.let { ExportFormat.fromId(it) } ?: SendQueue.sendFormat(settings),
        presetId = settings.placePresets[destinationId],
    )

    /**
     * The three formats the adjust step's Format segments offer for a document: the ones its kind is shared as. Every other format is
     * under "More formats and options".
     */
    fun primaryFormats(docType: DocumentType?): List<ExportFormat> = when (docType) {
        DocumentType.TABLE -> listOf(ExportFormat.XLSX, ExportFormat.CSV, ExportFormat.PDF)
        DocumentType.EVIDENCE -> listOf(ExportFormat.EVIDENCE, ExportFormat.PDF, ExportFormat.JPG)
        else -> listOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.TXT)
    }
}
