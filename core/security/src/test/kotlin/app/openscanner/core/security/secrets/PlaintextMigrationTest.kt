// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlaintextMigrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): SecretStore = SecretStore(TestAead.create(), File(folder.root, "secrets.json"))

    /** A plain-text source held in memory, which records every call so a test can see what the migration touched. */
    private class FakeSource(
        private val values: MutableMap<String, ByteArray>,
        private val failOnClear: Boolean = false,
    ) : LegacySecretSource {
        var reads = 0
        var clears = 0

        override fun read(): Map<String, ByteArray> {
            reads++
            return values.toMap()
        }

        override fun clear() {
            clears++
            if (failOnClear) throw IllegalStateException("disk full")
            values.clear()
        }
    }

    @Test
    fun `plain-text values move into the sealed store and the plain copies are removed`() = runBlocking {
        val secrets = store()
        val source = FakeSource(mutableMapOf("legacy.token" to "tok_old_1".encodeToByteArray()))
        val moved = PlaintextMigration(secrets, listOf(source)).runOnce()
        assertEquals(1, moved)
        assertArrayEquals("tok_old_1".encodeToByteArray(), secrets.get("legacy.token"))
        assertEquals(1, source.clears)
        assertTrue(source.read().isEmpty())
    }

    @Test
    fun `the migration runs once, and a second start does not read the plain store again`() = runBlocking {
        val secrets = store()
        val source = FakeSource(mutableMapOf("legacy.token" to "x".encodeToByteArray()))
        PlaintextMigration(secrets, listOf(source)).runOnce()
        val readsAfterFirst = source.reads
        assertEquals(0, PlaintextMigration(secrets, listOf(source)).runOnce())
        assertEquals(readsAfterFirst, source.reads)
        assertTrue(secrets.contains(PlaintextMigration.MARKER))
    }

    @Test
    fun `a value already in the sealed store is not overwritten by an older plain one`() = runBlocking {
        val secrets = store()
        secrets.put("legacy.token", "newer".encodeToByteArray())
        val source = FakeSource(mutableMapOf("legacy.token" to "older".encodeToByteArray()))
        val moved = PlaintextMigration(secrets, listOf(source)).runOnce()
        assertEquals(0, moved)
        assertArrayEquals("newer".encodeToByteArray(), secrets.get("legacy.token"))
        assertEquals(1, source.clears)
    }

    @Test
    fun `with nothing to move, the run only records that it happened`() = runBlocking {
        val secrets = store()
        assertEquals(0, PlaintextMigration(secrets, emptyList()).runOnce())
        assertTrue(secrets.contains(PlaintextMigration.MARKER))
        assertEquals(setOf(PlaintextMigration.MARKER), secrets.names())
    }

    @Test
    fun `a source with nothing in it is not cleared`() = runBlocking {
        val source = FakeSource(mutableMapOf())
        PlaintextMigration(store(), listOf(source)).runOnce()
        assertEquals(0, source.clears)
    }

    @Test
    fun `an interrupted run leaves the marker unset, so the next start finishes the job`() = runBlocking {
        val secrets = store()
        val source = FakeSource(mutableMapOf("legacy.token" to "x".encodeToByteArray()), failOnClear = true)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { PlaintextMigration(secrets, listOf(source)).runOnce() }
        }
        // The value was sealed before the plain copy was asked to go, so it is in both places, never in neither.
        assertTrue(secrets.contains("legacy.token"))
        assertFalse(secrets.contains(PlaintextMigration.MARKER))

        val retry = FakeSource(mutableMapOf("legacy.token" to "x".encodeToByteArray()))
        PlaintextMigration(secrets, listOf(retry)).runOnce()
        assertEquals(1, retry.clears)
        assertTrue(secrets.contains(PlaintextMigration.MARKER))
    }

    @Test
    fun `several sources are all migrated in one run`() = runBlocking {
        val secrets = store()
        val a = FakeSource(mutableMapOf("a" to "1".encodeToByteArray()))
        val b = FakeSource(mutableMapOf("b" to "2".encodeToByteArray(), "c" to "3".encodeToByteArray()))
        assertEquals(3, PlaintextMigration(secrets, listOf(a, b)).runOnce())
        assertEquals(setOf("a", "b", "c", PlaintextMigration.MARKER), secrets.names())
    }

    @Test
    fun `the app's own list of legacy sources is empty, because the audit found no plain-text secret`() {
        assertTrue(LegacySecretSources.all.isEmpty())
    }

    @Test
    fun `a value that is not there reads as null, not as an empty secret`() = runBlocking {
        assertNull(store().get("legacy.token"))
    }
}
