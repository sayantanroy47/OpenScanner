// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import java.math.BigDecimal

/**
 * An argument of an Acrobat call in a field's script: a string, a number, a boolean or an array of those (M4 4.1, FR-FRM-004).
 * Numbers keep their literal text, so `2` and `0.10` are read exactly as the form wrote them.
 */
sealed interface AcrobatArg {
    data class Text(val value: String) : AcrobatArg

    data class Num(val literal: String) : AcrobatArg {
        val decimal: BigDecimal? get() = runCatching { BigDecimal(literal) }.getOrNull()
    }

    data class Flag(val value: Boolean) : AcrobatArg

    data class Items(val values: List<AcrobatArg>) : AcrobatArg
}

/**
 * One call in a script: the `AF*` function it names, its arguments, and whether its result is assigned to `event.value` (which is
 * how a script hands a formatted value back). Only the forms the app runs are parsed; see [AcrobatScript.parse].
 */
data class AcrobatCall(val function: String, val args: List<AcrobatArg>, val assignsValue: Boolean = false) {
    /** The string argument at [index], or [default] when the call has fewer arguments or the argument is not a string. */
    fun text(index: Int, default: String = ""): String = (args.getOrNull(index) as? AcrobatArg.Text)?.value ?: default

    /** The integer argument at [index], truncated, or [default] when the argument is missing or not a number. */
    fun int(index: Int, default: Int): Int {
        val number = (args.getOrNull(index) as? AcrobatArg.Num)?.decimal ?: return default
        return number.toInt()
    }

    /** The boolean argument at [index], or [default] when the argument is missing or not a boolean. */
    fun flag(index: Int, default: Boolean): Boolean = (args.getOrNull(index) as? AcrobatArg.Flag)?.value ?: default

    /** The array of strings at [index], or an empty list when the argument is missing or not an array of strings. */
    fun texts(index: Int): List<String> {
        val items = (args.getOrNull(index) as? AcrobatArg.Items)?.values ?: return emptyList()
        return items.mapNotNull { (it as? AcrobatArg.Text)?.value }
    }
}

/**
 * The Acrobat JavaScript subset the app reads (M4 4.1, FR-FRM-004). No JavaScript engine runs: a script is read as a list of calls to
 * the `AF*` functions with literal arguments, and anything else makes the whole script unsupported, so it is never run.
 *
 * Accepted: statements separated by `;` or line breaks, each either `AFName(args);` or `event.value = AFName(args);`, where an argument is
 * a string in single or double quotes, a number, `true`, `false`, `new Array(args)` or `[args]`. `//` and block comments are ignored.
 * Anything else (variables, `if`, `this.getField`, arithmetic, function bodies) is outside the subset.
 */
object AcrobatScript {
    /** The calls of [source], in order, or null when the script uses anything outside the subset or is not a call at all. */
    fun parse(source: String): List<AcrobatCall>? {
        val tokens = tokenize(source) ?: return null
        val parser = Parser(tokens)
        val calls = ArrayList<AcrobatCall>()
        while (!parser.atEnd()) {
            if (parser.eatSemicolon()) continue
            calls += parser.statement() ?: return null
        }
        return calls.takeIf { it.isNotEmpty() }
    }

    private sealed interface Token {
        data class Word(val text: String) : Token

        data class Str(val value: String) : Token

        data class Num(val literal: String) : Token

        data class Punct(val symbol: Char) : Token
    }

    private class Parser(private val tokens: List<Token>) {
        private var at = 0

        fun atEnd(): Boolean = at >= tokens.size

        fun eatSemicolon(): Boolean {
            if (tokens.getOrNull(at) == Token.Punct(';')) {
                at++
                return true
            }
            return false
        }

        /** One statement: an optional `event.value =` followed by a call. Null when the statement is outside the subset. */
        fun statement(): AcrobatCall? {
            var assigns = false
            if (peekWord("event") && tokens.getOrNull(at + 1) == Token.Punct('.')) {
                val target = tokens.getOrNull(at + 2) as? Token.Word ?: return null
                if (target.text != "value" || tokens.getOrNull(at + 3) != Token.Punct('=')) return null
                at += 4
                assigns = true
            }
            val name = tokens.getOrNull(at) as? Token.Word ?: return null
            if (!name.text.startsWith("AF")) return null
            at++
            if (tokens.getOrNull(at) != Token.Punct('(')) return null
            at++
            val args = arguments(')') ?: return null
            if (!eatEnd()) return null
            return AcrobatCall(function = name.text, args = args, assignsValue = assigns)
        }

        /** Arguments up to [close]; each is an expression of the subset. Null when one is not. */
        private fun arguments(close: Char): List<AcrobatArg>? {
            val values = ArrayList<AcrobatArg>()
            if (tokens.getOrNull(at) == Token.Punct(close)) {
                at++
                return values
            }
            while (true) {
                values += expression() ?: return null
                val next = tokens.getOrNull(at) ?: return null
                at++
                if (next == Token.Punct(close)) return values
                if (next != Token.Punct(',')) return null
            }
        }

        private fun expression(): AcrobatArg? {
            val token = tokens.getOrNull(at) ?: return null
            return when (token) {
                is Token.Str -> {
                    at++
                    AcrobatArg.Text(token.value)
                }

                is Token.Num -> {
                    at++
                    AcrobatArg.Num(token.literal)
                }

                is Token.Punct -> {
                    if (token.symbol != '[') return null
                    at++
                    AcrobatArg.Items(arguments(']') ?: return null)
                }

                is Token.Word -> {
                    when (token.text) {
                        "true" -> {
                            at++
                            AcrobatArg.Flag(true)
                        }

                        "false" -> {
                            at++
                            AcrobatArg.Flag(false)
                        }

                        "new" -> {
                            if (tokens.getOrNull(at + 1) != Token.Word("Array")) return null
                            if (tokens.getOrNull(at + 2) != Token.Punct('(')) return null
                            at += 3
                            AcrobatArg.Items(arguments(')') ?: return null)
                        }

                        else -> {
                            null
                        }
                    }
                }
            }
        }

        /** A call ends at a semicolon, at the end of the script, or where the next statement starts (a line break without one). */
        private fun eatEnd(): Boolean {
            if (atEnd()) return true
            if (tokens[at] == Token.Punct(';')) {
                at++
                return true
            }
            return tokens[at] is Token.Word
        }

        private fun peekWord(text: String): Boolean = tokens.getOrNull(at) == Token.Word(text)
    }

    /** Splits [source] into tokens, or returns null on a character or string the subset never contains. */
    private fun tokenize(source: String): List<Token>? {
        val out = ArrayList<Token>()
        var i = 0
        val text = source
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> {
                    i++
                }

                c == '/' && text.getOrNull(i + 1) == '/' -> {
                    while (i < text.length && text[i] != '\n') i++
                }

                c == '/' && text.getOrNull(i + 1) == '*' -> {
                    val end = text.indexOf("*/", i + 2)
                    if (end < 0) return null
                    i = end + 2
                }

                c == '"' || c == '\'' -> {
                    val (value, next) = string(text, i) ?: return null
                    out += Token.Str(value)
                    i = next
                }

                c.isDigit() || (c == '-' && text.getOrNull(i + 1)?.isDigit() == true && startsValue(out)) -> {
                    val start = i
                    if (c == '-') i++
                    while (i < text.length && text[i].isDigit()) i++
                    if (i < text.length && text[i] == '.') {
                        i++
                        if (i >= text.length || !text[i].isDigit()) return null
                        while (i < text.length && text[i].isDigit()) i++
                    }
                    out += Token.Num(text.substring(start, i))
                }

                c.isLetter() || c == '_' || c == '$' -> {
                    val start = i
                    while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '$')) i++
                    out += Token.Word(text.substring(start, i))
                }

                c in "();,=[].]" -> {
                    out += Token.Punct(c)
                    i++
                }

                else -> {
                    return null
                }
            }
        }
        return out
    }

    /** True where a value may start: after an open bracket, a comma, an equals sign or the start of the script. */
    private fun startsValue(out: List<Token>): Boolean {
        val last = out.lastOrNull() ?: return true
        return last == Token.Punct('(') || last == Token.Punct(',') || last == Token.Punct('[') || last == Token.Punct('=')
    }

    /** The string literal starting at [start] (its quote), and the index after it. Null when it is not closed. */
    private fun string(text: String, start: Int): Pair<String, Int>? {
        val quote = text[start]
        val out = StringBuilder()
        var i = start + 1
        while (i < text.length) {
            val c = text[i]
            if (c == quote) return out.toString() to i + 1
            if (c == '\\' && i + 1 < text.length) {
                // `\uXXXX` and `\xHH` name a character by its code, as a script writes a currency sign or a non-ASCII letter.
                val digits = when (text[i + 1]) {
                    'u' -> 4
                    'x' -> 2
                    else -> 0
                }
                val code = if (digits > 0 && i + 2 + digits <= text.length) text.substring(i + 2, i + 2 + digits) else null
                if (code != null && code.all { it.digitToIntOrNull(16) != null }) {
                    out.append(code.toInt(16).toChar())
                    i += 2 + digits
                    continue
                }
                out.append(
                    when (val escaped = text[i + 1]) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        else -> escaped
                    },
                )
                i += 2
                continue
            }
            if (c == '\n') return null
            out.append(c)
            i++
        }
        return null
    }
}

/**
 * The result of running a script (M4 4.1). [Ran] carries what the call produced; [Unsupported] means the script was not run because it
 * is outside the subset or names no function the app runs. An unsupported script leaves the value as it is.
 */
sealed interface ScriptOutcome<out T> {
    data class Ran<out T>(val value: T) : ScriptOutcome<T>

    data object Unsupported : ScriptOutcome<Nothing>
}

/** The value a script produced, or [default] when the script was not run. */
fun <T> ScriptOutcome<T>.valueOr(default: T): T = when (this) {
    is ScriptOutcome.Ran -> value
    ScriptOutcome.Unsupported -> default
}
