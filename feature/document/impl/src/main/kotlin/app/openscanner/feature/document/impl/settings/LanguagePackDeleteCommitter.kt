// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import app.openscanner.core.data.undo.PendingDeleteCommitter
import app.openscanner.core.data.undo.PendingDeleteKinds
import app.openscanner.core.security.LanguagePackManager
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * Removes a language pack once its undo window has closed (Milestone R D4, Y1's row "Remove a language pack"). Text recognition
 * and Privacy both offer the removal; this one committer does it for both.
 *
 * Idempotent, as a committer must be: a pack already gone, or bundled with the app, is a removal that has nothing left to do,
 * so the result is not treated as a failure.
 */
@ContributesIntoSet(AppScope::class, binding<PendingDeleteCommitter>())
@SingleIn(AppScope::class)
@Inject
class LanguagePackDeleteCommitter(private val packs: LanguagePackManager) : PendingDeleteCommitter {
    override val kind: String = PendingDeleteKinds.LANGUAGE_PACK

    override suspend fun commit(id: String) {
        packs.remove(id)
    }
}
