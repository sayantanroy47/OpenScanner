// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.DocumentType
import app.openscanner.feature.sendto.api.DestinationIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a saved place sends by default, and which formats the adjust step offers (Milestone R, R.9). */
class SharePlacesTest {
    private fun profile(format: String, preset: String?) = DestinationProfile(
        id = 4L,
        name = "Accountant",
        destinationId = DestinationIds.FOLDER,
        subfolder = "Tax",
        format = format,
        namingTemplate = null,
        compressionPresetId = preset,
        hasPassword = false,
        conflict = "KEEP_BOTH",
        order = 0,
        createdAt = 0L,
    )

    @Test
    fun `a scan is shared as a PDF, pictures or text`() {
        assertEquals(listOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.TXT), SharePlaces.primaryFormats(DocumentType.RECEIPT))
        assertEquals(listOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.TXT), SharePlaces.primaryFormats(null))
    }

    @Test
    fun `a table is shared as a spreadsheet, CSV or PDF, and evidence with its record`() {
        assertEquals(listOf(ExportFormat.XLSX, ExportFormat.CSV, ExportFormat.PDF), SharePlaces.primaryFormats(DocumentType.TABLE))
        assertEquals(
            listOf(ExportFormat.EVIDENCE, ExportFormat.PDF, ExportFormat.JPG),
            SharePlaces.primaryFormats(DocumentType.EVIDENCE),
        )
    }

    @Test
    fun `the size segments are Original, Fits email and Smallest, and a ceiling maps back to the preset that has it`() {
        assertEquals(listOf(null, "email_10mb", "smallest"), SharePlaces.SIZE_PRESET_IDS)
        assertEquals(10L * 1024 * 1024, SharePlaces.capOf("email_10mb"))
        assertEquals(1_000_000L, SharePlaces.capOf("smallest"))
        assertNull(SharePlaces.capOf(null))
        assertNull(SharePlaces.capOf("print_quality"))

        assertEquals("email_10mb", SharePlaces.presetFor(10L * 1024 * 1024))
        assertEquals("smallest", SharePlaces.presetFor(1_000_000L))
        // A custom ceiling no preset or Size row ceiling has is not kept by a place: the place keeps only what the queue can rebuild.
        assertNull(SharePlaces.presetFor(500L * 1024))
        assertNull(SharePlaces.presetFor(null))
    }

    @Test
    fun `the Size row's ceilings are kept by id, so a place keeps Under 1 MB and the queue builds it to that cap`() {
        val oneMegabyte = 1024L * 1024L
        assertEquals(oneMegabyte, SharePlaces.capOf("under_1mb"))
        assertEquals("under_1mb", SharePlaces.presetFor(oneMegabyte))
        assertEquals(oneMegabyte, SharePlaces.ceilingOf("under_1mb", app.openscanner.core.domain.export.ExportFormat.PDF))
        assertNull(SharePlaces.ceilingOf("under_1mb", app.openscanner.core.domain.export.ExportFormat.ZIP))
    }

    @Test
    fun `a picture place keeps Fits email and Smallest as the caps they are, and a PDF keeps its own preset`() {
        val jpg = app.openscanner.core.domain.export.ExportFormat.JPG
        val pdf = app.openscanner.core.domain.export.ExportFormat.PDF
        // The share sheet offers both caps for a picture, and presetFor keeps them by id: the queue must build the picture under the cap
        // (A10b-203). Before this, a JPG place that kept "Fits email" sent its pictures with no cap at all.
        assertEquals(10L * 1024 * 1024, SharePlaces.ceilingOf("email_10mb", jpg))
        assertEquals(1_000_000L, SharePlaces.ceilingOf("smallest", jpg))
        assertNull(SharePlaces.ceilingOf("print_quality", jpg))
        // A PDF preset is built from its own spec (quality, bit depth, text layer), so the ceiling path does not take it.
        assertNull(SharePlaces.ceilingOf("email_10mb", pdf))
        assertEquals("email_10mb", SharePlaces.presetFor(10L * 1024 * 1024))
    }

    @Test
    fun `a profile's default is its own format and preset`() {
        val default = SharePlaces.ofProfile(profile(format = "jpg", preset = "smallest"))

        assertEquals(PlaceDefault(ExportFormat.JPG, "smallest"), default)
        assertEquals(1_000_000L, default.sizeTargetBytes)
    }

    @Test
    fun `a destination that was never set sends the send settings format, at its original size`() {
        val default = SharePlaces.ofDestination(SendToSettings.Default, DestinationIds.FOLDER)

        assertEquals(PlaceDefault(ExportFormat.PDF, null), default)
        assertNull(default.sizeTargetBytes)
    }

    @Test
    fun `a destination keeps the format and preset saved for it, and no other place's`() {
        val settings = SendToSettings(
            placeFormats = mapOf(DestinationIds.DRIVE to ExportFormat.XLSX.id),
            placePresets = mapOf(DestinationIds.DRIVE to "email_10mb"),
        )

        assertEquals(PlaceDefault(ExportFormat.XLSX, "email_10mb"), SharePlaces.ofDestination(settings, DestinationIds.DRIVE))
        assertEquals(PlaceDefault(ExportFormat.PDF, null), SharePlaces.ofDestination(settings, DestinationIds.FOLDER))
    }

    @Test
    fun `an email place that was never set opens on Fits email, and one set to Original keeps Original`() {
        // X3-005: the email default applies until the person picks a size; picking Original must stick, not fall back to Fits email.
        assertEquals(PlaceDefault(ExportFormat.PDF, "email_10mb"), SharePlaces.ofDestination(SendToSettings.Default, DestinationIds.EMAIL))
        assertEquals(
            PlaceDefault(ExportFormat.PDF, "email_10mb"),
            SharePlaces.ofDestination(SendToSettings.Default, DestinationIds.EMAIL_SELF),
        )
        val original =
            SendToSettings(placePresets = mapOf(DestinationIds.EMAIL to SharePlaces.storedPresetFor(DestinationIds.EMAIL, null)!!))
        assertEquals(PlaceDefault(ExportFormat.PDF, null), SharePlaces.ofDestination(original, DestinationIds.EMAIL))
        // Only an email place keeps the Original entry; any other place keeps none, so it stays at Original by having no entry.
        assertNull(SharePlaces.storedPresetFor(DestinationIds.FOLDER, null))
        assertEquals("email_10mb", SharePlaces.storedPresetFor(DestinationIds.EMAIL, "email_10mb"))
    }
}
