// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.model.ProcessingState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

class AutoExportPolicyTest {
    private val t0 = Instant.fromEpochMilliseconds(1_000)
    private val t1 = Instant.fromEpochMilliseconds(2_000)

    private fun snap(at: Instant, state: ProcessingState) = AutoExportPolicy.Snapshot(at, state)

    @Test
    fun `nothing is due before the watcher has its baseline, so the existing library is not exported on start`() {
        assertFalse(AutoExportPolicy.isDue(null, snap(t0, ProcessingState.DONE), baselined = false))
    }

    @Test
    fun `a document that appears after the baseline and is finished is due`() {
        assertTrue(AutoExportPolicy.isDue(null, snap(t0, ProcessingState.DONE), baselined = true))
    }

    @Test
    fun `a document that is still processing is not due`() {
        assertFalse(AutoExportPolicy.isDue(null, snap(t0, ProcessingState.PROCESSING), baselined = true))
        assertFalse(AutoExportPolicy.isDue(null, snap(t0, ProcessingState.QUEUED), baselined = true))
    }

    @Test
    fun `a document that becomes finished without its update time moving is due`() {
        val processing = snap(t0, ProcessingState.PROCESSING)
        assertTrue(AutoExportPolicy.isDue(processing, snap(t0, ProcessingState.DONE), baselined = true))
    }

    @Test
    fun `a finished document that is saved again is due again`() {
        assertTrue(AutoExportPolicy.isDue(snap(t0, ProcessingState.DONE), snap(t1, ProcessingState.DONE), baselined = true))
    }

    @Test
    fun `a finished document that did not change is not sent again on every library refresh`() {
        assertFalse(AutoExportPolicy.isDue(snap(t0, ProcessingState.DONE), snap(t0, ProcessingState.DONE), baselined = true))
    }
}
