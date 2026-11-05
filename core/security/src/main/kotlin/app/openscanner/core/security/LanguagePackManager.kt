// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * What the Languages screen talks to: which packs there are, which are installed, and the three things that change that -
 * install, remove, sideload (FR-OCR-005, ARD 14).
 *
 * It holds the state (what is downloading, what failed) and delegates the work: [PackInstaller] downloads and verifies,
 * [PackSideloader] installs from files the person brought, [PackStore] is the disk. Nothing downloads without going through
 * the ledger, because the installer's only way out is [EgressClient.request].
 *
 * The long download itself runs in WorkManager (`PackDownloadWorker`), which calls [install] and reports through
 * [reportProgress], so a download survives the screen that asked for it. This class is also usable directly, which is how
 * the tests drive it.
 */
class LanguagePackManager(
    private val installer: PackInstaller,
    private val sideloader: PackSideloader,
    private val store: PackStore,
    private val dispatchers: AppDispatchers,
    /** The packs on offer; a test passes a smaller list. */
    private val catalogue: List<LanguagePack> = PackCatalogue.default(),
    /** The pack ids this build's recogniser can run. Empty means all of them. */
    private val supported: Set<String> = emptySet(),
    /** The scope the derived registry lives in; supplied so the manager does not keep the process alive. */
    scope: CoroutineScope,
) {
    private val inProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    private val failed = MutableStateFlow<Set<String>>(emptySet())
    private val installed = MutableStateFlow(store.installedIds(catalogue))

    /** The registry's current view, derived from the three sets so no mutation can forget to refresh it. */
    val registry: StateFlow<LanguagePackRegistry> = combine(installed, inProgress, failed) { ids, progress, failures ->
        LanguagePackRegistry(catalogue, ids, supported, progress, failures)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = LanguagePackRegistry(catalogue, installed.value, supported),
    )

    /** Downloads and installs a pack. */
    suspend fun install(packId: String, onProgress: (Float) -> Unit = {}): PackDownloadResult {
        val pack = catalogue.firstOrNull { it.id == packId }
            ?: return PackDownloadResult.Failed("error_pack_unknown")
        // Every state change is an atomic update: two packs download at once from different threads, and a plain read-then-write
        // of the map could lose the other pack's row.
        inProgress.update { it + (packId to 0f) }
        failed.update { it - packId }
        // Whatever happens, the row leaves the downloading state: a failure that escapes the installer must not leave the pack
        // "downloading" for good, with no way to retry it.
        val result = try {
            installer.install(pack) { fraction ->
                reportProgress(packId, fraction)
                onProgress(fraction)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            PackDownloadResult.Failed("error_download_failed")
        } finally {
            inProgress.update { it - packId }
        }
        when (result) {
            is PackDownloadResult.Installed -> installed.update { it + packId }
            PackDownloadResult.BlockedByConsent -> Unit
            else -> failed.update { it + packId }
        }
        return result
    }

    /** Shows a pack as downloading from the moment it is queued, so the row answers the tap at once. */
    fun markQueued(packId: String) {
        inProgress.update { if (packId in it) it else it + (packId to 0f) }
        failed.update { it - packId }
    }

    /** Takes a pack out of the downloading state, as when the person cancels a queued one. */
    fun markIdle(packId: String) {
        inProgress.update { it - packId }
    }

    /** Records how far a download is, for the row's progress bar. */
    fun reportProgress(packId: String, fraction: Float) {
        inProgress.update { if (packId in it) it + (packId to fraction.coerceIn(0f, 1f)) else it }
    }

    /** Removes a pack and its files. */
    suspend fun remove(packId: String): OsResult<Unit> = withContext(dispatchers.io) {
        if (catalogue.firstOrNull { it.id == packId }?.bundled == true) {
            return@withContext OsResult.failure(OsError.Failed("error_pack_bundled"))
        }
        // A pack being downloaded is not removed under its own download: the download would finish and install it again.
        if (packId in inProgress.value) {
            return@withContext OsResult.failure(OsError.Failed("error_pack_remove_failed"))
        }
        if (store.remove(packId)) {
            installed.update { it - packId }
            failed.update { it - packId }
            OsResult.success(Unit)
        } else {
            OsResult.failure(OsError.Failed("error_pack_remove_failed"))
        }
    }

    /** Installs whatever packs the offered files complete (M1 1.9-06); no network involved. */
    suspend fun sideload(files: List<PackSideloader.Offered>): PackSideloader.Outcome {
        val outcome = sideloader.install(catalogue, files)
        installed.value = store.installedIds(catalogue)
        // A pack that failed to download and was then brought in as files is installed, not still marked failed.
        failed.update { it - outcome.installed.toSet() }
        return outcome
    }

    /** Re-reads the disk, for a pack another process installed (the worker) or one that went missing. */
    fun refresh() {
        installed.value = store.installedIds(catalogue)
    }

    /** The pack that reads [languageTag], for the recogniser's model lookup. */
    fun packFor(languageTag: String): LanguagePack? = registry.value.packFor(languageTag)
}
