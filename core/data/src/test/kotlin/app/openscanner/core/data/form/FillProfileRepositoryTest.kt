// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.form

import app.openscanner.core.security.secrets.SecretStore
import com.google.common.truth.Truth.assertThat
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FillProfileRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var aead: Aead
    private lateinit var secrets: SecretStore
    private lateinit var repository: FillProfileRepository

    @Before
    fun setUp() {
        file = File(folder.root, "secrets.json")
        aead = freshAead()
        secrets = SecretStore(aead, file)
        repository = FillProfileRepository(secrets)
    }

    /** A Tink AES-256-GCM key of its own, as the app's secret store has, minus the Keystore wrapping that needs a device. */
    private fun freshAead(): Aead {
        AeadConfig.register()
        return KeysetHandle.generateNew(AeadKeyTemplates.AES256_GCM).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    @Test
    fun `no profile is kept until one is saved`() = runTest {
        assertThat(repository.profile()).isEmpty()
    }

    @Test
    fun `a saved profile reads back with its values trimmed`() = runTest {
        repository.saveProfile(mapOf("FULL_NAME" to "  Jane Doe  ", "EMAIL" to "jane@example.com"))
        assertThat(repository.profile()).containsExactly("FULL_NAME", "Jane Doe", "EMAIL", "jane@example.com")
    }

    @Test
    fun `blank values and blank names are not stored`() = runTest {
        repository.saveProfile(mapOf("FULL_NAME" to "   ", "PHONE" to "", " " to "x", "EMAIL" to "a@b.c"))
        assertThat(repository.profile()).containsExactly("EMAIL", "a@b.c")
    }

    @Test
    fun `saving an empty profile removes the profile`() = runTest {
        repository.saveProfile(mapOf("EMAIL" to "a@b.c"))
        repository.saveProfile(mapOf("EMAIL" to " "))
        assertThat(repository.profile()).isEmpty()
        assertThat(secrets.contains("fill.profile")).isFalse()
    }

    @Test
    fun `clearing the profile forgets every value`() = runTest {
        repository.saveProfile(mapOf("FULL_NAME" to "Jane Doe"))
        repository.clearProfile()
        assertThat(repository.profile()).isEmpty()
    }

    @Test
    fun `the profile is sealed, so its values are not in the file in plain text`() = runTest {
        repository.saveProfile(mapOf("PASSPORT_NUMBER" to "X1234567"))
        val onDisk = file.readText()
        assertThat(onDisk).doesNotContain("X1234567")
        assertThat(onDisk).doesNotContain("PASSPORT_NUMBER")
    }

    @Test
    fun `a profile written by one store reads back from a new store on the same file`() = runTest {
        repository.saveProfile(mapOf("ADDRESS" to "1 Quay Street"))
        val reopened = FillProfileRepository(SecretStore(aead, file))
        assertThat(reopened.profile()).containsExactly("ADDRESS", "1 Quay Street")
    }

    @Test
    fun `recent entries for a field are kept in the order they were saved`() = runTest {
        repository.saveRecentEntries("Text1", listOf("second", "first"))
        assertThat(repository.recentEntries("Text1")).containsExactly("second", "first").inOrder()
        assertThat(repository.recentEntries("Text2")).isEmpty()
    }

    @Test
    fun `saving recent entries for one field leaves the others alone`() = runTest {
        repository.saveRecentEntries("Text1", listOf("a"))
        repository.saveRecentEntries("Text2", listOf("b"))
        repository.saveRecentEntries("Text1", listOf("c"))
        assertThat(repository.recentEntries("Text1")).containsExactly("c")
        assertThat(repository.recentEntries("Text2")).containsExactly("b")
    }

    @Test
    fun `recent entries are capped per field and blank ones are dropped`() = runTest {
        val many = (1..(FillProfileRepository.MAX_ENTRIES_PER_FIELD + 4)).map { "v$it" } + listOf("  ")
        repository.saveRecentEntries("Text1", many)
        val kept = repository.recentEntries("Text1")
        assertThat(kept).hasSize(FillProfileRepository.MAX_ENTRIES_PER_FIELD)
        assertThat(kept.first()).isEqualTo("v1")
    }

    @Test
    fun `clearing a field's recent entries with an empty list forgets them`() = runTest {
        repository.saveRecentEntries("Text1", listOf("a"))
        repository.saveRecentEntries("Text1", emptyList())
        assertThat(repository.recentEntries("Text1")).isEmpty()
    }

    @Test
    fun `a sealed value moved under another name does not open and is removed`() = runTest {
        repository.saveProfile(mapOf("EMAIL" to "a@b.c"))
        // The entry's name is the authenticated data, so the same ciphertext under the recent-entries name must not authenticate.
        file.writeText(file.readText().replace("fill.profile", "fill.recent"))
        assertThat(repository.recentEntries("anything")).isEmpty()
        assertThat(secrets.contains("fill.recent")).isFalse()
    }
}
