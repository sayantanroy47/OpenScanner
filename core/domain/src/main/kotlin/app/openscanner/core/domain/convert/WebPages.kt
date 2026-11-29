// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.common.PublicSuffixes
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.flow.TextDecoding
import java.net.URI
import java.nio.charset.Charset
import kotlin.math.min

/** The answer to one request made by [WebTransport]. */
sealed interface WebReply {
    /**
     * The reply's body and the content type the server named for it (empty when it named none), and the address it was finally
     * read from, after any redirect (null when the transport did not follow one).
     */
    class Ok(val body: ByteArray, val contentType: String, val finalUrl: String? = null) : WebReply

    /** The request was not sent, because the person's approval did not cover it. */
    data object Refused : WebReply

    /** The request was sent and failed: a status other than success, a connection that dropped, or a reply over the limit. */
    class Failed(val reason: String) : WebReply
}

/**
 * One GET request, made by whatever sends network requests in the app. In the app it is [EgressWebTransport], which goes through
 * `EgressClient` and so reaches the egress log; a test supplies its own.
 */
interface WebTransport {
    /** Fetches [url], asking for [accept], and reads at most [maxBytes] of the reply. */
    suspend fun get(url: String, accept: String, maxBytes: Int): WebReply
}

/**
 * A web page as the conversion reads it: its HTML as text, and the bytes of each picture it names.
 *
 * A picture is keyed by the name the [html] gives it: each fetched picture is written into [html] as `openscanner-picture-N`, in place of
 * the address it was fetched from or its placeholder (A5-013). A lazy-loaded picture (its real address was in `data-src` or `srcset`)
 * is therefore named by the same key as any other.
 *
 * [picturesSkipped] is how many pictures the page names on another site, which were not fetched, so the person can be told (A5-013).
 */
class WebPage(
    val html: String,
    val pictures: Map<String, ByteArray>,
    val picturesSkipped: Int = 0,
)

/** How much a web import will fetch. A page that needs more than this is a page the import does not make a PDF of. */
data class WebLimits(
    val maxPageBytes: Int = 2 * MEBIBYTE,
    val maxPictures: Int = 24,
    val maxPictureBytes: Int = 4 * MEBIBYTE,
) {
    private companion object {
        const val MEBIBYTE = 1024 * 1024
    }
}

/**
 * Fetches a web page for a PDF (FR-CNV-011): the page itself, then each picture it names, within [WebLimits].
 *
 * Only `https` is fetched, and a picture is fetched only from `https` too, so a page cannot pull a file from a plain address. A relative
 * picture is resolved against the page's own address. A picture that fails or is not a picture is left out rather than failing the page,
 * because a page with one broken image is still the page.
 */
class WebPages(
    private val transport: WebTransport,
    private val limits: WebLimits = WebLimits(),
) {
    /** The page at [address]. Throws [ConversionException] when the page itself cannot be had. */
    suspend fun fetch(address: String): WebPage {
        val url = address.trim()
        if (!url.startsWith("https://", ignoreCase = true)) throw ConversionException(ConversionFailure.WEB_UNAVAILABLE)
        val reply = when (val answer = transport.get(url, PAGE_ACCEPT, limits.maxPageBytes)) {
            is WebReply.Ok -> answer
            WebReply.Refused -> throw ConversionException(ConversionFailure.WEB_REFUSED)
            is WebReply.Failed -> throw ConversionException(ConversionFailure.WEB_UNAVAILABLE)
        }
        // The page is the one it ended up at after any redirect: its pictures are the pictures of that site, and a relative one
        // resolves against it.
        val pageAddress = reply.finalUrl ?: url
        val html = decodeHtml(reply.body, reply.contentType)
        val base = runCatching { URI(pageAddress) }.getOrElse { throw ConversionException(ConversionFailure.WEB_UNAVAILABLE, it) }
        val pageHost = hostOf(pageAddress)
        val pictures = LinkedHashMap<String, ByteArray>()
        // Each address is fetched once, whichever tags name it; its key is the one the rewritten page uses for it.
        val keys = HashMap<String, String?>()
        var fetches = 0
        var skipped = 0
        val rewritten = StringBuilder()
        var last = 0
        for (tag in pictureTags(html)) {
            rewritten.append(html, last, tag.range.first)
            last = tag.range.last + 1
            // The best candidate is the largest one on the page's own site that can be had (A5-013): a srcset's largest entry first,
            // then the lazy-load attributes, then the plain src.
            var chosen: String? = null
            var offSite = false
            for (candidate in tag.candidates) {
                val absolute = runCatching { base.resolve(candidate).toString() }.getOrNull() ?: continue
                if (!absolute.startsWith("https://", ignoreCase = true)) continue
                // A picture comes from the page's own site or not at all: a page must not make the person's phone fetch from
                // another host without the person saying so. The check is made again on where the picture was finally read from.
                if (!isSameSite(pageHost, absolute)) {
                    offSite = true
                    continue
                }
                if (!keys.containsKey(absolute)) {
                    keys[absolute] = null
                    if (fetches < limits.maxPictures) {
                        fetches++
                        val picture = transport.get(absolute, PICTURE_ACCEPT, limits.maxPictureBytes)
                        if (picture is WebReply.Ok &&
                            picture.contentType.lowercase().startsWith("image/") &&
                            isSameSite(pageHost, picture.finalUrl ?: absolute)
                        ) {
                            val key = "$PICTURE_KEY_PREFIX${pictures.size + 1}"
                            pictures[key] = picture.body
                            keys[absolute] = key
                        }
                    }
                }
                chosen = keys[absolute] ?: continue
                break
            }
            if (chosen == null && offSite) skipped++
            rewritten.append(if (chosen != null) tag.rewrite(chosen) else tag.text)
        }
        rewritten.append(html, last, html.length)
        return WebPage(rewritten.toString(), pictures, skipped)
    }

    private companion object {
        const val PAGE_ACCEPT = "text/html, application/xhtml+xml;q=0.9, */*;q=0.1"
        const val PICTURE_ACCEPT = "image/*"
    }
}

/** The host a web address names, lower-cased, or null when it names none. */
private fun hostOf(address: String): String? = runCatching { URI(address).host }.getOrNull()?.lowercase()

/** Whether [address] is on the same site as the page's [pageHost]: the same registrable domain, as `cdn.example.org` is to `example.org`. */
private fun isSameSite(pageHost: String?, address: String): Boolean {
    val host = hostOf(address) ?: return false
    return pageHost != null && registrableDomain(host) == registrableDomain(pageHost)
}

/**
 * The registrable domain of [host]: the part a site owns (`example.co.uk` for `shop.example.co.uk`). Read from the Public Suffix List
 * when the app carries it, and from the shared stand-in until then ([PublicSuffixes], A5b-026). A site under a shared hosting suffix is
 * its own site, so a picture is never fetched from another tenant's site under one.
 */
private fun registrableDomain(host: String): String = PublicSuffixes.registrableDomain(host)

/**
 * One `<img>` tag of a page: where it sits in the page, its text, and the addresses its picture can be had from, best first (A5-013).
 */
internal class PictureTag(
    val range: IntRange,
    val text: String,
    val candidates: List<String>,
    private val alt: String?,
) {
    /** The tag with its picture's address set to [key], which is how the page names the picture it was fetched as. */
    fun rewrite(key: String): String = "<img src=\"$key\"" + (alt?.let { " alt=\"${escapeAttribute(it)}\"" } ?: "") + ">"
}

/**
 * The `<img>` tags of [html], in order. A picture is named by its `srcset` (largest first), then by a lazy-load attribute, then by its
 * `src`; a `data:` picture is already in the page and is not listed as a candidate. Lazy-loaded pictures are common (A5-013): their `src`
 * is a placeholder, and the real address is in `data-src` or `srcset`.
 */
internal fun pictureTags(html: String): List<PictureTag> = IMG_TAG.findAllIn(html).map { match ->
    val attributes = attributesOf(match.value)
    PictureTag(
        range = match.range,
        text = match.value,
        candidates = candidatesOf(attributes),
        alt = attributes["alt"],
    )
}.toList()

private fun attributesOf(tag: String): Map<String, String> {
    val attributes = LinkedHashMap<String, String>()
    for (match in ATTRIBUTE.findAllIn(tag)) {
        val name = match.groupValues[1].lowercase()
        // The value is in double quotes, single quotes or none: whichever group matched.
        val value = (match.groups[2] ?: match.groups[3] ?: match.groups[4])?.value.orEmpty()
        attributes.putIfAbsent(name, value.replace("&amp;", "&"))
    }
    return attributes
}

/** The addresses a picture can be had from, best first, without data URIs and repeats. */
private fun candidatesOf(attributes: Map<String, String>): List<String> {
    val out = ArrayList<String>()
    attributes["srcset"]?.let { out += largestFirst(it) }
    for (name in LAZY_ATTRIBUTES) attributes[name]?.let { out += it }
    attributes["src"]?.let { out += it }
    return out.map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
        .distinct()
}

/**
 * The candidates of a `srcset`, the largest first. A width (`640w`) or a density (`2x`) is the size; an entry with neither counts as 1x.
 * A srcset uses one kind of descriptor, so the two are compared as they are written.
 */
private fun largestFirst(srcset: String): List<String> = srcset.split(',')
    .mapNotNull { entry ->
        val parts = entry.trim().split(Regex("\\s+"))
        val url = parts.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val descriptor = parts.getOrNull(1).orEmpty()
        val size = when {
            descriptor.endsWith("w") || descriptor.endsWith("x") -> descriptor.dropLast(1).toDoubleOrNull() ?: 1.0
            else -> 1.0
        }
        url to size
    }
    .sortedByDescending { it.second }
    .map { it.first }

private fun escapeAttribute(value: String): String = value.replace("&", "&amp;").replace("\"", "&quot;")

/** The text of a page: the charset its content type names, else the one its `<meta>` names, else the one [TextDecoding] finds. */
internal fun decodeHtml(bytes: ByteArray, contentType: String): String {
    val fromHeader = CONTENT_TYPE_CHARSET.find(contentType)?.groupValues?.get(1)
    if (fromHeader != null) {
        runCatching { Charset.forName(fromHeader) }.getOrNull()?.let { return String(bytes, it) }
    }
    val head = String(bytes, 0, min(bytes.size, META_SCAN_BYTES), Charsets.ISO_8859_1)
    val fromMeta = META_CHARSET.find(head)?.groupValues?.get(1)
    if (fromMeta != null) {
        runCatching { Charset.forName(fromMeta) }.getOrNull()?.let { return String(bytes, it) }
    }
    return TextDecoding.decode(bytes)
}

/** An `<img>` start tag, whole. */
private val IMG_TAG = Regex("""(?i)<img\b[^>]*>""")

/** One attribute of a tag: its name, then its value in double quotes, single quotes or none (groups 2, 3 and 4). */
private val ATTRIBUTE = Regex("""(?i)([a-z_:][-a-z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")

/** The lazy-load attributes a page names its real picture by while its `src` is a placeholder. */
private val LAZY_ATTRIBUTES = listOf("data-src", "data-original", "data-lazy-src")

/** The key a fetched picture is given in the rewritten page: the page names it by this, not by the placeholder it had. */
private const val PICTURE_KEY_PREFIX = "openscanner-picture-"
private val CONTENT_TYPE_CHARSET = Regex("""(?i)charset\s*=\s*["']?([A-Za-z0-9._-]+)""")
private val META_CHARSET = Regex("""(?i)<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9._-]+)""")
private const val META_SCAN_BYTES = 4096
