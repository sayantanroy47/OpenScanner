// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.annotation.TargetApi
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.time.Instant

/**
 * The crashes [CrashReporter] cannot see: a fault in native code (ONNX Runtime, MuPDF, the codecs) and an app that stopped
 * answering (M1 1.25-03). Neither reaches an uncaught-exception handler - the process is killed by a signal or by the system -
 * so they are read afterwards, on the next start, from what Android kept about how the process ended (API 30 and later).
 *
 * The report says what kind of ending it was, when, and the system's one-line description of it, scrubbed like everything else.
 * For an ANR it adds the main thread's stack from the system's trace, which is class and method names only; a native crash's
 * tombstone is binary and stays out - its signal is in the description. Each ending is reported once: the time of the newest one
 * handled is remembered.
 */
object ExitReports {
    private const val FILE = "crash_reports"
    private const val KEY_SEEN = "exit_seen"
    private const val MAX_EXITS = 5
    private const val MAX_TRACE_LINES = 60

    /** Writes a report for each native crash or ANR since the last start, when the person allows reports. */
    fun collect(context: Context, reporter: CrashReporter, consent: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching { collectExits(context, reporter, consent) }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun collectExits(context: Context, reporter: CrashReporter, consent: Boolean) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val seen = prefs.getLong(KEY_SEEN, 0L)
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val exits = manager.getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
            .filter { it.timestamp > seen && it.reason in REPORTED }
        // Remembered even without consent: turning reports on later must not dig up endings from before.
        exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong(KEY_SEEN, it).apply() }
        if (!consent) return
        exits.sortedBy { it.timestamp }.forEach { exit ->
            reporter.writeExit(
                at = Instant.ofEpochMilli(exit.timestamp),
                kind = if (exit.reason == ApplicationExitInfo.REASON_ANR) "Not responding (ANR)" else "Native crash",
                description = exit.description,
                trace = if (exit.reason == ApplicationExitInfo.REASON_ANR) mainThreadOf(exit) else emptyList(),
            )
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun mainThreadOf(exit: ApplicationExitInfo): List<String> {
        val lines = runCatching { exit.traceInputStream?.bufferedReader()?.use { it.readLines() } }
            .getOrNull()
            .orEmpty()
        return mainThread(lines, MAX_TRACE_LINES)
    }

    /** The `"main"` thread's block of a system ANR trace: from its header to the blank line after it, at most [limit] lines. */
    internal fun mainThread(trace: List<String>, limit: Int = MAX_TRACE_LINES): List<String> {
        val start = trace.indexOfFirst { it.startsWith("\"main\"") }
        if (start < 0) return emptyList()
        return trace.drop(start).takeWhile { it.isNotBlank() }.take(limit)
    }

    private val REPORTED = setOf(ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)
}

/** Writes a report for a process ending read back from the system; see [ExitReports]. */
fun CrashReporter.writeExit(at: Instant, kind: String, description: String?, trace: List<String>): File =
    writeText(at) {
        appendLine("Ending: $kind")
        description?.let { appendLine("System says: ${RingLog.scrub(it)}") }
        if (trace.isNotEmpty()) {
            appendLine()
            appendLine("Main thread:")
            trace.forEach { appendLine("  ${RingLog.scrub(it)}") }
        }
    }
