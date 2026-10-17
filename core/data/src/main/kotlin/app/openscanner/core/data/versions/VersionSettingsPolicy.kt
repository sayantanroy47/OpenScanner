// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.versions

import app.openscanner.core.datastore.versions.VersionSettings

/**
 * The retention policy the person's Settings choice means (FR-LIB-012, phase 5.5).
 *
 * The count is clamped into the range [RetentionPolicy] accepts, so a stored value from a newer build cannot make a policy that
 * throws: a count below one keeps the newest version, and a count above the policy's ceiling keeps that ceiling. The age limit is
 * on only when the person turned the toggle on, and then it is [VersionSettings.AGE_LIMIT_DAYS] days.
 */
fun VersionSettings.toRetentionPolicy(): RetentionPolicy = RetentionPolicy(
    keepLast = keep.coerceIn(1, RetentionPolicy.MAX_KEEP_LAST),
    maxAgeDays = if (removeOlderThanAgeLimit) VersionSettings.AGE_LIMIT_DAYS else null,
)
