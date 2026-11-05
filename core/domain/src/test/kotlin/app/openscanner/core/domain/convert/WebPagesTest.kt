// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * A web page for a PDF (FR-CNV-011): only https is fetched, a relative picture is resolved against the page, a picture that fails or is not a
 * picture is left out, the limits hold, and the page's own charset is honoured. The transport is a fake, so no request leaves the test.
 */
class WebPagesTest {
    /** Answers from a map of url to reply, and records every url it was asked for in order. */
    private class FakeTransport(private val replies: Map<String, WebReply> = emptyMap()) : WebTransport {
        val requested = mutableListOf<String>()

        override suspend fun get(url: String, accept: String, maxBytes: Int): WebReply {
            requested += url
            return replies[url] ?: WebReply.Failed("no reply for $url")
        }
    }

    private fun page(html: String, contentType: String = "text/html; charset=utf-8"): WebReply.Ok =
        WebReply.Ok(html.toByteArray(Charsets.UTF_8), contentType)

    private fun picture(): WebReply.Ok = WebReply.Ok(byteArrayOf(1, 2, 3), "image/png")

    @Test
    fun the_page_is_fetched_and_its_pictures_are_fetched_from_their_resolved_https_addresses() = runTest {
        val html = """<html><body><img src="pics/a.png"/><img src="https://cdn.example.org/b.jpg"/><p>text</p></body></html>"""
        val transport = FakeTransport(
            mapOf(
                "https://example.org/articles/post" to page(html),
                "https://example.org/articles/pics/a.png" to picture(),
                "https://cdn.example.org/b.jpg" to picture(),
            ),
        )

        val fetched = WebPages(transport).fetch("https://example.org/articles/post")

        assertThat(fetched.html).contains("text")
        // The pictures are kept under the keys the page names them by; the addresses they came from are what was fetched.
        assertThat(fetched.pictures.keys).containsExactly("openscanner-picture-1", "openscanner-picture-2").inOrder()
        assertThat(fetched.html).contains("src=\"openscanner-picture-1\"")
        assertThat(fetched.html).contains("src=\"openscanner-picture-2\"")
        assertThat(transport.requested).containsExactly(
            "https://example.org/articles/post",
            "https://example.org/articles/pics/a.png",
            "https://cdn.example.org/b.jpg",
        ).inOrder()
    }

    @Test
    fun a_plain_http_address_is_refused_before_anything_is_requested() = runTest {
        val transport = FakeTransport()

        val refused = runCatching { WebPages(transport).fetch("http://example.org/page") }.exceptionOrNull()

        assertThat(refused).isInstanceOf(ConversionException::class.java)
        assertThat((refused as ConversionException).failure).isEqualTo(ConversionFailure.WEB_UNAVAILABLE)
        assertThat(transport.requested).isEmpty()
    }

    @Test
    fun a_picture_on_plain_http_is_not_fetched_and_the_page_still_is() = runTest {
        val html = """<body><img src="http://insecure.example.org/x.png"/><p>kept</p></body>"""
        val transport = FakeTransport(mapOf("https://example.org/p" to page(html)))

        val fetched = WebPages(transport).fetch("https://example.org/p")

        assertThat(fetched.pictures).isEmpty()
        assertThat(fetched.html).contains("kept")
        assertThat(transport.requested).containsExactly("https://example.org/p")
    }

    @Test
    fun a_picture_that_fails_or_is_not_a_picture_is_left_out_and_the_page_is_not() = runTest {
        val html = """<body><img src="broken.png"/><img src="text.png"/><img src="good.png"/></body>"""
        val transport = FakeTransport(
            mapOf(
                "https://example.org/p" to page(html),
                "https://example.org/broken.png" to WebReply.Failed("HTTP 404"),
                "https://example.org/text.png" to WebReply.Ok("<html/>".toByteArray(), "text/html"),
                "https://example.org/good.png" to picture(),
            ),
        )

        val fetched = WebPages(transport).fetch("https://example.org/p")

        // Only the good picture is kept, under the key the page now names it by; the two that failed keep their own addresses.
        assertThat(fetched.pictures.keys).containsExactly("openscanner-picture-1")
        assertThat(fetched.pictures.getValue("openscanner-picture-1").toList()).isEqualTo(listOf<Byte>(1, 2, 3))
        assertThat(fetched.html).contains("src=\"broken.png\"")
        assertThat(fetched.html).contains("src=\"text.png\"")
    }

    @Test
    fun a_picture_from_another_site_is_not_fetched_and_the_page_still_is() = runTest {
        val html = """<body><img src="https://tracker.example.net/t.png"/><img src="own.png"/><p>kept</p></body>"""
        val transport = FakeTransport(
            mapOf(
                "https://example.org/p" to page(html),
                "https://example.org/own.png" to picture(),
            ),
        )

        val fetched = WebPages(transport).fetch("https://example.org/p")

        assertThat(fetched.pictures.keys).containsExactly("openscanner-picture-1")
        assertThat(fetched.html).contains("src=\"https://tracker.example.net/t.png\"")
        assertThat(transport.requested).containsExactly("https://example.org/p", "https://example.org/own.png").inOrder()
    }

    @Test
    fun a_picture_on_another_site_under_a_shared_hosting_suffix_is_not_fetched() = runTest {
        // Two people's sites under github.io are two sites: one page cannot fetch from the other's name.
        val html = """<body><img src="https://bob.github.io/t.png"/><img src="own.png"/></body>"""
        val transport = FakeTransport(
            mapOf(
                "https://alice.github.io/p" to page(html),
                "https://alice.github.io/own.png" to picture(),
            ),
        )

        val fetched = WebPages(transport).fetch("https://alice.github.io/p")

        assertThat(fetched.pictures.keys).containsExactly("openscanner-picture-1")
        assertThat(fetched.html).contains("src=\"https://bob.github.io/t.png\"")
        assertThat(transport.requested).containsExactly("https://alice.github.io/p", "https://alice.github.io/own.png").inOrder()
    }

    @Test
    fun a_picture_redirected_to_another_site_is_left_out() = runTest {
        val html = """<body><img src="pic.png"/></body>"""
        val transport = FakeTransport(
            mapOf(
                "https://example.org/p" to page(html),
                "https://example.org/pic.png" to
                    WebReply.Ok(byteArrayOf(1, 2, 3), "image/png", finalUrl = "https://elsewhere.net/x.png"),
            ),
        )

        val fetched = WebPages(transport).fetch("https://example.org/p")

        assertThat(fetched.pictures).isEmpty()
    }

    @Test
    fun a_page_redirected_to_another_site_has_that_site_for_its_pictures() = runTest {
        val html = """<body><img src="a.png"/><img src="https://example.org/b.png"/></body>"""
        val transport = FakeTransport(
            mapOf(
                "https://short.example.org/p" to
                    WebReply.Ok(html.toByteArray(), "text/html", finalUrl = "https://news.example.com/p"),
                "https://news.example.com/a.png" to picture(),
            ),
        )

        val fetched = WebPages(transport).fetch("https://short.example.org/p")

        assertThat(fetched.pictures.keys).containsExactly("openscanner-picture-1")
        assertThat(transport.requested).doesNotContain("https://example.org/b.png")
    }

    @Test
    fun a_data_picture_is_already_in_the_page_and_is_not_fetched() = runTest {
        val html = """<body><img src="data:image/png;base64,AAAA"/></body>"""
        val transport = FakeTransport(mapOf("https://example.org/p" to page(html)))

        WebPages(transport).fetch("https://example.org/p")

        assertThat(transport.requested).containsExactly("https://example.org/p")
    }

    @Test
    fun no_more_pictures_than_the_limit_are_fetched() = runTest {
        val html = (1..10).joinToString("") { """<img src="p$it.png"/>""" }.let { "<body>$it</body>" }
        val replies = mutableMapOf<String, WebReply>("https://example.org/p" to page(html))
        (1..10).forEach { replies["https://example.org/p$it.png"] = picture() }
        val transport = FakeTransport(replies)

        val fetched = WebPages(transport, WebLimits(maxPictures = 3)).fetch("https://example.org/p")

        assertThat(fetched.pictures.keys)
            .containsExactly("openscanner-picture-1", "openscanner-picture-2", "openscanner-picture-3")
            .inOrder()
        // The page, then the first three pictures in the page's order; the rest are never asked for.
        assertThat(transport.requested).containsExactly(
            "https://example.org/p",
            "https://example.org/p1.png",
            "https://example.org/p2.png",
            "https://example.org/p3.png",
        ).inOrder()
    }

    @Test
    fun a_repeated_picture_is_fetched_once() = runTest {
        val html = """<body><img src="same.png"/><img src="same.png"/></body>"""
        val transport = FakeTransport(
            mapOf("https://example.org/p" to page(html), "https://example.org/same.png" to picture()),
        )

        WebPages(transport).fetch("https://example.org/p")

        assertThat(transport.requested.count { it == "https://example.org/same.png" }).isEqualTo(1)
    }

    @Test
    fun a_refused_page_is_reported_as_refused() = runTest {
        val transport = FakeTransport(mapOf("https://example.org/p" to WebReply.Refused))

        val refused = runCatching { WebPages(transport).fetch("https://example.org/p") }.exceptionOrNull() as ConversionException

        assertThat(refused.failure).isEqualTo(ConversionFailure.WEB_REFUSED)
    }

    @Test
    fun a_page_that_does_not_answer_is_reported_as_unavailable() = runTest {
        val transport = FakeTransport(mapOf("https://example.org/p" to WebReply.Failed("HTTP 500")))

        val failed = runCatching { WebPages(transport).fetch("https://example.org/p") }.exceptionOrNull() as ConversionException

        assertThat(failed.failure).isEqualTo(ConversionFailure.WEB_UNAVAILABLE)
    }

    @Test
    fun the_charset_the_server_names_is_the_one_the_page_is_read_in() = runTest {
        val bytes = "<body>café</body>".toByteArray(Charsets.ISO_8859_1)
        val transport = FakeTransport(
            mapOf("https://example.org/p" to WebReply.Ok(bytes, "text/html; charset=ISO-8859-1")),
        )

        val fetched = WebPages(transport).fetch("https://example.org/p")

        assertThat(fetched.html).contains("café")
    }

    @Test
    fun a_charset_the_page_declares_in_a_meta_tag_is_used_when_the_server_names_none() = runTest {
        val bytes = "<html><head><meta charset=\"windows-1252\"></head><body>café</body></html>".toByteArray(Charsets.ISO_8859_1)
        val transport = FakeTransport(mapOf("https://example.org/p" to WebReply.Ok(bytes, "text/html")))

        val fetched = WebPages(transport).fetch("https://example.org/p")

        assertThat(fetched.html).contains("café")
    }

    @Test
    fun a_picture_tag_lists_its_address_with_the_ampersand_entity_decoded_and_no_data_uri() {
        val tags = pictureTags("""<img src="a.png?x=1&amp;y=2"/><img src="data:image/png;base64,A"/>""")

        assertThat(tags.map { it.candidates }).containsExactly(listOf("a.png?x=1&y=2"), emptyList<String>())
    }

    @Test
    fun a_lazy_picture_names_its_real_address_in_data_src_and_the_largest_srcset_entry_first() {
        val tag = pictureTags(
            """<img src="placeholder.gif" data-src="small.png" srcset="small.png 320w, large.png 1280w">""",
        ).single()

        assertThat(tag.candidates).containsExactly("large.png", "small.png", "placeholder.gif").inOrder()
    }

    @Test
    fun a_lazy_picture_is_fetched_from_its_real_address_and_the_page_names_it_by_a_key() = runTest {
        val transport = FakeTransport(
            mapOf(
                "https://example.org/articles/post" to page("""<p>Text</p><img src="data:image/gif;base64,R0lGOD" data-src="real.png">"""),
                "https://example.org/articles/real.png" to picture(),
            ),
        )

        val fetched = WebPages(transport).fetch("https://example.org/articles/post")

        val key = fetched.pictures.keys.single()
        assertThat(fetched.pictures.getValue(key).toList()).isEqualTo(listOf<Byte>(1, 2, 3))
        assertThat(fetched.html).contains("<img src=\"$key\"")
        assertThat(fetched.picturesSkipped).isEqualTo(0)
    }

    @Test
    fun pictures_on_another_site_are_left_out_and_counted_for_the_person() = runTest {
        val transport = FakeTransport(
            mapOf(
                "https://example.org/p" to page("""<img src="https://cdn.other.net/a.png"><img data-src="https://cdn.other.net/b.png">"""),
            ),
        )

        val fetched = WebPages(transport).fetch("https://example.org/p")

        assertThat(fetched.pictures).isEmpty()
        assertThat(fetched.picturesSkipped).isEqualTo(2)
    }
}
