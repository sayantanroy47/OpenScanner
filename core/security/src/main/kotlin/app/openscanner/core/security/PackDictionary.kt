// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

/**
 * Reads a recognition model's character dictionary out of PaddleOCR's `inference.yml` (M1 1.9-04).
 *
 * The official ONNX repositories keep the dictionary inside the config file, under `PostProcess.character_dict`, as a
 * YAML list with one character per entry. The app does not carry a YAML library for one list, so this reads exactly that
 * shape - and it is **checked against PyYAML on every dictionary the catalogue ships** (`PackDictionaryTest`), which is
 * the difference between a parser that handles the cases its author thought of and one that handles the files it will
 * actually be given.
 *
 * The three scalar forms in those files are plain (`- A`), single-quoted (`- '''`, where `''` is an apostrophe) and
 * double-quoted with the usual backslash escapes (`- "\\"`, `"é"`).
 */
object PackDictionary {
    /** The characters, in order, or an empty list when the file has no dictionary. */
    fun fromYaml(yaml: String): List<String> {
        val lines = yaml.replace("\r\n", "\n").split('\n')
        val key = lines.indexOfFirst { it.trim(' ', '\t') == "character_dict:" }
        if (key < 0) return emptyList()
        val keyIndent = indentOf(lines[key])
        val out = ArrayList<String>()
        for (index in key + 1 until lines.size) {
            val line = lines[index]
            // Only ASCII spaces are YAML's own whitespace: the Chinese dictionary's first character is U+3000, an
            // ideographic space, which Kotlin's `isWhitespace` would treat as indentation and swallow.
            if (line.all { it == ' ' || it == '\t' }) continue
            val indent = indentOf(line)
            val body = line.substring(indent)
            // The list ends at the first line that is neither one of its `- ` entries nor indented under it.
            if (indent < keyIndent || (indent == keyIndent && !body.startsWith("- ") && body != "-")) break
            if (!body.startsWith("-")) break
            out.add(scalar(body.removePrefix("-").removePrefix(" ")))
        }
        return out
    }

    private fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' && it != '\t' }.let {
        if (it <
            0
        )
            line.length
        else
            it
    }

    private fun scalar(raw: String): String {
        val text = raw.trimEnd('\r')
        return when {
            text.startsWith("'") -> singleQuoted(text)
            text.startsWith("\"") -> doubleQuoted(text)
            else -> text.trimEnd(' ', '\t')
        }
    }

    private fun singleQuoted(text: String): String {
        val out = StringBuilder()
        var i = 1
        while (i < text.length) {
            val c = text[i]
            if (c == '\'') {
                if (i + 1 < text.length && text[i + 1] == '\'') {
                    out.append('\'')
                    i += 2
                    continue
                }
                break
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun doubleQuoted(text: String): String {
        val out = StringBuilder()
        var i = 1
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    break
                }

                c == '\\' && i + 1 < text.length -> {
                    val next = text[i + 1]
                    i += 2
                    when (next) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        '0' -> out.append('\u0000')
                        'x' -> i = hex(text, i, 2, out)
                        'u' -> i = hex(text, i, 4, out)
                        'U' -> i = hex(text, i, 8, out)
                        else -> out.append(next)
                    }
                }

                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun hex(text: String, start: Int, digits: Int, out: StringBuilder): Int {
        val end = (start + digits).coerceAtMost(text.length)
        val code = text.substring(start, end).toIntOrNull(HEX)
        // A value beyond Unicode (`\U00110000`) is dropped rather than thrown: appendCodePoint would end the whole read.
        if (code != null && Character.isValidCodePoint(code)) out.appendCodePoint(code)
        return end
    }

    private const val HEX = 16
}
