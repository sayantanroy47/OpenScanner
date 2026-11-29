// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import app.openscanner.core.model.findAllIn
import app.openscanner.core.model.replaceEach

/**
 * HTML, turned into styled text by the platform's `Html` reader (FR-CNV-011), with the styling the reader does not give a document
 * (FR-CNV-011).
 *
 * The platform reader does headings, lists, emphasis, links and line breaks. Two things are prepared first: the `<body>` alone is read,
 * so a `<head>` with its title and styles is not printed, and `<script>` and `<style>` are removed. A `<pre>` block is rewritten into
 * monospace lines with its breaks and spaces kept, because the platform reader would otherwise collapse it into one paragraph. Images are
 * looked up through [PictureLookup]; an inline `data:` image is decoded here, so an HTML file with its pictures inside it works without
 * any other file.
 */
object HtmlFlow {
    /** The text of [html], with the pictures [pictures] knows placed where the document puts them. */
    fun toSpans(html: String, pictures: PictureLookup = PictureLookup.NONE): Spanned {
        val prepared = preformatted(withoutHidden(bodyOf(html)))
        val getter = Html.ImageGetter { source -> pictureFor(source, pictures) ?: FlowPicture.missing() }
        val spanned = Html.fromHtml(prepared, Html.FROM_HTML_MODE_LEGACY, getter, null)
        return trimmedEnd(withoutMissingPictures(spanned))
    }

    /** The text of an HTML document in [bytes]: the charset its `<meta>` names, or the one the bytes are. */
    fun decode(bytes: ByteArray): String {
        val head = String(bytes, 0, minOf(bytes.size, META_SCAN_BYTES), Charsets.ISO_8859_1)
        val declared = META_CHARSET.find(head)?.groupValues?.get(1)
        val charset = declared?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() }
        return if (charset != null) String(bytes, charset) else TextDecoding.decode(bytes)
    }

    /** A picture the document names: an inline `data:` picture, or one the [pictures] lookup knows. */
    private fun pictureFor(source: String, pictures: PictureLookup): FlowPicture? =
        pictureFromDataUri(source.trim(), MAX_PICTURE_WIDTH_PT, MAX_PICTURE_HEIGHT_PT) ?: pictures.picture(source)

    /**
     * The text of the first heading (`<h1>` to `<h6>`) in [html] that has any text, with its tags and entities resolved; null when the
     * document has none. This is the title of a chapter that its book does not name in its contents (FR-CNV-011).
     */
    fun firstHeading(html: String): String? {
        for (match in HEADING.findAllIn(bodyOf(html))) {
            val text = Html.fromHtml(match.groupValues[1], Html.FROM_HTML_MODE_LEGACY).toString().replace(WHITESPACE, " ").trim()
            if (text.isNotEmpty()) return text
        }
        return null
    }

    /** The content of `<body>`, or the whole document when it has none. */
    internal fun bodyOf(html: String): String =
        BODY.find(html)?.groupValues?.get(1) ?: html

    private fun withoutHidden(html: String): String =
        HIDDEN.fold(html) { text, pattern -> text.replace(pattern, "") }

    /** Each `<pre>` block as monospace lines: its line breaks become `<br>` and its spaces stay put. */
    internal fun preformatted(html: String): String = PRE.replaceEach(html) { match ->
        val content = match.groupValues[1]
            .replace(TAG, "")
            .replace("\r\n", "\n")
            .replace('\n', '\u0001')
            .replace(" ", "&#160;")
            .replace("\u0001", "<br>")
        "<p><font face=\"monospace\">$content</font></p>"
    }

    /**
     * Takes out each picture the lookup does not hold, with the character that stands for it. The platform reader keeps a slot for every
     * image it meets, so an unknown one is removed here: it is left out quietly, as the document's text around it is.
     */
    private fun withoutMissingPictures(text: Spanned): Spanned {
        val out = SpannableStringBuilder(text)
        for (image in out.getSpans(0, out.length, ImageSpan::class.java)) {
            val picture = image.drawable as? FlowPicture ?: continue
            if (!picture.isMissing) continue
            val start = out.getSpanStart(image)
            val end = out.getSpanEnd(image)
            out.removeSpan(image)
            out.delete(start, end)
        }
        return out
    }

    private fun trimmedEnd(text: Spanned): Spanned {
        val out = SpannableStringBuilder(text)
        while (out.isNotEmpty() && out[out.length - 1].isWhitespace()) out.delete(out.length - 1, out.length)
        return out
    }

    private val BODY = Regex("""(?is)<body\b[^>]*>(.*)</body\s*>""")
    private val HIDDEN = listOf(
        Regex("""(?is)<head\b[^>]*>.*?</head\s*>"""),
        Regex("""(?is)<script\b[^>]*>.*?</script\s*>"""),
        Regex("""(?is)<style\b[^>]*>.*?</style\s*>"""),
    )
    private val PRE = Regex("""(?is)<pre\b[^>]*>(.*?)</pre\s*>""")
    private val HEADING = Regex("""(?is)<h[1-6]\b[^>]*>(.*?)</h[1-6]\s*>""")
    private val WHITESPACE = Regex("""\s+""")
    private val TAG = Regex("""(?s)<[^>]+>""")
    private val META_CHARSET = Regex("""(?i)<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9._-]+)""")
    private const val META_SCAN_BYTES = 4096
    private const val MAX_PICTURE_WIDTH_PT = 480
    private const val MAX_PICTURE_HEIGHT_PT = 600
}
