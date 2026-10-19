// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.SecretVault

/** A site, a document library or a OneNote section the pickers list, with the id Graph gives it. */
data class MicrosoftPick(val id: String, val name: String)

/**
 * What the person chose in the pickers (FR-SND-009, FR-SND-014), kept in the `SecretVault` with the other
 * per-destination names.
 *
 * The vault is the store the module already has: a choice is not secret, but the vault needs no second storage, and it
 * is read the
 * same way wherever a destination's upload runs.
 */
internal class MicrosoftChoices(private val vault: SecretVault) {
    /** The SharePoint library uploads go to, or null until the person chooses one. */
    fun sharePointLibrary(): MicrosoftPick? {
        val id = vault.read(MicrosoftVaultNames.SHAREPOINT_DRIVE_ID) ?: return null
        return MicrosoftPick(id, vault.read(MicrosoftVaultNames.SHAREPOINT_DRIVE_NAME).orEmpty())
    }

    fun chooseSharePointLibrary(pick: MicrosoftPick) {
        vault.write(MicrosoftVaultNames.SHAREPOINT_DRIVE_ID, pick.id)
        vault.write(MicrosoftVaultNames.SHAREPOINT_DRIVE_NAME, pick.name)
    }

    /** The OneNote section pages go to, or null when the person chose none and the OpenScanner notebook is used. */
    fun oneNoteSection(): MicrosoftPick? {
        val id = vault.read(MicrosoftVaultNames.ONENOTE_SECTION_ID) ?: return null
        return MicrosoftPick(id, vault.read(MicrosoftVaultNames.ONENOTE_SECTION_NAME).orEmpty())
    }

    /** Chooses [pick] as the section, or, for null, goes back to the OpenScanner notebook's Scans section. */
    fun chooseOneNoteSection(pick: MicrosoftPick?) {
        if (pick == null) {
            vault.delete(MicrosoftVaultNames.ONENOTE_SECTION_ID)
            vault.delete(MicrosoftVaultNames.ONENOTE_SECTION_NAME)
        } else {
            vault.write(MicrosoftVaultNames.ONENOTE_SECTION_ID, pick.id)
            vault.write(MicrosoftVaultNames.ONENOTE_SECTION_NAME, pick.name)
        }
    }

    /** The Scans section found or created for the default notebook, remembered so it is looked up once. */
    fun defaultOneNoteSectionId(): String? = vault.read(MicrosoftVaultNames.ONENOTE_DEFAULT_SECTION_ID)

    fun rememberDefaultOneNoteSection(id: String?) {
        if (id == null) {
            vault.delete(MicrosoftVaultNames.ONENOTE_DEFAULT_SECTION_ID)
        } else {
            vault.write(MicrosoftVaultNames.ONENOTE_DEFAULT_SECTION_ID, id)
        }
    }
}
