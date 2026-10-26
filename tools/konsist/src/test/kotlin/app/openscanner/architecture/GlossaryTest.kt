// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.architecture

import org.junit.Test
import java.io.File
import kotlin.test.assertTrue

/**
 * The glossary, checked against every string the app shows (Milestone R, decision D6, the W1 table on the
 * redesign board).
 *
 * "One word for one thing" holds only while no screen can say a retired word again. This reads the value of
 * every string and plural item in each module's `src/main/res/values/strings.xml`, and fails, naming the file,
 * the key and the value, on a word the glossary retired. Keys are not checked: they keep their names, and only
 * the values are the vocabulary.
 *
 * The brace rule belongs here too. A `{token}` is a developer's name for a field, and a person sees it as a
 * labelled chip, never as braces. Strings that keep a retired word or a brace on purpose are listed in
 * [ALLOWED_KEYS] by key, with the reason. The second test fails once an allowlisted string stops holding the
 * thing it is excepted for, so the list cannot rot.
 *
 * `translatable="false"` entries and everything in an XML comment are skipped.
 */
class GlossaryTest {
    @Test
    fun `no retired word or brace appears in a string the app shows`() {
        val offenders = userStrings()
            .filter { it.key !in ALLOWED_KEYS }
            .flatMap { entry ->
                BANNED.filter { it.pattern.containsMatchIn(entry.value) }
                    .map { "${entry.file}: ${entry.key} = \"${entry.value}\"  (${it.why})" }
            }

        assertTrue(
            offenders.isEmpty(),
            "A retired word or a brace is on a screen. The glossary (Milestone R, D6) names the one word to use. " +
                "Keys keep their names, so only the value changes. Found:\n${offenders.joinToString("\n")}",
        )
    }

    @Test
    fun `every allowlisted string still holds what it is excepted for`() {
        val entries = userStrings().associateBy { it.key }
        val stale = ALLOWED_KEYS.keys.filter { key ->
            val entry = entries[key] ?: return@filter true
            BANNED.none { it.pattern.containsMatchIn(entry.value) }
        }

        assertTrue(
            stale.isEmpty(),
            "These allowlisted strings no longer keep a retired word or a brace, or no longer exist, " +
                "so they must come out of ALLOWED_KEYS: $stale",
        )
    }

    @Test
    fun `the sweep reads the app's strings, so an empty sweep cannot pass`() {
        val count = userStrings().size
        assertTrue(
            count > 1000,
            "The glossary sweep read only $count strings from ${ROOT.path}; the working directory is wrong.",
        )
    }
}

private data class Entry(val file: String, val key: String, val value: String)

private data class Rule(val pattern: Regex, val why: String)

/** The repository's source trees, the same ones `ProjectShape` reads. Build output and hidden folders are skipped. */
private val SOURCE_ROOTS = listOf(
    "app", "build-logic", "capture", "core", "destinations", "engine", "feature", "tools",
)

/** Konsist's working directory is the repository root (`tools/konsist/build.gradle.kts` sets it). */
private val ROOT: File = File(System.getProperty("user.dir"))

private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
private val STRING = Regex("""<string\s+name="([^"]+)"([^>]*)>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
private val PLURAL = Regex("""<plurals\s+name="([^"]+)"[^>]*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
private val ITEM = Regex("""<item\s+quantity="[^"]+">(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)

/**
 * The words the glossary retired, and what to write instead. Each pattern is case-sensitive unless it says
 * `(?i)`, so a capitalised product word such as "ID card" is not mistaken for its raw id.
 */
private val BANNED = listOf(
    Rule(Regex("""\b[Cc]olors?\b"""), "American spelling: write colour"),
    Rule(Regex("""\b[Rr]ecognize[ds]?\b"""), "American spelling: write recognise, recognised"),
    Rule(
        Regex("""(?i)\bmove\b[^.<]*\bto (the )?trash\b"""),
        "Move to trash: the verb is Delete, and the result is In Trash",
    ),
    Rule(Regex("""\bto (the )?trash\b"""), "to the trash: write In Trash"),
    Rule(Regex("""(?i)\bshare to an app\b"""), "Share to an app: the one outbound verb is Share, with More apps"),
    Rule(Regex("""(?i)\bshare or (send|save)\b"""), "Share or send: the one outbound verb is Share"),
    Rule(Regex("""(?i)\bsave to device\b"""), "Save to device: write Save to phone, a place inside Share"),
    Rule(Regex("""(?i)\bsend to\b"""), "Send to: the one outbound verb is Share"),
    Rule(Regex("""(?i)\breview inbox\b"""), "Review inbox: write Suggestions"),
    Rule(Regex("""(?i)\binbox mode\b"""), "Inbox mode: write Move to a folder after sending"),
    Rule(Regex("""(?i)\bmerge pdfs\b"""), "Merge PDFs: write Merge documents"),
    Rule(Regex("""(?i)\b(version|undo) history\b"""), "Version history or Undo history: write Versions"),
    Rule(Regex("""(?i)\btaken back\b"""), "Taken back: write Undone"),
    Rule(Regex("""(?i)\brestore undone\b"""), "Restore undone: write Undone"),
    Rule(Regex("""\bSure:|%%?\s*sure\b"""), "a score shown as \"sure\": show Likely or Very likely, with a reason"),
    Rule(Regex("""\.osbackup"""), "a file extension on a primary surface: write OpenScanner backup"),
    Rule(Regex("""app\.openscanner\.extra"""), "an intent extra name: keep it behind Advanced"),
    Rule(Regex("""QR code(?! and barcode)"""), "QR code: write QR and barcode"),
    Rule(Regex("""\bid card\b"""), "a raw id: write ID card"),
    Rule(Regex("""\bbits? different\b"""), "a bit distance: write a reason sentence"),
    Rule(Regex("""[{}]"""), "a brace: a token shows as a labelled chip, never as braces"),
)

/**
 * Strings that keep a retired word or a brace on purpose, by key, each with its reason. A reason that stops being
 * true is the signal to remove the entry (the second test fails when an entry no longer matches a rule).
 */
private val ALLOWED_KEYS: Map<String, String> = mapOf(
    // The default subject and body are the templates `FilenameTemplate.expand` fills when the person leaves the
    // fields empty. They are data the code reads, not text a screen shows, and `EmailTest` asserts their tokens.
    "os_destinations_email_default_subject" to "template default read by FilenameTemplate; EmailTest asserts it",
    "os_destinations_email_default_body" to "template default read by FilenameTemplate; EmailTest asserts it",
    // The README written beside an exported library. It describes the files on disk, including the CSV column
    // named `color`, which is the header the export writes. It is a file format, not a screen.
    "os_feature_migration_impl_readme" to "README in the export; `color` is the CSV column the export writes",
)

/** Every string and plural item the app's own modules declare, read from the source. */
private fun userStrings(): List<Entry> = SOURCE_ROOTS
    .map { File(ROOT, it) }
    .filter { it.isDirectory }
    .flatMap { dir ->
        dir.walkTopDown()
            .onEnter { it.name != "build" && !it.name.startsWith(".") }
            .filter { isValuesFile(it) }
            .toList()
    }
    .flatMap { parse(it) }

private fun isValuesFile(file: File): Boolean =
    file.isFile && file.name == "strings.xml" &&
        file.parentFile.path.replace('\\', '/').endsWith("src/main/res/values")

private fun parse(file: File): List<Entry> {
    val path = file.relativeTo(ROOT).path.replace('\\', '/')
    val text = COMMENT.replace(file.readText(), "")
    val strings = STRING.findAll(text)
        .filter { !it.groupValues[2].contains("translatable=\"false\"") }
        .map { Entry(path, it.groupValues[1], it.groupValues[3]) }
    val plurals = PLURAL.findAll(text).flatMap { plural ->
        ITEM.findAll(plural.groupValues[2]).map { Entry(path, plural.groupValues[1], it.groupValues[1]) }
    }
    return (strings + plurals).toList()
}
