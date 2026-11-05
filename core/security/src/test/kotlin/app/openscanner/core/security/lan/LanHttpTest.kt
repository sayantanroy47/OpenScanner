// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream

/** The transfer server's request reader and its limits (FR-SND-016), on bytes rather than sockets. */
class LanHttpTest {
    private fun read(text: String, takesBody: Boolean = false): LanRequest =
        LanHttp.read(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1))) { _, _ -> takesBody }

    private fun status(text: String, takesBody: Boolean = false): Int =
        assertThrows(LanHttpException::class.java) { read(text, takesBody) }.status

    @Test
    fun `a request line, headers and a cookie are read`() {
        val request = read("GET /files/abc?x=1 HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nCookie: a=1; os_session=f00d\r\n\r\n")

        assertThat(request.method).isEqualTo("GET")
        assertThat(request.path).isEqualTo("/files/abc")
        assertThat(request.header("HOST")).isEqualTo("10.0.0.2:8080")
        assertThat(request.cookie("os_session")).isEqualTo("f00d")
        assertThat(request.cookie("missing")).isNull()
    }

    @Test
    fun `a session cookie is still found when the browser sends a second Cookie header`() {
        val request = read("GET / HTTP/1.1\r\nHost: h\r\nCookie: theme=dark\r\nCookie: os_session=f00d\r\n\r\n")

        assertThat(request.cookie("os_session")).isEqualTo("f00d")
        assertThat(request.cookie("theme")).isEqualTo("dark")
    }

    @Test
    fun `the PIN form is decoded`() {
        val body = "pin=12%203+4&other=x"
        val request = read(
            "POST /login HTTP/1.1\r\nHost: h\r\nContent-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body",
            takesBody = true,
        )

        assertThat(request.form()["pin"]).isEqualTo("12 3 4")
        assertThat(request.bytesRead).isGreaterThan(body.length.toLong())
    }

    @Test
    fun `a request line over the limit is 414`() {
        val long = "/" + "a".repeat(LanHttp.MAX_REQUEST_LINE)
        assertThat(status("GET $long HTTP/1.1\r\nHost: h\r\n\r\n")).isEqualTo(LanHttp.URI_TOO_LONG)
    }

    @Test
    fun `headers over the limit are 431`() {
        val big = "X-Big: " + "b".repeat(LanHttp.MAX_HEADER_BYTES) + "\r\n"
        assertThat(status("GET / HTTP/1.1\r\nHost: h\r\n$big\r\n")).isEqualTo(LanHttp.HEADERS_TOO_LARGE)

        val many = (1..LanHttp.MAX_HEADERS + 1).joinToString("") { "X-$it: 1\r\n" }
        assertThat(status("GET / HTTP/1.1\r\n$many\r\n")).isEqualTo(LanHttp.HEADERS_TOO_LARGE)
    }

    @Test
    fun `a body is refused where none is taken, and past the limit where one is`() {
        assertThat(status("POST / HTTP/1.1\r\nHost: h\r\nContent-Length: 4\r\n\r\nabcd")).isEqualTo(LanHttp.PAYLOAD_TOO_LARGE)

        val tooBig = LanHttp.MAX_BODY_BYTES + 1
        assertThat(status("POST /login HTTP/1.1\r\nHost: h\r\nContent-Length: $tooBig\r\n\r\n", takesBody = true))
            .isEqualTo(LanHttp.PAYLOAD_TOO_LARGE)
    }

    @Test
    fun `chunked bodies, odd lengths and folded headers are refused`() {
        assertThat(status("POST /login HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n", takesBody = true))
            .isEqualTo(LanHttp.NOT_IMPLEMENTED)
        assertThat(status("POST /login HTTP/1.1\r\nContent-Length: -1\r\n\r\n", takesBody = true)).isEqualTo(LanHttp.BAD_REQUEST)
        assertThat(status("POST /login HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nab", takesBody = true))
            .isEqualTo(LanHttp.BAD_REQUEST)
        assertThat(status("GET / HTTP/1.1\r\nHost: h\r\n folded\r\n\r\n")).isEqualTo(LanHttp.BAD_REQUEST)
    }

    @Test
    fun `a malformed request line is refused`() {
        assertThat(status("GET / HTTP/2\r\n\r\n")).isEqualTo(LanHttp.VERSION_NOT_SUPPORTED)
        assertThat(status("GET http://x/ HTTP/1.1\r\n\r\n")).isEqualTo(LanHttp.BAD_REQUEST)
        assertThat(status("get / HTTP/1.1\r\n\r\n")).isEqualTo(LanHttp.BAD_REQUEST)
        assertThat(status("GET  / HTTP/1.1\r\n\r\n")).isEqualTo(LanHttp.BAD_REQUEST)
    }

    @Test
    fun `a request that ends early is not answered`() {
        assertThrows(java.io.IOException::class.java) { read("GET / HTTP/1.1\r\nHost: h\r\n") }
    }
}
