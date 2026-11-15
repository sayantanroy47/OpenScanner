// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.security.SecretVault
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The profile store (M7 phase 7.1, FR-SND-008): the password lives in the vault under the profile's name and nowhere else, and a profile
 * is usable only where its destination is offered and allowed.
 */
class ProfileStoreTest {
    private val vault = MemorySecretVault()
    private val store = profileStore(vault = vault)

    private fun profile(name: String = "Accounts", destination: String = DestinationIds.FOLDER) = DestinationProfile(
        id = 0,
        name = name,
        destinationId = destination,
        subfolder = null,
        format = "pdf",
        namingTemplate = null,
        compressionPresetId = null,
        hasPassword = false,
        conflict = ConflictPolicy.KEEP_BOTH.name,
        order = 0,
        createdAt = 0,
    )

    @Test
    fun `a password is written to the vault under the profile's name, and the profile only says it is there`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))

        assertTrue(saved.hasPassword)
        assertEquals("s3cret", vault.values["profile.${saved.id}.password"])
        assertEquals("s3cret", store.password(saved)!!)
    }

    @Test
    fun `saving without a password change leaves the saved password alone`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))
        store.save(saved.copy(name = "Renamed"), PasswordChange.Keep)

        assertEquals("s3cret", vault.values["profile.${saved.id}.password"])
        assertEquals("Renamed", store.get(saved.id)!!.name)
    }

    @Test
    fun `clearing the password removes the secret and the flag`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))
        val cleared = store.save(saved, PasswordChange.Clear)

        assertFalse(cleared.hasPassword)
        assertNull(vault.values["profile.${saved.id}.password"])
        assertNull(store.password(cleared))
    }

    @Test
    fun `a new profile whose password the vault refuses is not left in the list, so a retry does not add a second one`() = runBlocking {
        val refusing = object : SecretVault {
            override fun read(name: String): String? = null

            override fun write(name: String, value: String) {
                throw java.io.IOException("the vault is full")
            }

            override fun delete(name: String) = Unit
        }
        val dao = FakeDestinationProfileDao()
        val store = ProfileStore(DestinationProfileRepository(dao, TestDispatchers(eager = true)), refusing)

        val failed = runCatching { store.save(profile(), PasswordChange.Set("s3cret")) }

        assertTrue(failed.isFailure)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `deleting a profile removes its password too`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))

        assertTrue(store.delete(saved.id))

        assertNull(store.get(saved.id))
        assertNull(vault.values["profile.${saved.id}.password"])
    }

    @Test
    fun `a profile whose password the vault has lost sends with none and says so through the flag`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))
        vault.values.clear()
        assertNull(store.password(saved))
    }

    @Test
    fun `a profile with the flag but no secret, as a restore leaves it, is reported as having lost its password`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))
        assertFalse(store.passwordLost(saved))

        vault.values.clear()

        assertTrue(store.passwordLost(saved))
        // A profile that never had one has nothing to lose.
        assertFalse(store.passwordLost(store.save(profile("Plain"), PasswordChange.Keep)))
    }

    @Test
    fun `a profile is usable only on a destination the policy allows`() = runBlocking {
        val onFolder = store.save(profile("Folder", DestinationIds.FOLDER), PasswordChange.Keep)
        val onDrive = store.save(profile("Drive", DestinationIds.DRIVE), PasswordChange.Keep)
        val folder = ScriptedDestination(id = DestinationIds.FOLDER)
        val drive = ScriptedDestination(id = DestinationIds.DRIVE)

        val usable = listOf(onFolder, onDrive).usableWith(setOf(folder, drive), DestinationPolicy { it != DestinationIds.DRIVE })

        assertEquals(listOf(onFolder.id), usable.map { it.id })
    }

    @Test
    fun `a profile's destination resolves to the destination it sends to, and a plain destination to itself`() = runBlocking {
        val onDrive = store.save(profile("Drive", DestinationIds.DRIVE), PasswordChange.Keep)

        assertEquals(DestinationIds.DRIVE, store.destinationOf(DestinationIds.profile(onDrive.id)))
        assertEquals(DestinationIds.FOLDER, store.destinationOf(DestinationIds.FOLDER))
        assertEquals("profile:99", store.destinationOf("profile:99"))
    }

    // --- Trash (Milestone R, Y1 + Y2) ------------------------------------------------------

    private val trash = app.openscanner.core.testing.emptyTrash(handlers = setOf(ProfileTrashHandler(store)))

    @Test
    fun `a deleted profile goes to Trash, keeps its password there, and is put back under its own id`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))

        val item = store.deleteToTrash(saved.id, trash)!!

        assertNull(store.get(saved.id))
        assertEquals("Accounts", item.title)
        assertEquals("the password waits with the profile", "s3cret", vault.values["profile.${saved.id}.password"])
        assertTrue(trash.putBack(item.id))
        val back = store.get(saved.id)!!
        assertEquals("Accounts", back.name)
        assertEquals("s3cret", store.password(back))
    }

    @Test
    fun `delete forever removes the password of a profile in Trash`() = runBlocking {
        val saved = store.save(profile(), PasswordChange.Set("s3cret"))
        val item = store.deleteToTrash(saved.id, trash)!!

        assertTrue(trash.deleteForever(item.id))

        assertNull(vault.values["profile.${saved.id}.password"])
        assertFalse(trash.putBack(item.id))
    }
}
