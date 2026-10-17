// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A web page import is started by the person and approved for each request (FR-CNV-011). The standing consents do not cover it, the
 * approval covers no other purpose, and every decision lands in the egress log, refused ones included.
 */
class WebPageApprovalTest {
    private val audit = InMemoryEgressAuditLog()
    private var consent: EgressConsent = EgressConsent.None
    private val client by lazy { EgressClient(audit, TestDispatchers(eager = true)) { consent } }

    private fun <T> send(purpose: EgressPurpose, approved: Boolean): EgressResult<T> = runBlocking {
        client.request(purpose, "https://example.org/page", personApproved = approved) { _ -> "sent" as T }
    }

    @Test
    fun a_page_import_is_refused_without_the_persons_approval_even_with_every_consent_on() {
        consent = EgressConsent.DownloadsAndReports

        val result = send<String>(EgressPurpose.WEB_PAGE_IMPORT, approved = false)

        assertTrue(result is EgressResult.Blocked)
    }

    @Test
    fun a_page_import_is_refused_when_nothing_is_consented_and_no_approval_is_given() {
        consent = EgressConsent.None

        assertTrue(send<String>(EgressPurpose.WEB_PAGE_IMPORT, approved = false) is EgressResult.Blocked)
    }

    @Test
    fun a_page_import_goes_ahead_on_the_persons_approval_for_that_request() {
        consent = EgressConsent.None

        val result = send<String>(EgressPurpose.WEB_PAGE_IMPORT, approved = true)

        assertTrue(result is EgressResult.Sent)
    }

    @Test
    fun an_approval_does_not_open_a_purpose_that_does_not_take_one() {
        consent = EgressConsent.None

        assertTrue(send<String>(EgressPurpose.DESTINATION_UPLOAD, approved = true) is EgressResult.Blocked)
        assertTrue(send<String>(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, approved = true) is EgressResult.Blocked)
    }

    @Test
    fun the_standing_consent_for_reports_does_not_cover_a_page_import() {
        assertTrue(!EgressConsent.DownloadsAndReports.allows(EgressPurpose.WEB_PAGE_IMPORT))
        assertTrue(EgressConsent.DownloadsAndReports.allows(EgressPurpose.DIAGNOSTIC_REPORT))
    }

    @Test
    fun a_refused_page_import_is_still_written_to_the_egress_log() {
        consent = EgressConsent.None

        send<String>(EgressPurpose.WEB_PAGE_IMPORT, approved = false)

        val last = runBlocking { audit.entries(1).single() }
        assertEquals(EgressOutcome.BLOCKED, last.outcome)
        assertEquals(EgressPurpose.WEB_PAGE_IMPORT, last.purpose)
    }

    @Test
    fun an_approved_page_import_is_written_to_the_egress_log_with_its_host() {
        consent = EgressConsent.None

        send<String>(EgressPurpose.WEB_PAGE_IMPORT, approved = true)

        val last = runBlocking { audit.entries(1).single() }
        assertEquals(EgressOutcome.ALLOWED, last.outcome)
        assertEquals("example.org", last.destination)
    }
}
