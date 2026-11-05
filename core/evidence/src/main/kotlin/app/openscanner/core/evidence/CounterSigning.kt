// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The counter-signature's key (M1 1.23-04, FR-SEC-005): a second signature over the same manifest, by a key that signs only
 * for a few seconds after the person has unlocked the phone with its screen lock or a strong biometric.
 *
 * The evidence key signs at capture without asking anyone; this one says "and the person who unlocked the phone approved
 * this record". Like the evidence key it is ECDSA P-256 in the Android Keystore and cannot leave it.
 */
interface CounterSigner {
    /** Why a counter-signature cannot be made right now, or null when it can. */
    fun unavailable(): Unavailable?

    /** The DER signature of [data]; throws [NeedsUnlock] when the person has not unlocked the phone in the last few seconds. */
    fun sign(data: ByteArray): ByteArray

    /** The public half, X.509 SubjectPublicKeyInfo, DER. */
    fun publicKeyDer(): ByteArray

    enum class Unavailable {
        /** The phone has no screen lock, so there is nothing for the key to wait for and none can be made. */
        NO_SCREEN_LOCK,
    }

    /** The key is there and refused to sign: the person must unlock (confirm their screen lock) first. */
    class NeedsUnlock(cause: Throwable? = null) : Exception(cause)
}

class AndroidCounterSigner(
    private val context: Context,
    private val alias: String = DEFAULT_ALIAS,
) : CounterSigner {
    private val store: KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun unavailable(): CounterSigner.Unavailable? {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return if (keyguard?.isDeviceSecure == true) null else CounterSigner.Unavailable.NO_SCREEN_LOCK
    }

    @Synchronized
    private fun ensureKey() {
        if (store.containsAlias(alias)) return
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            // A new fingerprint enrolled does not void the key: the screen lock is what it trusts.
            .setInvalidatedByBiometricEnrollment(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(
                AUTH_SECONDS,
                KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG,
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(AUTH_SECONDS)
        }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
            .apply { initialize(builder.build()) }
            .generateKeyPair()
    }

    override fun sign(data: ByteArray): ByteArray {
        ensureKey()
        val key = store.getKey(alias, null) as PrivateKey
        return try {
            Signature.getInstance(ALGORITHM).run {
                initSign(key)
                update(data)
                sign()
            }
        } catch (failure: UserNotAuthenticatedException) {
            throw CounterSigner.NeedsUnlock(failure)
        } catch (failure: KeyPermanentlyInvalidatedException) {
            // Removing the screen lock voids a key that needs it, for good, and the key then fails every signature. It is removed
            // here, so the next attempt makes one the lock can unlock; the person is asked to confirm the lock first.
            discardInvalidKey()
            throw CounterSigner.NeedsUnlock(failure)
        }
    }

    @Synchronized
    private fun discardInvalidKey() {
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    override fun publicKeyDer(): ByteArray {
        ensureKey()
        return store.getCertificate(alias).publicKey.encoded
    }

    companion object {
        const val DEFAULT_ALIAS = "openscanner.countersign.v1"
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALGORITHM = "SHA256withECDSA"

        /** How long after an unlock the key signs: long enough to come back from the lock screen, short enough to mean "now". */
        const val AUTH_SECONDS = 30
    }
}
