// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.send

import app.openscanner.core.database.DestinationProfileDao
import app.openscanner.core.database.DestinationProfileEntity
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** An in-memory [DestinationProfileDao] with the table's rules: an id is given once, and a new row gets the next id. */
private class FakeDestinationProfileDao : DestinationProfileDao {
    private val rows = linkedMapOf<Long, DestinationProfileEntity>()
    private var nextId = 1L

    private val live = MutableStateFlow<List<DestinationProfileEntity>>(emptyList())

    private fun sorted() = rows.values.sortedWith(compareBy({ it.position }, { it.id }))

    override suspend fun all(): List<DestinationProfileEntity> = sorted()

    override fun observeAll(): Flow<List<DestinationProfileEntity>> = live

    override suspend fun byId(id: Long): DestinationProfileEntity? = rows[id]

    override suspend fun maxPosition(): Int = rows.values.maxOfOrNull { it.position } ?: -1

    override suspend fun upsert(profile: DestinationProfileEntity): Long {
        val id = if (profile.id == 0L) nextId++ else profile.id
        rows[id] = profile.copy(id = id)
        live.value = sorted()
        return id
    }

    override suspend fun delete(id: Long): Int {
        val removed = rows.remove(id) != null
        live.value = sorted()
        return if (removed) 1 else 0
    }
}

class DestinationProfileRepositoryTest {
    private lateinit var dao: FakeDestinationProfileDao
    private lateinit var repository: DestinationProfileRepository
    private var now = 100L

    @Before
    fun setUp() {
        dao = FakeDestinationProfileDao()
        repository = DestinationProfileRepository(dao, TestDispatchers(eager = true), clock = { now })
    }

    private fun draft(name: String = "Accounts", destination: String = "folder") = DestinationProfile(
        id = 0,
        name = name,
        destinationId = destination,
        subfolder = "Invoices",
        format = "pdf",
        namingTemplate = null,
        compressionPresetId = null,
        hasPassword = false,
        conflict = "KEEP_BOTH",
        order = 0,
        createdAt = 0,
    )

    @Test
    fun `a new profile gets an id, the next position and the current time`() = runBlocking {
        now = 42L
        val first = repository.save(draft("Accounts"))
        val second = repository.save(draft("Receipts", destination = "drive"))

        assertTrue(first.id > 0)
        assertEquals(0, first.order)
        assertEquals(first.id + 1, second.id)
        assertEquals(1, second.order)
        assertEquals(42L, first.createdAt)
    }

    @Test
    fun `editing a profile keeps its position and its creation time`() = runBlocking {
        now = 1L
        val saved = repository.save(draft("Accounts"))
        now = 99L
        repository.save(draft("Receipts", destination = "drive"))

        val edited = repository.save(saved.copy(name = "Accounts 2026", conflict = "REPLACE"))

        assertEquals(saved.id, edited.id)
        assertEquals(0, edited.order)
        assertEquals(1L, edited.createdAt)
        assertEquals("REPLACE", edited.conflict)
        assertEquals(2, repository.all().size)
    }

    @Test
    fun `an undo restore puts a deleted profile back at its position with its creation time`() = runBlocking {
        now = 1L
        repository.save(draft("A"))
        now = 2L
        val b = repository.save(draft("B"))
        now = 3L
        repository.save(draft("C"))
        assertTrue(repository.delete(b.id))

        now = 50L
        val back = repository.restore(b)

        assertEquals(b.id, back.id)
        assertEquals(1, back.order)
        assertEquals(2L, back.createdAt)
        assertEquals(listOf("A", "B", "C"), repository.all().map { it.name })
    }

    @Test
    fun `names and folders are trimmed, and a blank folder is stored as none`() = runBlocking {
        val saved = repository.save(draft("  Accounts  ").copy(subfolder = "   ", namingTemplate = "  {title}  "))
        assertEquals("Accounts", saved.name)
        assertNull(saved.subfolder)
        assertEquals("{title}", saved.namingTemplate)
    }

    @Test
    fun `the list is in the order the profiles were made, and a deleted one is gone`() = runBlocking {
        val a = repository.save(draft("A"))
        val b = repository.save(draft("B"))
        assertEquals(listOf("A", "B"), repository.all().map { it.name })

        assertTrue(repository.delete(a.id))
        assertFalse(repository.delete(a.id))
        assertEquals(listOf(b.id), repository.all().map { it.id })
        assertNull(repository.get(a.id))
    }

    @Test
    fun `the password is a flag only, and the row keeps the choices as they were given`() = runBlocking {
        val saved = repository.save(draft().copy(hasPassword = true, compressionPresetId = "email_5mb"))
        val reloaded = repository.get(saved.id)!!
        assertTrue(reloaded.hasPassword)
        assertEquals("email_5mb", reloaded.compressionPresetId)
        assertEquals("folder", reloaded.destinationId)
        assertEquals("pdf", reloaded.format)
    }
}
