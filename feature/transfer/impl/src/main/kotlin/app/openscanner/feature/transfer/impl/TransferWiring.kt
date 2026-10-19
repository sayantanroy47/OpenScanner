// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import android.content.Context
import android.text.format.Formatter
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.lan.LanAddress
import app.openscanner.core.security.lan.LanEndpoint
import app.openscanner.core.security.lan.LanOffer
import app.openscanner.core.security.lan.LanPageStrings
import app.openscanner.core.security.lan.LanServerEvents
import app.openscanner.core.security.lan.LanTransferServer
import java.io.File

/**
 * Each chosen document as a PDF, made by the export pipeline the share sheet uses (ARD 13.1), moved into the session's folder
 * under the name the person would see in the share sheet. Moving rather than copying means the session's folder is the only
 * copy, so deleting it when the session ends leaves no PDF of the document behind in the cache.
 */
internal class ExportedTransferFiles(
    private val context: Context,
    private val repository: DocumentRepository,
    private val export: ExportDocument,
) : TransferFiles {
    override suspend fun prepare(documents: List<DocumentId>, folder: File): List<LanOffer> {
        val used = mutableSetOf<String>()
        return documents.mapNotNull { id ->
            val document = repository.document(id) ?: return@mapNotNull null
            val artifact = export.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull() ?: return@mapNotNull null
            val source = File(artifact.path)
            if (!source.isFile) return@mapNotNull null
            val name = uniqueName(artifact.displayName.ifBlank { "${document.id.value}.pdf" }, used)
            val target = File(folder, name)
            if (!source.renameTo(target)) {
                source.copyTo(target, overwrite = true)
                source.delete()
            }
            LanOffer(
                title = document.title,
                fileName = name,
                mimeType = artifact.mimeType,
                file = target,
                sizeLabel = Formatter.formatShortFileSize(context, target.length()),
            )
        }
    }

    companion object {
        /** [name], or "name (2).pdf" and so on when two documents share a title, so neither download replaces the other. */
        internal fun uniqueName(name: String, used: MutableSet<String>): String {
            val clean = name.replace('/', '-').replace('\\', '-')
            val base = clean.substringBeforeLast('.', clean)
            val extension = clean.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            var candidate = clean
            var n = 2
            while (!used.add(candidate.lowercase())) {
                candidate = "$base ($n)$extension"
                n++
            }
            return candidate
        }
    }
}

/** The real server, with the page words from this module's strings in the person's language. */
internal class LanTransferServers(
    private val context: Context,
    private val auditLog: EgressAuditLog,
    private val debugLoopback: TransferDebugLoopback,
) : TransferServers {
    override fun start(address: LanAddress, offers: List<LanOffer>, events: LanServerEvents): RunningTransfer {
        val server = LanTransferServer.create(
            address = address,
            offers = offers,
            strings = pageStrings(context),
            auditLog = auditLog,
            events = events,
            adbLoopback = debugLoopback.enabled(),
        )
        val endpoint = server.start()
        return object : RunningTransfer {
            override val endpoint: LanEndpoint = endpoint

            override fun stop() = server.stop()
        }
    }

    private fun pageStrings(context: Context): LanPageStrings {
        val resources = context.resources
        return LanPageStrings(
            language = resources.configuration.locales[0]?.toLanguageTag() ?: "en",
            pageTitle = resources.getString(R.string.os_feature_transfer_impl_page_title),
            loginHeading = resources.getString(R.string.os_feature_transfer_impl_page_login_heading),
            loginHint = resources.getString(R.string.os_feature_transfer_impl_page_login_hint),
            pinLabel = resources.getString(R.string.os_feature_transfer_impl_page_pin_label),
            signIn = resources.getString(R.string.os_feature_transfer_impl_page_sign_in),
            wrongPin = resources.getString(R.string.os_feature_transfer_impl_page_wrong_pin),
            filesHeading = resources.getString(R.string.os_feature_transfer_impl_page_files_heading),
            download = resources.getString(R.string.os_feature_transfer_impl_page_download),
            signOut = resources.getString(R.string.os_feature_transfer_impl_page_sign_out),
            signedOut = resources.getString(R.string.os_feature_transfer_impl_page_signed_out),
            nothingOffered = resources.getString(R.string.os_feature_transfer_impl_page_nothing_offered),
        )
    }
}
