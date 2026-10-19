// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import java.io.File

/**
 * One file the phone offers to the computer (FR-SND-016).
 *
 * @param title what the list page shows: the document's name, as the person sees it in the library.
 * @param fileName the name the browser saves it under, extension included.
 * @param sizeLabel the file's size as the phone formats it for the person's language ("1.2 MB").
 */
class LanOffer(
    val title: String,
    val fileName: String,
    val mimeType: String,
    val file: File,
    val sizeLabel: String,
)

/**
 * The words of the two pages the computer's browser shows, in the person's language (FR-SND-016).
 *
 * They come from the transfer feature's string resources: `core:security` holds no user-visible text of its own. Every one is
 * HTML-escaped when it is written into a page.
 *
 * @param language the page's `lang`, a BCP 47 tag such as `en` or `de-DE`.
 */
class LanPageStrings(
    val language: String,
    val pageTitle: String,
    val loginHeading: String,
    val loginHint: String,
    val pinLabel: String,
    val signIn: String,
    val wrongPin: String,
    val filesHeading: String,
    val download: String,
    val signOut: String,
    val signedOut: String,
    val nothingOffered: String,
)

/**
 * The HTML the server answers with (FR-SND-016): a PIN form and a list of the offered files.
 *
 * Both pages are self-contained, with their style inline and no script, image, font or link to anywhere else, so a page served on
 * the local network asks the computer for nothing more. Every piece of text, the caller's and the document titles alike, goes
 * through [escape], so a document called `<script>` is shown as those characters and never run.
 */
internal object LanPages {
    /** The Content-Security-Policy every page is sent with: nothing but its own inline style and a form posting back to itself. */
    const val CONTENT_SECURITY_POLICY: String =
        "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"

    fun login(strings: LanPageStrings, wrongPin: Boolean, signedOut: Boolean): String = page(strings) {
        append("<h1>").append(escape(strings.loginHeading)).append("</h1>")
        append("<p>").append(escape(strings.loginHint)).append("</p>")
        if (wrongPin) append("<p class=\"note\" role=\"alert\">").append(escape(strings.wrongPin)).append("</p>")
        if (signedOut) append("<p class=\"note\" role=\"status\">").append(escape(strings.signedOut)).append("</p>")
        append("<form method=\"post\" action=\"/login\">")
        append("<label for=\"pin\">").append(escape(strings.pinLabel)).append("</label>")
        append(
            "<input id=\"pin\" name=\"pin\" inputmode=\"numeric\" pattern=\"[0-9]{6}\" maxlength=\"6\" " +
                "autocomplete=\"one-time-code\" required autofocus>",
        )
        append("<button type=\"submit\">").append(escape(strings.signIn)).append("</button>")
        append("</form>")
    }

    /** The list page. [offers] pairs each file's download token with the file. */
    fun list(strings: LanPageStrings, offers: List<Pair<String, LanOffer>>): String = page(strings) {
        append("<h1>").append(escape(strings.filesHeading)).append("</h1>")
        if (offers.isEmpty()) {
            append("<p>").append(escape(strings.nothingOffered)).append("</p>")
        } else {
            append("<ul>")
            offers.forEach { (token, offer) ->
                append("<li><span class=\"name\">").append(escape(offer.title)).append("</span>")
                append("<span class=\"size\">").append(escape(offer.sizeLabel)).append("</span>")
                // The token is the server's own hex, never a name, so the link cannot carry anything the person typed.
                append("<a href=\"/files/").append(token).append("\" download>").append(escape(strings.download)).append("</a></li>")
            }
            append("</ul>")
        }
        append("<p><a class=\"quiet\" href=\"/logout\">").append(escape(strings.signOut)).append("</a></p>")
    }

    /** A page with only a heading, for an error the browser should show in words rather than as a bare status. */
    fun message(strings: LanPageStrings, text: String): String = page(strings) {
        append("<h1>").append(escape(text)).append("</h1>")
    }

    private fun page(strings: LanPageStrings, body: StringBuilder.() -> Unit): String {
        val out = StringBuilder()
        out.append("<!doctype html><html lang=\"").append(escape(strings.language)).append("\"><head><meta charset=\"utf-8\">")
        out.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        out.append("<meta name=\"referrer\" content=\"no-referrer\">")
        out.append("<title>").append(escape(strings.pageTitle)).append("</title><style>").append(STYLE).append("</style></head>")
        out.append("<body><main>")
        out.body()
        out.append("</main></body></html>")
        return out.toString()
    }

    /** Escapes the five characters that can change the meaning of HTML text or of a quoted attribute. */
    fun escape(text: String): String {
        val out = StringBuilder(text.length + ESCAPE_SLACK)
        text.forEach { c ->
            when (c) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /**
     * The `Content-Disposition` for a download: `attachment`, a plain ASCII `filename` for old browsers and the exact name as an RFC
     * 5987 `filename*`, so "Lease – März.pdf" arrives with its dash and its umlaut. Path separators and control characters are
     * replaced first, so a name can never point the browser at a folder.
     */
    fun contentDisposition(fileName: String): String {
        val safe = fileName
            .map { c -> if (c == '/' || c == '\\' || c.code < SPACE || c.code == DELETE) '_' else c }
            .joinToString("")
            .trim()
            .ifEmpty { "download" }
        val ascii = safe.map { c -> if (c.code in SPACE until DELETE && c != '"' && c != '\\' && c != '%') c else '_' }.joinToString("")
        return "attachment; filename=\"$ascii\"; filename*=UTF-8''${rfc5987(safe)}"
    }

    private fun rfc5987(text: String): String {
        val out = StringBuilder()
        text.toByteArray(Charsets.UTF_8).forEach { byte ->
            val b = byte.toInt() and 0xFF
            val c = b.toChar()
            if (b < ASCII_LIMIT && (c.isLetterOrDigit() || c in ATTR_CHARS)) {
                out.append(c)
            } else {
                out.append('%').append(HEX_DIGITS[b shr 4]).append(HEX_DIGITS[b and 0x0F])
            }
        }
        return out.toString()
    }

    private const val SPACE = 0x20
    private const val DELETE = 0x7F
    private const val ASCII_LIMIT = 0x80
    private const val ESCAPE_SLACK = 16
    private const val HEX_DIGITS = "0123456789ABCDEF"

    /** RFC 5987 `attr-char` beyond letters and digits. */
    private const val ATTR_CHARS = "!#$&+-.^_`|~"

    /** Quiet, readable, and in the system's own fonts: the page names no font and loads nothing. */
    private const val STYLE =
        "body{margin:0;font:16px/1.5 system-ui,sans-serif;background:#f6f4ef;color:#1d1b18}" +
            "main{max-width:36rem;margin:0 auto;padding:2rem 1rem}" +
            "h1{font-size:1.5rem;font-weight:600;margin:0 0 1rem}" +
            "form{display:flex;flex-direction:column;gap:.75rem;max-width:16rem}" +
            "input{font:inherit;font-size:1.75rem;letter-spacing:.3em;padding:.5rem .75rem;border:1px solid #b8b2a7;" +
            "border-radius:.75rem;background:#fff}" +
            "button,a[download]{font:inherit;padding:.6rem 1rem;border:0;border-radius:.75rem;background:#1d1b18;color:#f6f4ef;" +
            "text-decoration:none;cursor:pointer;min-height:44px;box-sizing:border-box;display:inline-flex;align-items:center}" +
            "ul{list-style:none;padding:0;margin:0}" +
            "li{display:flex;align-items:center;gap:1rem;padding:.75rem 0;border-bottom:1px solid #e2ddd3}" +
            ".name{flex:1;overflow-wrap:anywhere}.size{color:#6b655c;white-space:nowrap}" +
            ".note{color:#8a3b12}.quiet{color:#6b655c}" +
            "@media (prefers-color-scheme:dark){body{background:#151412;color:#ece8e1}" +
            "input{background:#22201d;color:#ece8e1;border-color:#4a463f}" +
            "button,a[download]{background:#ece8e1;color:#151412}li{border-color:#2e2b27}" +
            ".size,.quiet{color:#a39d93}.note{color:#f0a070}}"
}
