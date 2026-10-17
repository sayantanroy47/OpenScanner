// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

/**
 * Writes a [PdfInspection] as JSON for the person to keep or share (FR-VWR-017: JSON export).
 *
 * Hand-written rather than through a serialisation library, so the output is exactly this shape and the writer runs on the host
 * without a platform. Strings are escaped per RFC 8259: quotes, backslashes and control characters. Unknown values are written as
 * empty strings or null, never omitted, so every export has the same keys.
 */
object PdfInspectionJson {
    /** The export as indented JSON. [fileName] is the name the person knows the file by; null leaves it out. */
    fun write(inspection: PdfInspection, fileName: String? = null): String {
        val out = StringBuilder()
        out.append("{\n")
        val fields = buildList {
            if (fileName != null) add("file" to string(fileName))
            add("version" to string(inspection.version))
            add("encryption" to string(inspection.encryption))
            add(
                "metadata" to obj(
                    "title" to string(inspection.title),
                    "author" to string(inspection.author),
                    "subject" to string(inspection.subject),
                    "keywords" to string(inspection.keywords),
                    "producer" to string(inspection.producer),
                    "creator" to string(inspection.creator),
                    "creationDate" to string(inspection.creationDate),
                    "modDate" to string(inspection.modDate),
                ),
            )
            add(
                "conformance" to obj(
                    "pdfA" to conformanceValue(inspection.conformance.pdfA),
                    "pdfUa" to conformanceValue(inspection.conformance.pdfUa),
                ),
            )
            add(
                "permissions" to obj(
                    "print" to bool(inspection.permissions.print),
                    "copy" to bool(inspection.permissions.copy),
                    "edit" to bool(inspection.permissions.edit),
                    "annotate" to bool(inspection.permissions.annotate),
                    "fillForms" to bool(inspection.permissions.fillForms),
                    "assemble" to bool(inspection.permissions.assemble),
                ),
            )
            add("objects" to inspection.objectCount.toString())
            add("images" to inspection.imageCount.toString())
            add("embeddedFiles" to inspection.embeddedFileCount.toString())
            add("formFields" to inspection.formFieldCount.toString())
            add("fonts" to fonts(inspection.fonts))
            add(
                "activeContent" to obj(
                    "javascript" to inspection.activeContent.javascript.toString(),
                    "openActionScript" to bool(inspection.activeContent.openActionScript),
                    "launch" to inspection.activeContent.launch.toString(),
                    "uri" to inspection.activeContent.uri.toString(),
                    "submit" to inspection.activeContent.submit.toString(),
                    "executableAttachments" to inspection.activeContent.executableAttachments.toString(),
                    "additionalActions" to inspection.activeContent.additionalActions.toString(),
                    "forms" to bool(inspection.activeContent.hasForms),
                ),
            )
        }
        fields.forEachIndexed { index, (key, value) ->
            out.append("  ").append(quote(key)).append(": ")
            out.append(indent(value, 2))
            if (index < fields.lastIndex) out.append(',')
            out.append('\n')
        }
        out.append("}\n")
        return out.toString()
    }

    /** Escapes [text] as a JSON string, quotes included. */
    fun quote(text: String): String {
        val out = StringBuilder(text.length + 2)
        out.append('"')
        for (ch in text) {
            when {
                ch == '"' -> out.append("\\\"")
                ch == '\\' -> out.append("\\\\")
                ch == '\n' -> out.append("\\n")
                ch == '\r' -> out.append("\\r")
                ch == '\t' -> out.append("\\t")
                ch == '\b' -> out.append("\\b")
                ch == '\u000C' -> out.append("\\f")
                ch < ' ' -> out.append(String.format("\\u%04x", ch.code))
                else -> out.append(ch)
            }
        }
        out.append('"')
        return out.toString()
    }

    private fun string(value: String): String = quote(value)

    private fun bool(value: Boolean): String = if (value) "true" else "false"

    private fun conformanceValue(part: Int): String = if (part > 0) part.toString() else "null"

    private fun fonts(fonts: List<PdfFont>): String {
        if (fonts.isEmpty()) return "[]"
        return fonts.joinToString(separator = ",\n", prefix = "[\n", postfix = "\n]") { font ->
            obj(
                "name" to string(font.name),
                "subtype" to string(font.subtype),
                "embedded" to bool(font.embedded),
            )
        }
    }

    /** An object whose values are already JSON text; each value is written on its own indented line. */
    private fun obj(vararg fields: Pair<String, String>): String =
        fields.joinToString(separator = ",\n", prefix = "{\n", postfix = "\n}") { (key, value) ->
            "  ${quote(key)}: ${indent(value, 2)}"
        }

    /** Indents the lines after the first by [depth] levels, so nested JSON reads as it is nested. */
    private fun indent(json: String, depth: Int): String {
        val pad = "  ".repeat(depth)
        return json.lines().mapIndexed { index, line -> if (index == 0) line else pad + line }.joinToString("\n")
    }
}
