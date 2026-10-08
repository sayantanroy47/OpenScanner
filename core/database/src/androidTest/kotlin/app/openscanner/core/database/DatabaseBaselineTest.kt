// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

/**
 * The database baseline (M1 plan 1.1-14, decision D6).
 *
 * Two facts, asserted so that a later phase cannot change either without this failing and the policy being
 * reconsidered rather than quietly altered: the version this app ships from, and the exact set of versions
 * it is allowed to drop.
 *
 * **What this test does *not* cover, stated rather than implied:** it does not open a real version 1
 * database and watch it be recreated. Doing that needs a version 1 *file*, and preparing one on a device
 * requires writing `PRAGMA user_version = 1` through `androidx.sqlite`'s suspending connection API — a
 * fixture whose own correctness would need checking before it could prove anything about the fallback. Two
 * attempts at it are recorded here so the next attempt does not repeat them:
 *
 * - `androidx.sqlite`'s `SQLiteConnection` has no `exec`; it prepares statements, and the exact shape of
 *   that is worth reading from the artifact rather than guessing.
 * - **JDBC is not available on Android.** `DriverManager.getConnection("jdbc:sqlite:…")` fails with
 *   `No suitable driver found`, which is obvious in hindsight and was not in advance.
 *
 * The gap is therefore *the fallback firing*, not the configuration it fires from. The configuration is
 * covered below; `docs/database.md` records the gap in section 1.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseBaselineTest {
    @Test
    fun theBaselineIsVersionTwo() {
        // Version 2 is the oldest schema any install can have, so it is the oldest `MigrationTest` ever needs to open.
        // The current version moves forward with every schema change and carries its own migration (3: quality).
        assertEquals(
            true,
            OpenScannerDatabase.VERSION >= 2,
            "The baseline this app ships from is version 2: nothing below it ever shipped (D6)",
        )
    }

    @Test
    fun onlyVersionOneMayBeDropped() {
        assertEquals(
            listOf(1),
            OpenScannerDatabase.FALLBACK_FROM_VERSIONS.toList(),
            "Only version 1 may be dropped. A second entry would let a forgotten migration become silent " +
                "data loss instead of a crash in development, which is why the fallback names its " +
                "versions rather than applying to all of them",
        )
    }
}
