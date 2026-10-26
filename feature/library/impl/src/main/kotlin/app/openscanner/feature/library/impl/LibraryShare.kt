// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.FilenameTemplate
import java.util.Locale

/**
 * The file names a share offers, one per file and in the order given (Milestone R, R.5 fix). Each name is the document's title,
 * sanitised for a file system, with the format's extension once. Two files with one name get a number after the first ("Invoice (2).pdf"),
 * so every file is listed under its own name. Pure, so the rule is tested on the host.
 *
 * [names] are the names the files carry: a document's title, or a part's name that already has its extension.
 */
internal fun shareFileNames(names: List<String>, format: ExportFormat): List<String> {
    val taken = HashSet<String>()
    return names.map { name ->
        val base = FilenameTemplate.sanitise(withoutExtension(name, format))
        var number = 1
        var file = FilenameTemplate.withExtension(base, format)
        while (!taken.add(file.lowercase(Locale.ROOT))) {
            number++
            file = FilenameTemplate.withExtension("$base ($number)", format)
        }
        file
    }
}

/** [name] without [format]'s extension when it ends with it, so "Report v1.2" keeps its dots and "Report.pdf" loses its one. */
private fun withoutExtension(name: String, format: ExportFormat): String {
    val suffix = ".${format.extension}"
    return if (name.endsWith(suffix, ignoreCase = true)) name.dropLast(suffix.length) else name
}
