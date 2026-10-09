// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.security.KeyStore
import java.security.PrivateKey

/**
 * The evidence key, on a device (M1 1.23-01): the Keystore is the one thing a host test cannot stand in for.
 *
 * What is promised of the key is checked here - that it signs, that what it signs verifies with the public half and with the
 * format's own verifier, and above all that **the private key cannot be read out** - on whatever the device offers (the trusted
 * environment or StrongBox on a phone; the emulator's software keymaster, which is not hardware, on the emulator: see
 * [hardware_backing_is_reported_and_is_not_asserted_here]).
 */
@RunWith(AndroidJUnit4::class)
class EvidenceKeyDeviceTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val signer = AndroidEvidenceSigner(alias = ALIAS)

    private companion object {
        const val ALIAS = "openscanner.evidence.devicetest"
    }

    @Before
    fun fresh() = signer.reset()

    @After
    fun clean() = signer.reset()

    @Test
    fun the_private_key_cannot_be_read_out_of_the_keystore() {
        assertTrue(signer.isNonExportable())

        // Asked for directly, the key is a handle: it has no encoded form and no key material to copy.
        val handle = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null)
        assertNotNull(handle)
        assertNull((handle as PrivateKey).encoded)
    }

    @Test
    fun the_key_is_made_once_and_is_the_same_key_afterwards() {
        val first = signer.publicKeyDer()
        val again = AndroidEvidenceSigner(alias = ALIAS).publicKeyDer()

        assertTrue(first.contentEquals(again))
        assertFalse(signer.ensureKey())
    }

    @Test
    fun what_it_signs_verifies_with_the_public_key_and_not_when_changed() {
        val data = "the manifest".toByteArray()
        val signature = signer.sign(data)

        val key = java.security.KeyFactory.getInstance("EC")
            .generatePublic(java.security.spec.X509EncodedKeySpec(signer.publicKeyDer()))
        val check = java.security.Signature.getInstance("SHA256withECDSA")
        check.initVerify(key)
        check.update(data)
        assertTrue(check.verify(signature))

        check.initVerify(key)
        check.update("the manifest, changed".toByteArray())
        assertFalse(check.verify(signature))
    }

    @Test
    fun a_record_sealed_with_the_phones_key_holds_and_a_changed_page_does_not() {
        val original = temp.newFile("page.jpg").apply { writeBytes(ByteArray(3000) { (it * 11).toByte() }) }
        val manifest = EvidenceManifests.build(
            documentId = "doc-1",
            createdAt = "2026-10-09T09:41:07Z",
            app = EvidenceManifest.AppInfo("OpenScanner", "1.0.0", 10000),
            device = EvidenceManifest.DeviceInfo("Acme", "Phone-1", 36),
            location = null,
            stamp = false,
            pages = listOf(
                EvidencePageInput(0, original, EvidenceManifests.sha256Hex("r".toByteArray()), "2026-10-09T09:41:07Z"),
            ),
        )
        val bundle = EvidenceSealer.seal(manifest, signer)
        val page = EvidenceManifest.pageFile(0)

        val verdict = EvidenceVerifier.verify(bundle, mapOf(page to PageDigest.of(original)))
        assertTrue(verdict.problems.toString(), verdict.valid)

        val changed = ByteArray(3000) { (it * 11).toByte() }.also { it[5] = 0 }
        val broken = EvidenceVerifier.verify(bundle, mapOf(page to PageDigest.of(changed)))
        assertEquals(listOf<EvidenceProblem>(EvidenceProblem.PageChanged(page)), broken.problems)
    }

    @Test
    fun the_key_comes_with_an_attestation_chain_to_keep_with_the_record() {
        val pem = signer.attestationChainPem()

        assertTrue(pem.contains("BEGIN CERTIFICATE"))
        assertTrue(pem.trim().endsWith("END CERTIFICATE-----"))
    }

    @Test
    fun hardware_backing_is_reported_and_is_not_asserted_here() {
        // A phone answers true (trusted environment or StrongBox). The emulator's keymaster is software and answers false, which
        // is the truth about it; the record's attestation chain is how anyone else tells the two apart.
        println("EVIDENCE hardwareBacked=${signer.isHardwareBacked()}")
    }
}
