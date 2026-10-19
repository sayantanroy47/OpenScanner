// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * A destination profile (M7 phase 7.1, FR-SND-008): one named way of sending to an upload destination, with its own folder, format,
 * naming, compression, password and conflict rule. The person sends a document "to Accounts" rather than to "Folder" and re-answers
 * the same questions every time.
 *
 * A profile is a row, not a setting, so the queue, the share sheet and a rule's *Send to* all name it the same way: `profile:<id>`
 * (`DestinationIds.profile`). Nothing here names a feature. The choices a feature owns are stored as their ids: [format] is
 * `ExportFormat.id`, [conflict] is the name of the destination's conflict policy, and [compressionPresetId] is a preset id.
 *
 * The password is not a field. It is a secret in the vault under `profile.<id>.password`, and [hasPassword] only says it is there.
 */
data class DestinationProfile(
    /** The row's id; 0 for a profile not yet saved. */
    val id: Long,
    /** The name the person gave it, as the share sheet and the settings show it. */
    val name: String,
    /** The upload destination the profile sends to. Never another profile. */
    val destinationId: String,
    /** A folder under the destination's root, or null for the root itself. */
    val subfolder: String?,
    /** The export format, as `ExportFormat.id`. */
    val format: String,
    /** The file-name template, or null for the global one from the send settings. */
    val namingTemplate: String?,
    /** A compression preset id, or null for none. */
    val compressionPresetId: String?,
    /** True when the profile's PDF is protected with a password, which the vault holds. */
    val hasPassword: Boolean,
    /** What to do when the name is taken at the destination, as the name of its conflict policy. */
    val conflict: String,
    /** The order the profiles are listed in; lower first. */
    val order: Int,
    /** When the profile was created, in epoch milliseconds. */
    val createdAt: Long,
)
