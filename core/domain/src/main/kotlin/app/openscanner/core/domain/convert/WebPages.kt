// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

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

/** A web page as the conversion reads it: its HTML as text, and the bytes of each picture it names, by the `src` it gives. */
class WebPage(
    val html: String,
    val pictures: Map<String, ByteArray>,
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
        for (src in pictureSources(html).take(limits.maxPictures)) {
            val absolute = runCatching { base.resolve(src).toString() }.getOrNull() ?: continue
            if (!absolute.startsWith("https://", ignoreCase = true)) continue
            // A picture comes from the page's own site or not at all: a page must not make the person's phone fetch from
            // another host without the person saying so. The check is made again on where the picture was finally read from.
            if (!isSameSite(pageHost, absolute)) continue
            val picture = transport.get(absolute, PICTURE_ACCEPT, limits.maxPictureBytes)
            if (picture is WebReply.Ok &&
                picture.contentType.lowercase().startsWith("image/") &&
                isSameSite(pageHost, picture.finalUrl ?: absolute)
            ) {
                pictures[src] = picture.body
            }
        }
        return WebPage(html, pictures)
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
 * The registrable domain of [host]: the part a site owns, which is its last two labels, or three where the second-level
 * label is one of the common ones under a country code (`shop.example.co.uk` is `example.co.uk`). An address is its own
 * domain.
 *
 * This stands in for the public-suffix list, which the app does not carry. A rarer multi-label suffix is read as one
 * site's, so the check is a little wider there, never narrower than the page's own domain.
 */
private fun registrableDomain(host: String): String {
    val labels = host.split('.')
    if (labels.size <= 2 || host.all { it.isDigit() || it == '.' } || ':' in host) return host
    val countrySecondLevel = labels.last().length == 2 && labels[labels.size - 2] in SECOND_LEVEL_LABELS
    return labels.takeLast(if (countrySecondLevel) 3 else 2).joinToString(".")
}

/** Second-level labels that sit under a country code, as in `example.co.uk` or `example.com.au`. */
private val SECOND_LEVEL_LABELS = setOf("ac", "co", "com", "edu", "gov", "ltd", "net", "nic", "org", "plc", "sch")

/**
 * The `src` of each `<img>` in [html], in order, with the entity for `&` decoded. A `data:` picture is not listed: it is already in the
 * page, and needs no fetch.
 */
internal fun pictureSources(html: String): List<String> = IMAGE.findAll(html)
    .map { it.groupValues[1].replace("&amp;", "&") }
    .filterNot { it.startsWith("data:", ignoreCase = true) }
    .distinct()
    .toList()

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

private val IMAGE = Regex("""(?i)<img\b[^>]*?\bsrc\s*=\s*["']([^"']+)["']""")
private val CONTENT_TYPE_CHARSET = Regex("""(?i)charset\s*=\s*["']?([A-Za-z0-9._-]+)""")
private val META_CHARSET = Regex("""(?i)<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9._-]+)""")
private const val META_SCAN_BYTES = 4096
