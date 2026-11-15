// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * Every outbound request the app makes (NFR-PRIV-001, ARD 14).
 *
 * "Zero egress by default" is a claim that has to be *checkable*, and a claim you can only check by
 * reading every line of code is not checkable. So every request goes through one function, that
 * function writes a ledger row, and the ledger is visible in Settings. A user who does not believe the
 * claim can read the list; a reviewer can assert on it in a test.
 *
 * **The default is refusal, not silence.** [EgressConsent.None] is the state a fresh install is in, and
 * in that state a request does not happen - it is recorded as [EgressOutcome.Blocked] and returns
 * [EgressResult.Blocked]. An app that quietly skipped the call and returned success would be lying about
 * what it did, and one that threw would turn a privacy setting into a crash.
 *
 * The ledger deliberately records a **hash** of the URL's host rather than the host itself for a
 * blocked request. A blocked request is still a fact worth keeping - "the app tried to reach somewhere"
 * - but keeping the destination of a request the user forbade would be its own small privacy failure.
 * Allowed requests keep their host, because the user consented to that specific destination and needs to
 * recognise it in the list.
 */
class EgressClient(
    private val auditLog: EgressAuditLog,
    private val dispatchers: AppDispatchers,
    /** The region the app is in, which decides whether Google Play services are even reachable. */
    private val consent: () -> EgressConsent = { EgressConsent.None },
) {
    /** Records [entry] in the ledger and in the diagnostics log (M1 1.25-02): the purpose, the outcome and the host, no more. */
    private suspend fun note(entry: EgressEntry) {
        app.openscanner.core.common.OsLog.i(
            "Egress",
            "${entry.purpose} ${entry.outcome} ${entry.destination} sent=${entry.bytesSent} received=${entry.bytesReceived}",
        )
        auditLog.record(entry)
    }

    private val inFlight = MutableStateFlow(0)

    /** How many requests are waiting for consent, so the UI can show a badge. */
    val pendingCount: StateFlow<Int> = inFlight.asStateFlow()

    /**
     * The one function every outbound request goes through.
     *
     * @param purpose what the request is for. It is required rather than optional: a request whose
     *   purpose cannot be named is a request that should not be made, and making the parameter
     *   mandatory means that thought happens at the call site.
     * @param perform the work, given the [EgressMeter] it reports the bytes it moves to. It is not called at all
     *   when consent is absent, which is the strongest form of "the bytes never leave": there is no code path
     *   that could send them. The ledger's byte counts are what the meter says, which is what makes them true
     *   (M1 1.9-01): a request that counted nothing would record a zero that nobody could tell from a real one.
     */
    suspend fun <T> request(
        purpose: EgressPurpose,
        url: String,
        personApproved: Boolean = false,
        perform: suspend (EgressMeter) -> T,
    ): EgressResult<T> = withContext(dispatchers.io) {
        val current = consent()
        val host = hostOf(url)

        val approvedNow = personApproved && purpose.personApproved
        if (!current.allows(purpose) && !approvedNow) {
            note(
                EgressEntry(
                    purpose = purpose,
                    // The destination of a forbidden request is itself information the user did not
                    // consent to share with the log.
                    destination = "blocked:" + host.sha256().take(12),
                    outcome = EgressOutcome.BLOCKED,
                    bytesSent = 0,
                    bytesReceived = 0,
                ),
            )
            return@withContext EgressResult.Blocked(purpose)
        }

        // Updated atomically: requests run on the IO pool, and a plain read-add-write could drop one of two increments at once.
        inFlight.update { it + 1 }
        // The transfer re-reads consent as it moves, so turning downloads off stops one already running, not only the next. A blocking
        // socket read never reaches a suspension point, so the coroutine's cancellation is checked at the same place (R12a-011): a
        // cancelled download stops at its next block instead of running to the end of the file.
        val job = currentCoroutineContext()[Job]
        val meter = EgressMeter { job?.isActive != false && (approvedNow || consent().allows(purpose)) }
        try {
            val value = try {
                perform(meter)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                // A download the user cancelled or the system stopped is not a failure to report, but the bytes it did move
                // left the device and belong in the ledger. The write runs uncancellable: a suspending ledger call made from
                // this cancelled coroutine would throw at once and drop the row.
                withContext(NonCancellable) {
                    noteEachHost(purpose, host, meter, EgressOutcome.FAILED, errorKey = "error_egress_cancelled")
                }
                throw cancelled
            } catch (throwable: Throwable) {
                if (job?.isActive == false) {
                    // Cancelled while a blocking transfer ran: the stop surfaces as an I/O error from the meter. It is reported as the
                    // cancellation it is, with the bytes already moved written to the ledger.
                    withContext(NonCancellable) {
                        noteEachHost(purpose, host, meter, EgressOutcome.FAILED, errorKey = "error_egress_cancelled")
                    }
                    throw kotlinx.coroutines.CancellationException("The transfer was cancelled").apply { initCause(throwable) }
                }
                runCatching { noteEachHost(purpose, host, meter, EgressOutcome.FAILED, errorKey = "error_egress_failed") }
                return@withContext EgressResult.Failed(throwable)
            }
            // The request has happened. A ledger write that fails now is logged and the result stays Sent: reporting it as failed
            // would make the caller retry a request that already reached the destination (a second upload).
            try {
                noteEachHost(purpose, host, meter, EgressOutcome.ALLOWED, errorKey = null)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                app.openscanner.core.common.OsLog.w("Egress", "Ledger write failed: ${failure.javaClass.simpleName}")
            }
            EgressResult.Sent(value)
        } finally {
            inFlight.update { it - 1 }
        }
    }

    /**
     * Writes one row per host the request reached, so the ledger names every host the bytes went to: a language pack's
     * mirror or a redirect is a host of its own. The byte counts of each row are what that host moved.
     */
    private suspend fun noteEachHost(
        purpose: EgressPurpose,
        primary: String,
        meter: EgressMeter,
        outcome: EgressOutcome,
        errorKey: String?,
    ) {
        for ((destination, moved) in meter.perHost(primary)) {
            note(
                EgressEntry(
                    purpose = purpose,
                    destination = destination,
                    outcome = outcome,
                    bytesSent = moved.first,
                    bytesReceived = moved.second,
                    errorKey = errorKey,
                ),
            )
        }
    }

    /**
     * True when this build can reach the network at all.
     *
     * Every flavour declares `INTERNET`, for language-pack downloads the person asks for (1.9-01); without
     * consent this class refuses before anything is opened. This property reports what the platform says
     * the build holds, and the zero-egress tests assert on the manifests rather than on this.
     */
    val declaresInternetPermission: Boolean
        get() = EgressPermissions.isDeclared

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"
}

/**
 * What one request moved, as its own code counted it.
 *
 * The only two writers are the HTTPS fetcher (bytes read and written on the socket) and a test. The numbers are plain
 * `Long`s behind atomics because a download reports from its own coroutine while the ledger reads when it finishes.
 *
 * A request can reach more than one host (a mirror, a redirect). The fetcher names each host with [connectingTo] before it
 * opens it, and the bytes that follow are counted against that host, so the ledger can write a row per host with its own count.
 *
 * @param stillAllowed asked before every block moves; false stops the transfer, because the consent it started under is gone.
 */
class EgressMeter(
    private val stillAllowed: () -> Boolean = { true },
) {
    private val sentBytes = java.util.concurrent.atomic.AtomicLong()
    private val receivedBytes = java.util.concurrent.atomic.AtomicLong()

    /**
     * Per host, the bytes sent and received, in the order the hosts were first reached. Bytes no host was named for
     * are keyed by "".
     */
    private val byHost = LinkedHashMap<String, LongArray>()

    @Volatile
    private var currentHost: String = ""

    val sent: Long get() = sentBytes.get()
    val received: Long get() = receivedBytes.get()

    /** Names the host the bytes that follow go to, whether or not it answers. */
    fun connectingTo(host: String) {
        synchronized(byHost) {
            byHost.getOrPut(host) { LongArray(2) }
            currentHost = host
        }
    }

    /** Throws when the consent this transfer started under has been withdrawn, so the transfer stops at its next block. */
    fun ensureAllowed() {
        if (!stillAllowed()) throw java.io.IOException("The transfer stopped: its consent was withdrawn or the request was cancelled")
    }

    fun addSent(bytes: Long) {
        sentBytes.addAndGet(bytes)
        count(0, bytes)
    }

    fun addReceived(bytes: Long) {
        receivedBytes.addAndGet(bytes)
        count(1, bytes)
    }

    /**
     * What each host moved, as (sent, received). Bytes no host was named for are counted against [primary], and a
     * request that named no host at all reports one row for [primary] with its whole total.
     */
    fun perHost(primary: String): Map<String, Pair<Long, Long>> = synchronized(byHost) {
        val totals = LinkedHashMap<String, Pair<Long, Long>>()
        for ((name, counts) in byHost) {
            val key = name.ifEmpty { primary }
            val (sentSoFar, receivedSoFar) = totals[key] ?: (0L to 0L)
            totals[key] = (sentSoFar + counts[0]) to (receivedSoFar + counts[1])
        }
        if (totals.isEmpty()) totals[primary] = sent to received
        totals
    }

    private fun count(index: Int, bytes: Long) {
        synchronized(byHost) {
            byHost.getOrPut(currentHost) { LongArray(2) }[index] += bytes
        }
    }
}

/** What a request was for (ARD 14's table). */
enum class EgressPurpose(
    /**
     * True for a request the person starts one at a time and approves on the spot, such as importing a web page they typed the address
     * of. Such a request is made only when the caller says the person approved it for this request ([EgressClient.request]); the
     * standing consent does not cover it, and a background job can never pass that approval.
     */
    val personApproved: Boolean = false,
) {
    /** Fetching a language pack's model files from the project's own release host. */
    LANGUAGE_PACK_DOWNLOAD,

    /** Fetching a detector, OCR or enhancer model. */
    MODEL_DOWNLOAD,

    /** An explicit bug report the user chose to send, with a preview of what it contains. */
    DIAGNOSTIC_REPORT,

    /** The Play flavour's install-referrer or licensing check. Never present in `foss`. */
    LICENSING,

    /** Sending a finished document to a destination the person set up (FR-SND-006, FR-SND-007). */
    DESTINATION_UPLOAD,

    /** Signing in to, or refreshing the sign-in of, a destination the person set up (FR-SND-006). */
    DESTINATION_AUTH,

    /**
     * Fetching a web page the person asked to import as a PDF, and the pictures it names (FR-CNV-011). Each request is one the person
     * started and approved at the moment it is made, so it is allowed by that approval alone and by no standing consent.
     */
    WEB_PAGE_IMPORT(personApproved = true),

    /**
     * A file the person offered to a computer on the same Wi-Fi, fetched by that computer's browser from the app's own local server
     * (FR-SND-016, `lan.LanTransferServer`). The traffic is inbound and stays on the local network: nothing is sent to the internet,
     * and the server answers only peers on the Wi-Fi subnet that typed the PIN shown on the phone.
     *
     * It needs approval for each session, never a standing consent, so no [EgressConsent] allows it, not even
     * [EgressConsent.DownloadsAndReports]: the approval is the person pressing *Start* on the transfer screen, which is also what
     * starts the server, and the server stops when that screen leaves. The server writes its own rows (one per request it answers)
     * through [EgressAuditLog], because a request it receives does not pass through [EgressClient.request].
     */
    LOCAL_TRANSFER(personApproved = true),
}

/** How much of the network the user has allowed. */
enum class EgressConsent {
    /**
     * The state a fresh install is in.
     *
     * Nothing leaves the device: no crash reporting, no analytics, no update check, no telemetry. The
     * only way this changes is a user turning something on.
     */
    None,

    /** Only the user's own model and language downloads. */
    DownloadsOnly,

    /**
     * Downloads, plus the destinations the person set up (FR-SND-006). Set when a destination is connected, so a Drive
     * upload is not refused by a switch that was never turned on for it. A diagnostic report is still not allowed.
     */
    Destinations,

    /**
     * The destinations the person set up, and no downloads. What is left when the person turns downloads off while a
     * destination is connected: the downloads go, and the Drive upload does not.
     */
    DestinationsOnly,

    /** Downloads and an explicitly-sent diagnostic report. */
    DownloadsAndReports,
    ;

    fun allows(purpose: EgressPurpose): Boolean = when (this) {
        None -> {
            false
        }

        DownloadsOnly -> {
            purpose == EgressPurpose.LANGUAGE_PACK_DOWNLOAD ||
                purpose == EgressPurpose.MODEL_DOWNLOAD
        }

        Destinations -> {
            purpose == EgressPurpose.LANGUAGE_PACK_DOWNLOAD ||
                purpose == EgressPurpose.MODEL_DOWNLOAD ||
                purpose == EgressPurpose.DESTINATION_UPLOAD ||
                purpose == EgressPurpose.DESTINATION_AUTH
        }

        DestinationsOnly -> {
            purpose == EgressPurpose.DESTINATION_UPLOAD ||
                purpose == EgressPurpose.DESTINATION_AUTH
        }

        DownloadsAndReports -> {
            // Every standing consent covers the purposes the person starts; a purpose that needs approval for each request does not
            // inherit it.
            !purpose.personApproved
        }
    }

    /**
     * This consent with downloads allowed as well, and everything it already allowed kept. What turning "allow
     * downloads" on leaves: a connected destination is not dropped to a downloads-only consent that would refuse its upload.
     */
    fun withDownloads(): EgressConsent = when (this) {
        None -> DownloadsOnly
        DestinationsOnly -> Destinations
        DownloadsOnly, Destinations, DownloadsAndReports -> this
    }

    /**
     * This consent with downloads refused, and the destinations the person set up kept. What turning "allow downloads"
     * off leaves.
     */
    fun withoutDownloads(): EgressConsent = when (this) {
        None, DownloadsOnly -> None
        Destinations, DestinationsOnly, DownloadsAndReports -> DestinationsOnly
    }

    /** True when this consent allows some purpose [other] does not: moving from [other] to this one lets more leave the device. */
    fun widens(other: EgressConsent): Boolean = EgressPurpose.entries.any { allows(it) && !other.allows(it) }
}

/**
 * Stores a change to what may leave the device, and says whether it was kept (X7-010). A screen that changes consent calls this, not
 * a fire-and-forget sink, so a write the disk refused is told to the person ("Could not save. Try again.") and not shown as applied.
 */
fun interface EgressConsentWriter {
    /** Stores [consent]; false when the write was refused and the previous choice still stands (see the app's implementation). */
    suspend fun write(consent: EgressConsent): Boolean
}

/** The outcome of a request, which is what the ledger records. */
sealed interface EgressResult<out T> {
    /** The request ran and produced [value]. */
    data class Sent<T>(val value: T) : EgressResult<T>

    /** The request did not leave the device, because consent was absent. */
    data class Blocked(val purpose: EgressPurpose) : EgressResult<Nothing>

    /** The request was allowed but failed. The network is allowed to be down. */
    data class Failed(val cause: Throwable) : EgressResult<Nothing>
}

/** One row of the ledger. */
data class EgressEntry(
    val purpose: EgressPurpose,
    /** The host for an allowed request, or a digest for a blocked one. Never a full URL. */
    val destination: String,
    val outcome: EgressOutcome,
    val bytesSent: Long,
    val bytesReceived: Long,
    val at: Long = System.currentTimeMillis(),
    val errorKey: String? = null,
)

/** What happened to a request. */
enum class EgressOutcome {
    /** It left the device. */
    ALLOWED,

    /** It did not leave the device, because the user had not allowed that purpose. */
    BLOCKED,

    /** It was allowed and failed. */
    FAILED,
}

/**
 * Where the ledger lives.
 *
 * An interface so the client can be tested without a database, and so the ledger can be a DataStore file,
 * a database table or an in-memory list depending on what the caller needs. [InMemoryEgressAuditLog] is
 * what tests and a first run use.
 */
interface EgressAuditLog {
    suspend fun record(entry: EgressEntry)

    /** Every entry, newest first. */
    suspend fun entries(limit: Int = DEFAULT_LIMIT): List<EgressEntry>

    /**
     * When the oldest kept entry was written, or null when the ledger is empty. It reads every kept entry, not the
     * newest page, so the privacy screen's "since" date is the real start of the record.
     */
    suspend fun oldestAt(): Long? = entries(Int.MAX_VALUE).minOfOrNull { it.at }

    /** How many requests were blocked, which is the number the privacy screen leads with. */
    suspend fun blockedCount(): Int

    /** How many requests left the device. Zero is the expected number. */
    suspend fun allowedCount(): Int

    /** Forgets everything, which the privacy screen's "clear log" does. */
    suspend fun clear()

    companion object {
        const val DEFAULT_LIMIT = 200
    }
}

/** The ledger a fresh install has before anything is written to disk. */
class InMemoryEgressAuditLog : EgressAuditLog {
    private val entries = mutableListOf<EgressEntry>()

    override suspend fun record(entry: EgressEntry) {
        entries += entry
    }

    override suspend fun entries(limit: Int): List<EgressEntry> =
        entries.asReversed().take(limit)

    override suspend fun blockedCount(): Int = entries.count { it.outcome == EgressOutcome.BLOCKED }

    override suspend fun allowedCount(): Int = entries.count { it.outcome == EgressOutcome.ALLOWED }

    override suspend fun clear() {
        entries.clear()
    }
}

/**
 * Whether this build can reach the network.
 *
 * It is a mutable global because it is set once by the application from the platform's own answer, and
 * read by the privacy screen. The *authority* is the manifest, not this flag: every flavour declares
 * `INTERNET` for consented pack downloads, and `EgressClient` refuses without consent. This exists so the
 * privacy screen can say what the platform granted, and so a test can assert the flag is derived rather
 * than assumed.
 */
object EgressPermissions {
    @Volatile
    private var declared: Boolean = false

    /** Called once from `Application.onCreate` with a real `PackageManager` answer. */
    fun init(declaresInternet: Boolean) {
        declared = declaresInternet
    }

    val isDeclared: Boolean get() = declared

    /** For a test that needs to simulate the other flavour. */
    internal fun resetForTest(value: Boolean) {
        declared = value
    }
}

private fun String.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
