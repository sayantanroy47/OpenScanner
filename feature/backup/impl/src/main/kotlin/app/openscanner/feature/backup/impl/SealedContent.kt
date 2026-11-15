// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import app.openscanner.core.security.secrets.KeystoreSecretAead
import app.openscanner.core.security.secrets.SealedText
import app.openscanner.core.security.secrets.SecretStore
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * What a backup needs from this phone's Keystore (R12b-010): the barcode history's text and the signature pictures are sealed under
 * a key no other phone has, so a backup opens them and carries them inside its own encrypted archive, and a restore seals them
 * again under the new phone's key. An interface, so the archive and the swap are tested without a Keystore.
 */
interface SealedContent {
    /** The text of the barcode row [id] stored as [stored], opened; text that was never sealed as it is; null when it does not open. */
    fun openBarcode(stored: String, id: String): String?

    /** The picture of the signature entry [assetId], or null when it is missing or does not open. */
    suspend fun signaturePicture(assetId: String): ByteArray?

    /** True when [stored] is already sealed for the row [id] on this phone. */
    fun isBarcodeSealed(stored: String, id: String): Boolean

    /** [plain] sealed for the barcode row [id] under this phone's key. */
    fun sealBarcode(plain: String, id: String): String

    /** Seals [png] as the picture of the signature entry [assetId] in this phone's secret store. Blocks; throws when it cannot. */
    fun putSignature(assetId: String, png: ByteArray)
}

/**
 * [SealedContent] on this phone's Keystore-wrapped key and secret store: the same key file and store file the app uses.
 *
 * The key is opened only when a sealed value is touched, never just by building this. A backup touches it only when the library has
 * a sealed barcode row or a signature, which means the key already exists; the restore's sealing runs at start-up before anything
 * else opens it. So this never races the app's own first creation of the key.
 */
class KeystoreSealedContent(private val context: Context) : SealedContent {
    private val aead by lazy { KeystoreSecretAead.create(context) }
    private val sealer by lazy { SealedText(aead) }

    /** The app's one secret store file (`AppContainer.secretStore`). Read here while the app runs; written only at start-up. */
    private val secrets by lazy { SecretStore(aead, File(context.noBackupFilesDir, SECRETS_FILE)) }

    override fun openBarcode(stored: String, id: String): String? {
        if (!stored.startsWith(SealedText.PREFIX)) return stored
        return runCatching { sealer.open(stored, id) }.getOrNull()
    }

    override suspend fun signaturePicture(assetId: String): ByteArray? = secrets.get(pictureName(assetId))

    override fun isBarcodeSealed(stored: String, id: String): Boolean = sealer.isSealed(stored, id)

    override fun sealBarcode(plain: String, id: String): String = sealer.seal(plain, id)

    override fun putSignature(assetId: String, png: ByteArray) {
        runBlocking { secrets.put(pictureName(assetId), png) }
    }

    companion object {
        /** `AppContainer`'s secret store file in `noBackupFilesDir`. */
        const val SECRETS_FILE = "secrets.json"

        /** `SignatureRepository.pictureName`: the name a signature entry's picture is sealed under. */
        fun pictureName(assetId: String): String = "signature.asset.$assetId"
    }
}
