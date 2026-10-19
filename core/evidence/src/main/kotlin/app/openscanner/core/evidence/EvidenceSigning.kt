// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Something that signs the evidence manifest (M1 1.23-01, FR-SEC-005): the phone's key in production, a software key in a test.
 *
 * The signature is ECDSA over P-256 with SHA-256, in the standard ASN.1 DER encoding, which is what `openssl dgst -sha256
 * -verify` reads (`docs/evidence-format.md`).
 */
interface EvidenceSigner {
    /** The DER signature of [data]. */
    fun sign(data: ByteArray): ByteArray

    /** The public half of the key, X.509 SubjectPublicKeyInfo, DER. */
    fun publicKeyDer(): ByteArray

    /** The key's attestation chain, leaf first, as PEM text; empty when the key has none. */
    fun attestationChainPem(): String
}

/**
 * The evidence key, kept in the Android Keystore (M1 1.23-01).
 *
 * An ECDSA P-256 key made the first time it is needed and **never able to leave**: the Keystore signs inside secure hardware
 * (the StrongBox chip when the phone has one, the trusted environment otherwise) and will not hand the private key over, which is
 * the whole point - a signature from this key means the app on this phone signed it, and a copy of the app's files cannot
 * re-sign anything. The key is made with an **attestation challenge**, so the phone's hardware vouches for it in a chain of
 * certificates that is kept ([attestationChainPem]) and exported with the evidence for anyone who wants to check the key's
 * provenance.
 *
 * The key signs without asking the person, on purpose: a scan made in the field has to be signed at the moment of capture. What
 * needs a person present is the counter-signature, which is not made by this class.
 */
class AndroidEvidenceSigner(private val alias: String = DEFAULT_ALIAS) : EvidenceSigner {
    private val store: KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    /** Makes the key if there is none yet. True when it made one just now. */
    @Synchronized
    fun ensureKey(): Boolean {
        if (store.containsAlias(alias)) return false
        val strongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        try {
            generate(strongBox)
        } catch (failure: java.security.ProviderException) {
            // A phone with no StrongBox chip (StrongBoxUnavailableException is a ProviderException), or one that reports it and
            // then cannot make a key in it: the trusted environment is the next best place, and it is still hardware.
            if (strongBox) generate(false) else throw failure
        }
        return true
    }

    private fun generate(strongBox: Boolean) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(ByteArray(CHALLENGE).also { SecureRandom().nextBytes(it) })
            .apply { if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsStrongBoxBacked(true) }
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
            .apply { initialize(spec) }
            .generateKeyPair()
    }

    override fun sign(data: ByteArray): ByteArray {
        ensureKey()
        val key = store.getKey(alias, null) as PrivateKey
        return Signature.getInstance(ALGORITHM).run {
            initSign(key)
            update(data)
            sign()
        }
    }

    override fun publicKeyDer(): ByteArray {
        ensureKey()
        return store.getCertificate(alias).publicKey.encoded
    }

    override fun attestationChainPem(): String {
        ensureKey()
        val chain: Array<Certificate> = store.getCertificateChain(alias) ?: return ""
        return chain.joinToString("") { certificate ->
            "-----BEGIN CERTIFICATE-----\n" +
                Base64.getMimeEncoder(PEM_LINE, "\n".toByteArray()).encodeToString(certificate.encoded) +
                "\n-----END CERTIFICATE-----\n"
        }
    }

    /** True when the private key cannot be read out of the Keystore: its encoded form is null. */
    fun isNonExportable(): Boolean {
        ensureKey()
        return (store.getKey(alias, null) as PrivateKey).encoded == null
    }

    /** True when the key lives in secure hardware (the trusted environment or StrongBox), not in software. */
    fun isHardwareBacked(): Boolean {
        ensureKey()
        val key = store.getKey(alias, null) as PrivateKey
        val info = KeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            info.securityLevel != KeyProperties.SECURITY_LEVEL_SOFTWARE
        } else {
            @Suppress("DEPRECATION")
            info.isInsideSecureHardware
        }
    }

    /** Removes the key; the next signature makes a new one. For a test, and for a person who wants a fresh identity. */
    @Synchronized
    fun reset() {
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    companion object {
        const val DEFAULT_ALIAS = "openscanner.evidence.v1"
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALGORITHM = "SHA256withECDSA"
        private const val CHALLENGE = 32
        private const val PEM_LINE = 64
    }
}
