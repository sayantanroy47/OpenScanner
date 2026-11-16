// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.util.Log
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The app's own short memory of what it has just done (M1 1.25-02): the last few hundred events, kept in memory, for the
 * diagnostics screen and the crash report.
 *
 * It exists so that a person who has a problem can send something more useful than "it did not work", and it is built so that
 * sending it is safe:
 *
 * - **Nothing in it is a document.** A line is an event and the numbers about it - "export pdf: 12 pages, 3 MB", "ocr failed:
 *   model_missing" - never a title, a path, a page's text or a name; call sites are written that way and [scrub] cleans what an
 *   exception brings with it.
 * - **It is never written anywhere by itself.** It lives in memory, goes away with the process, and leaves the phone only when a
 *   person shares the diagnostics or a crash report, which they read first.
 *
 * It holds [CAPACITY] lines; the oldest are dropped. All calls are safe from any thread.
 */
object RingLog {
    const val CAPACITY = 400

    private val lines = ArrayDeque<String>(CAPACITY)
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** Adds a line. [level] is one of `D I W E`. */
    fun add(level: Char, tag: String, message: String, at: Instant = Instant.now()) {
        val line = "${stamp.format(at)} $level/$tag ${scrub(message)}"
        synchronized(lines) {
            if (lines.size == CAPACITY) lines.removeFirst()
            lines.addLast(line)
        }
    }

    /** The lines now, oldest first. */
    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }

    fun clear() = synchronized(lines) { lines.clear() }

    /**
     * Text with what could identify a person's files or words taken out: a path (`/data/user/0/...`, `/storage/...`, `content://...`,
     * `file://...`) becomes `<path>`, and an e-mail address `<email>`. Messages are written without them to begin with; this is the
     * second line of defence for an exception's own message, which the platform fills with whatever it was working on.
     */
    fun scrub(text: String): String = text
        .replace(URI, "<path>")
        .replace(PATH, "<path>")
        .replace(EMAIL, "<email>")

    private val URI = Regex("""(?:content|file)://\S+""")

    /** One run of a path segment between spaces; a segment such as `John Smith - Passport.pdf` is several of them. */
    private const val WORD = """[^\s/,;:)\]"']+"""

    /**
     * A path from one of the roots a phone's files live under. A segment may hold spaces, because file names do: a word after
     * a space still belongs to the segment unless the word before it ended in an extension, so `.../John Smith - Passport.pdf
     * could not be read` loses the whole name and keeps the rest. A name with no extension may take the words after it too,
     * which hides a little of the message rather than a little of the name. `Android`, `Download` and the other shared folders
     * are roots as well, for a path that is quoted from the middle.
     */
    private val PATH = Regex(
        """(?<![\w.])/(?:data|storage|sdcard|mnt|proc|sys|system|cache|files|docs|document|""" +
            """Android|Download|DCIM|Documents|Pictures|emulated|user)""" +
            """(?:/(?:$WORD(?:(?<!\.[A-Za-z0-9]{1,5}) $WORD)*)?)*""",
    )
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
}

/** Logging that also remembers (M1 1.25-02): the platform log for a developer, [RingLog] for the diagnostics. */
object OsLog {
    fun d(tag: String, message: String) = log('D', tag, message) { Log.d(tag, it) }

    fun i(tag: String, message: String) = log('I', tag, message) { Log.i(tag, it) }

    fun w(tag: String, message: String) = log('W', tag, message) { Log.w(tag, it) }

    fun e(tag: String, message: String, failure: Throwable? = null) {
        val detail = failure?.let { " (${it.javaClass.simpleName})" }.orEmpty()
        log('E', tag, message + detail) { Log.e(tag, it) }
    }

    private inline fun log(level: Char, tag: String, message: String, platform: (String) -> Unit) {
        RingLog.add(level, tag, message)
        // The platform log is a convenience; in a host test there is none, and that must not matter.
        runCatching { platform(RingLog.scrub(message)) }
    }
}
