// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.model.DocumentId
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

class PdfPasswordRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var secrets: SecretStore
    private lateinit var repository: PdfPasswordRepository

    @Before
    fun setUp() {
        file = File(folder.root, "secrets.json")
        secrets = SecretStore(freshAead(), file)
        repository = PdfPasswordRepository(secrets)
    }

    /** A Tink AES-256-GCM key of its own, as the app's secret store has, minus the Keystore wrapping that needs a device. */
    private fun freshAead(): Aead {
        AeadConfig.register()
        return KeysetHandle.generateNew(AeadKeyTemplates.AES256_GCM).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private val key = PdfPasswordRepository.documentKey(DocumentId("doc-1"))

    @Test
    fun nothing_is_remembered_until_a_password_is_remembered() = runTest {
        assertThat(repository.remembered(key)).isNull()
    }

    @Test
    fun a_remembered_password_is_read_back_for_its_own_key_only() = runTest {
        repository.remember(key, "letmein")

        assertThat(repository.remembered(key)).isEqualTo("letmein")
        assertThat(repository.remembered(PdfPasswordRepository.documentKey(DocumentId("doc-2")))).isNull()
    }

    @Test
    fun the_password_is_not_written_in_the_clear() = runTest {
        repository.remember(key, "letmein")

        assertThat(file.readText()).doesNotContain("letmein")
    }

    @Test
    fun a_remembered_password_survives_a_new_store_on_the_same_file() = runTest {
        val aead = freshAead()
        PdfPasswordRepository(SecretStore(aead, file)).remember(key, "letmein")

        assertThat(PdfPasswordRepository(SecretStore(aead, file)).remembered(key)).isEqualTo("letmein")
    }

    @Test
    fun remembering_again_replaces_the_password() = runTest {
        repository.remember(key, "first")
        repository.remember(key, "second")

        assertThat(repository.remembered(key)).isEqualTo("second")
    }

    @Test
    fun forgetting_leaves_nothing_remembered() = runTest {
        repository.remember(key, "letmein")
        repository.forget(key)

        assertThat(repository.remembered(key)).isNull()
    }

    @Test
    fun an_empty_password_is_not_remembered() = runTest {
        repository.remember(key, "")
        assertThat(repository.remembered(key)).isNull()
    }

    @Test
    fun a_secret_moved_to_another_key_is_treated_as_never_remembered_and_removed() = runTest {
        repository.remember(key, "letmein")
        val other = PdfPasswordRepository.externalKey("content://mail/1")
        // Copy the sealed value under another name by reading the file and renaming the entry: the tamper check must refuse it.
        val moved = file.readText().replace("pdf-password:$key", "pdf-password:$other")
        file.writeText(moved)

        assertThat(repository.remembered(other)).isNull()
        assertThat(secrets.contains("pdf-password:$other")).isFalse()
    }

    @Test
    fun the_keys_of_a_library_document_and_an_outside_file_do_not_collide() {
        assertThat(PdfPasswordRepository.documentKey(DocumentId("x"))).isNotEqualTo(PdfPasswordRepository.externalKey("x"))
    }
}
