// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/** The two pages the computer's browser sees, and the download's file name (FR-SND-016). */
class LanPagesTest {
    @Test
    fun `every text is escaped, the caller's and the titles alike`() {
        val strings = testStrings(filesHeading = "Files & <b>more</b>")
        val offer = LanOffer("<script>alert('x')</script>", "x.pdf", "application/pdf", File("x.pdf"), "1 KB")

        val html = LanPages.list(strings, listOf("0".repeat(32) to offer))

        assertThat(html).doesNotContain("<script>")
        assertThat(html).contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;")
        assertThat(html).contains("Files &amp; &lt;b&gt;more&lt;/b&gt;")
    }

    @Test
    fun `a page loads nothing from anywhere`() {
        val html = LanPages.login(testStrings(), wrongPin = true, signedOut = false)

        assertThat(html).doesNotContain("<script")
        assertThat(html).doesNotContain("src=")
        assertThat(html).doesNotContain("http")
        assertThat(html).contains("action=\"/login\"")
        assertThat(LanPages.CONTENT_SECURITY_POLICY).startsWith("default-src 'none'")
    }

    @Test
    fun `the download name survives in full as RFC 5987, and safely as ASCII`() {
        val header = LanPages.contentDisposition("Lease – März \"final\".pdf")

        assertThat(header).startsWith("attachment; ")
        assertThat(header).contains("filename=\"Lease _ M_rz _final_.pdf\"")
        assertThat(header).contains("filename*=UTF-8''Lease%20%E2%80%93%20M%C3%A4rz%20%22final%22.pdf")
    }

    @Test
    fun `a name cannot name a folder or break the header`() {
        val header = LanPages.contentDisposition("../../etc/passwd\r\nX-Evil: 1")

        assertThat(header).doesNotContain("/")
        assertThat(header).doesNotContain("\r")
        assertThat(header).doesNotContain("\n")
        assertThat(LanPages.contentDisposition("  ")).contains("filename=\"download\"")
    }
}

/** The page words, in English, for this package's tests. */
internal fun testStrings(filesHeading: String = "Documents from the phone"): LanPageStrings = LanPageStrings(
    language = "en",
    pageTitle = "OpenScanner",
    loginHeading = "Enter the PIN",
    loginHint = "The PIN is on the phone.",
    pinLabel = "PIN",
    signIn = "Open",
    wrongPin = "That PIN is not right.",
    filesHeading = filesHeading,
    download = "Download",
    signOut = "Sign out",
    signedOut = "Signed out.",
    nothingOffered = "That file is not offered.",
)
