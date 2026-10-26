// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.evidence

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.domain.evidence.EvidenceStamp
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.camera.contract.EvidenceCapture
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Where the phone is, for Evidence mode, and nowhere else (M1 1.23-02, FR-SEC-005, FR-SEC-007).
 *
 * The location is read here and only here: when Evidence mode takes its first page of a document, and only when the person has
 * allowed it. A fix the system already has and that is under two minutes old is used; otherwise one is asked for and waited for
 * a few seconds. Nothing is read in the background and no location is kept anywhere but in the document's evidence note, which
 * the seal reads into the signed record. A phone that cannot say where it is - no permission, no fix, a switched-off setting -
 * notes that, and the record says so.
 */
class AndroidEvidenceCapture(
    private val context: Context,
    private val evidence: EvidenceService,
    private val dispatchers: AppDispatchers,
    private val now: () -> Instant = { Instant.now() },
) : EvidenceCapture {
    /** The place noted for each document of this run, so the first page's fix is the one that is kept. */
    private val noted = ConcurrentHashMap<String, Place>()

    private class Place(val location: EvidenceManifest.LocationInfo?)

    override fun canLocate(): Boolean = granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
        granted(Manifest.permission.ACCESS_COARSE_LOCATION)

    override suspend fun begin(documentId: DocumentId, stamp: Boolean): String? {
        val place = noted[documentId.value] ?: Place(locate()).also { found ->
            // A note that did not reach the disk would sign a record without its place, so the capture fails instead. The place
            // is kept only once it is written, so the next page asks again rather than taking a note that is not there.
            if (!evidence.note(documentId, found.location, stamp).isSuccess) {
                throw IOException("The evidence note for ${documentId.value} could not be written")
            }
            noted[documentId.value] = found
        }
        return if (stamp) EvidenceStamp.text(now(), place.location) else null
    }

    override fun end(documentId: DocumentId) {
        noted.remove(documentId.value)
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private suspend fun locate(): EvidenceManifest.LocationInfo? = withContext(dispatchers.io) {
        if (!canLocate()) return@withContext null
        val manager = context.getSystemService(LocationManager::class.java) ?: return@withContext null
        val providers = runCatching { manager.getProviders(true) }.getOrDefault(emptyList())
        val known = providers
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { now().toEpochMilli() - it.time <= FRESH_MILLIS }
            .minByOrNull { it.accuracy }
        // Every provider is asked at once under one wait, so the longest a first page can be held is WAIT_MILLIS, not one wait per
        // provider. The most accurate fix any of them gives is kept. When the wait ends, the fixes already in are kept too: a provider
        // that stays silent must not discard a fix another one gave at once, and what is still pending is abandoned.
        val fix = known ?: coroutineScope {
            val asked = providers.map { provider -> async { current(manager, provider) } }
            withTimeoutOrNull(WAIT_MILLIS) { asked.awaitAll() }
            asked.forEach { it.cancel() }
            asked.filter { it.isCompleted && !it.isCancelled }
                .mapNotNull { it.getCompleted() }
                .minByOrNull { it.accuracy }
        }
        fix?.let {
            EvidenceManifest.LocationInfo(
                latitude = it.latitude,
                longitude = it.longitude,
                accuracyMeters = it.accuracy,
                time = Instant.ofEpochMilli(it.time).truncatedTo(ChronoUnit.SECONDS).toString(),
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun current(manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            val inline = Executor { it.run() }
            runCatching {
                LocationManagerCompat.getCurrentLocation(manager, provider, signal, inline) { location ->
                    if (continuation.isActive) continuation.resume(location)
                }
            }.onFailure { if (continuation.isActive) continuation.resume(null) }
        }

    private companion object {
        const val FRESH_MILLIS = 2 * 60 * 1000L
        const val WAIT_MILLIS = 4_000L
    }
}
