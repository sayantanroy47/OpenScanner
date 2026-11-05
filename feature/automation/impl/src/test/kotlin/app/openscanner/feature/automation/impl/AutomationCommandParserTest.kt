// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AutomationCommandParserTest {
    /** The packages a reply may go to: a known app, and one the person ticked for events. */
    private val replyAllowed = setOf(KnownAutomationApps.TASKER, "com.example.ticked")

    private fun extras(vararg pairs: Pair<String, String>): CommandExtras {
        val map = pairs.toMap()
        return CommandExtras { name -> map[name] }
    }

    private fun parsed(action: String, vararg pairs: Pair<String, String>): ParsedRequest {
        val result = AutomationCommandParser.parse(action, extras(*pairs), replyAllowed)
        assertThat(result).isInstanceOf(ParseResult.Parsed::class.java)
        return (result as ParseResult.Parsed).request
    }

    private fun invalid(action: String?, vararg pairs: Pair<String, String>): ParseResult.Invalid {
        val result = AutomationCommandParser.parse(action, extras(*pairs), replyAllowed)
        assertThat(result).isInstanceOf(ParseResult.Invalid::class.java)
        return result as ParseResult.Invalid
    }

    @Test
    fun scan_takes_an_optional_mode() {
        assertThat(parsed(AutomationContract.ACTION_SCAN).command).isEqualTo(AutomationCommand.Scan(null))
        assertThat(parsed(AutomationContract.ACTION_SCAN, "mode" to "receipt").command)
            .isEqualTo(AutomationCommand.Scan("receipt"))
    }

    @Test
    fun scan_refuses_a_mode_that_is_not_a_plain_id() {
        assertThat(invalid(AutomationContract.ACTION_SCAN, "mode" to "Receipt Mode").field).isEqualTo("mode")
        assertThat(invalid(AutomationContract.ACTION_SCAN, "mode" to "../etc").field).isEqualTo("mode")
    }

    @Test
    fun export_defaults_to_pdf_and_accepts_the_three_formats() {
        val id = "doc-1"
        assertThat(parsed(AutomationContract.ACTION_EXPORT, "document_id" to id).command)
            .isEqualTo(AutomationCommand.Export(id, ExportKind.PDF))
        assertThat(parsed(AutomationContract.ACTION_EXPORT, "document_id" to id, "format" to "jpg").command)
            .isEqualTo(AutomationCommand.Export(id, ExportKind.JPG))
        assertThat(parsed(AutomationContract.ACTION_EXPORT, "document_id" to id, "format" to "txt").command)
            .isEqualTo(AutomationCommand.Export(id, ExportKind.TXT))
    }

    @Test
    fun export_refuses_a_format_it_does_not_make() {
        val refused = invalid(AutomationContract.ACTION_EXPORT, "document_id" to "doc-1", "format" to "docx")
        assertThat(refused.field).isEqualTo("format")
    }

    @Test
    fun a_document_id_must_be_present_and_plain() {
        assertThat(invalid(AutomationContract.ACTION_EXPORT).field).isEqualTo("document_id")
        assertThat(invalid(AutomationContract.ACTION_UPLOAD, "document_id" to "../x", "destination" to "folder").field)
            .isEqualTo("document_id")
    }

    @Test
    fun upload_takes_a_destination_or_a_profile() {
        assertThat(parsed(AutomationContract.ACTION_UPLOAD, "document_id" to "d", "destination" to "email-self").command)
            .isEqualTo(AutomationCommand.Upload("d", "email-self"))
        assertThat(parsed(AutomationContract.ACTION_UPLOAD, "document_id" to "d", "destination" to "profile:12").command)
            .isEqualTo(AutomationCommand.Upload("d", "profile:12"))
    }

    @Test
    fun upload_refuses_a_profile_that_is_not_a_number_and_an_unknown_shape() {
        assertThat(invalid(AutomationContract.ACTION_UPLOAD, "document_id" to "d", "destination" to "profile:abc").field)
            .isEqualTo("destination")
        assertThat(invalid(AutomationContract.ACTION_UPLOAD, "document_id" to "d", "destination" to "Drive Now").field)
            .isEqualTo("destination")
    }

    @Test
    fun query_is_trimmed_and_bounded() {
        assertThat(parsed(AutomationContract.ACTION_QUERY, "text" to "  invoice  ").command)
            .isEqualTo(AutomationCommand.Query("invoice"))
        assertThat(invalid(AutomationContract.ACTION_QUERY, "text" to "   ").field).isEqualTo("text")
        val long = "x".repeat(AutomationCommandParser.MAX_TEXT_LENGTH + 1)
        assertThat(invalid(AutomationContract.ACTION_QUERY, "text" to long).field).isEqualTo("text")
    }

    @Test
    fun an_unknown_or_missing_action_is_refused_as_the_action() {
        assertThat(invalid(null).field).isEqualTo("action")
        assertThat(invalid("app.openscanner.automation.DELETE").field).isEqualTo("action")
    }

    @Test
    fun request_id_and_reply_package_are_kept_when_valid_and_kept_on_a_refusal() {
        val request = parsed(
            AutomationContract.ACTION_QUERY,
            "text" to "tax",
            "request_id" to "r-42",
            "reply_package" to "net.dinglisch.android.taskerm",
        )
        assertThat(request.requestId).isEqualTo("r-42")
        assertThat(request.replyPackage).isEqualTo("net.dinglisch.android.taskerm")

        val refused = invalid(
            AutomationContract.ACTION_EXPORT,
            "request_id" to "r-43",
            "reply_package" to KnownAutomationApps.TASKER,
        )
        assertThat(refused.field).isEqualTo("document_id")
        assertThat(refused.requestId).isEqualTo("r-43")
        assertThat(refused.replyPackage).isEqualTo(KnownAutomationApps.TASKER)
    }

    @Test
    fun a_reply_goes_only_to_a_known_app_or_a_ticked_package() {
        val reply = parsed(AutomationContract.ACTION_QUERY, "text" to "a", "reply_package" to "com.example.ticked").replyPackage
        assertThat(reply).isEqualTo("com.example.ticked")
        val refused = invalid(AutomationContract.ACTION_QUERY, "text" to "a", "reply_package" to "com.example.app")
        assertThat(refused.field).isEqualTo("reply_package")
        // The refusal is not sent back to the package that was not allowed.
        assertThat(refused.replyPackage).isNull()
    }

    @Test
    fun a_request_for_an_unlisted_reply_package_is_refused_even_with_a_valid_command() {
        val refused = invalid(
            AutomationContract.ACTION_EXPORT,
            "document_id" to "doc-1",
            "reply_package" to "com.attacker.app",
        )
        assertThat(refused.field).isEqualTo("reply_package")
        assertThat(refused.replyPackage).isNull()
    }

    @Test
    fun a_malformed_reply_package_or_request_id_is_refused_by_name() {
        assertThat(invalid(AutomationContract.ACTION_QUERY, "text" to "a", "reply_package" to "not a package").field)
            .isEqualTo("reply_package")
        assertThat(invalid(AutomationContract.ACTION_QUERY, "text" to "a", "request_id" to "has spaces").field)
            .isEqualTo("request_id")
    }

    @Test
    fun the_action_and_extra_names_match_the_documented_contract() {
        assertThat(AutomationContract.ACTION_SCAN).isEqualTo("app.openscanner.automation.SCAN")
        assertThat(AutomationContract.ACTION_EXPORT).isEqualTo("app.openscanner.automation.EXPORT")
        assertThat(AutomationContract.ACTION_UPLOAD).isEqualTo("app.openscanner.automation.UPLOAD")
        assertThat(AutomationContract.ACTION_QUERY).isEqualTo("app.openscanner.automation.QUERY")
        assertThat(AutomationContract.EVENT_RESULT).isEqualTo("app.openscanner.event.RESULT")
        assertThat(AutomationContract.EVENT_SCAN_FINISHED).isEqualTo("app.openscanner.event.SCAN_FINISHED")
        assertThat(AutomationContract.EVENT_OCR_DONE).isEqualTo("app.openscanner.event.OCR_DONE")
        assertThat(AutomationContract.EXTRA_KEY).isEqualTo("app.openscanner.extra.KEY")
    }
}
