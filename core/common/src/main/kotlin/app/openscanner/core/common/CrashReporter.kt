// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Whether the person has allowed the app to keep a crash report on their phone (M1 1.25-03, FR-SEC-012, NFR-PRIV-003).
 *
 * Off until they turn it on. It is kept in a small preferences file rather than the settings database because it is read **from
 * inside a crash**, where only a synchronous read can be trusted.
 */
object CrashConsent {
    private const val FILE = "crash_reports"
    private const val KEY = "keep"

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }
}

/**
 * Keeping a scrubbed report of a crash, on the phone and nowhere else (M1 1.25-03, FR-SEC-012, NFR-PRIV-003, decision D10).
 *
 * It is an uncaught-exception handler that does one thing - when the person has allowed it - and then lets the platform's own
 * handler run as it always would. What it writes is what a developer needs to find the line that failed and nothing a person
 * would mind sharing:
 *
 * - **the exception classes and the stack frames, without the messages.** A message is where a title, a path or a word from a page
 *   would be (a rename that failed says which name); the class and the frame say what went wrong and where;
 * - the app and phone (version, Android, model, tier), the time and the thread's name;
 * - the tail of the [RingLog], which is written to hold events and not documents.
 *
 * The report is a text file in the app's own storage. **There is no endpoint**: nothing here opens a connection, and the report
 * leaves the phone only when, on the next launch, the person reads it and sends it through the share sheet themselves. A report
 * written without consent never exists; with consent withdrawn, none is written and the ones kept are not offered.
 */
class CrashReporter(
    private val directory: File,
    private val consent: () -> Boolean,
    private val describe: () -> List<String>,
    private val now: () -> Instant = { Instant.now() },
) : Thread.UncaughtExceptionHandler {
    private var previous: Thread.UncaughtExceptionHandler? = null

    /** Becomes the process's handler, and passes everything on to the one that was there. */
    fun install() {
        previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, failure: Throwable) {
        // A crash handler that crashes hides the first crash: whatever goes wrong here is swallowed.
        runCatching { if (consent()) write(thread.name, failure) }
        // With no handler before this one, the thread group prints the crash as the JVM would. Passing nothing on hid it.
        val before = previous
        if (before != null) {
            before.uncaughtException(thread, failure)
        } else {
            thread.threadGroup?.uncaughtException(thread, failure)
        }
    }

    /** Writes a report for [failure]; returns its file. Public so a test (and a handled failure) can ask for one. */
    fun write(threadName: String, failure: Throwable): File = writeText(now()) { body(threadName, failure) }

    /**
     * Writes a report stamped [at]: the shared header (time, app, phone), [body], then the recent events. Used for an exception
     * caught here and for an ending read back from the system afterwards ([ExitReports]).
     */
    fun writeText(at: Instant, body: StringBuilder.() -> Unit): File {
        directory.mkdirs()
        val file = File(directory, "crash-${at.toEpochMilli()}.txt")
        file.writeText(
            buildString {
                appendLine("OpenScanner crash report")
                appendLine("Time: ${STAMP.format(at)}")
                describe().forEach { appendLine(it) }
                body()
                appendLine()
                appendLine("Recent events:")
                RingLog.snapshot().takeLast(LOG_LINES).forEach { appendLine("  $it") }
            },
        )
        prune()
        return file
    }

    /** The newest report that has not been offered yet, or null. */
    fun pending(): File? = reports().lastOrNull { !offered(it).exists() }

    /** Every report kept, oldest first. */
    fun reports(): List<File> = directory.listFiles { file ->
        file.name.startsWith("crash-") &&
            file.name.endsWith(".txt")
    }
        .orEmpty()
        .sortedBy { it.name }

    /** Notes that [report] was put in front of the person, so that it is not offered again; it stays until they delete it. */
    fun markOffered(report: File) {
        runCatching { offered(report).writeText("") }
    }

    fun delete(report: File) {
        report.delete()
        offered(report).delete()
    }

    private fun offered(report: File) = File(report.parentFile, report.name + ".offered")

    private fun prune() {
        reports().dropLast(KEEP).forEach { delete(it) }
    }

    private fun StringBuilder.body(threadName: String, failure: Throwable) {
        appendLine("Thread: ${RingLog.scrub(threadName)}")
        appendLine()
        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth < MAX_CAUSES) {
            val label = if (depth == 0) "Exception" else "Caused by"
            appendLine("$label: ${current.javaClass.name}")
            current.stackTrace.take(MAX_FRAMES).forEach { frame ->
                val where = "${frame.fileName ?: "?"}:${frame.lineNumber}"
                appendLine("    at ${frame.className}.${frame.methodName}($where)")
            }
            current = current.cause?.takeIf { it !== current }
            depth++
        }
    }

    companion object {
        private const val KEEP = 3
        private const val MAX_CAUSES = 5
        private const val MAX_FRAMES = 40
        private const val LOG_LINES = 100
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

        /** Where a build keeps its reports. */
        fun directoryOf(context: Context): File = File(context.filesDir, "crash")

        /** True when a report is saved on this phone. */
        fun hasReport(context: Context): Boolean = directoryOf(context)
            .listFiles { file -> file.name.startsWith("crash-") && file.name.endsWith(".txt") }
            ?.isNotEmpty() == true
    }
}
