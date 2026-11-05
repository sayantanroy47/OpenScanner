// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import app.openscanner.feature.automation.impl.AutomationContract.ACTION_EXPORT
import app.openscanner.feature.automation.impl.AutomationContract.ACTION_QUERY
import app.openscanner.feature.automation.impl.AutomationContract.ACTION_SCAN
import app.openscanner.feature.automation.impl.AutomationContract.ACTION_UPLOAD
import app.openscanner.feature.automation.impl.AutomationContract.EVENT_OCR_DONE
import app.openscanner.feature.automation.impl.AutomationContract.EVENT_RESULT
import app.openscanner.feature.automation.impl.AutomationContract.EVENT_SCAN_FINISHED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_COMMAND
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_COUNT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_CREATED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_DESTINATION
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_DOCUMENT_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_ERROR
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_FILE_NAME
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_FORMAT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_JOB_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_KEY
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_MIME
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_MODE
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_OK
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_PAGE_COUNT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_REPLY_PACKAGE
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_REQUEST_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_RESULTS
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_STARTED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TEXT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TEXT_TRUNCATED
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TITLE
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_URI
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * `docs/integrations/automation.md` is the human copy of [AutomationContract]. Every action, event and extra the code names must appear in
 * it, so a rename in one place cannot leave an automation app following the other.
 */
class AutomationContractDocTest {
    private val doc: String by lazy { locateDoc().readText(Charsets.UTF_8) }

    /** The doc sits at the repository root; a unit test runs in its module folder, so the search walks up until it finds it. */
    private fun locateDoc(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "docs/integrations/automation.md")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("docs/integrations/automation.md was not found above ${File("").absolutePath}")
    }

    @Test
    fun `every action and event the contract names is in the integration doc`() {
        listOf(ACTION_SCAN, ACTION_EXPORT, ACTION_UPLOAD, ACTION_QUERY, EVENT_RESULT, EVENT_SCAN_FINISHED, EVENT_OCR_DONE).forEach { name ->
            assertWithMessage(name).that(doc).contains(name)
        }
    }

    @Test
    fun `every extra the contract names is in the integration doc as a code term`() {
        listOf(
            EXTRA_KEY, EXTRA_MODE, EXTRA_DOCUMENT_ID, EXTRA_FORMAT, EXTRA_DESTINATION, EXTRA_TEXT, EXTRA_REQUEST_ID, EXTRA_REPLY_PACKAGE,
            EXTRA_COMMAND, EXTRA_OK, EXTRA_ERROR, EXTRA_TITLE, EXTRA_PAGE_COUNT, EXTRA_CREATED, EXTRA_URI, EXTRA_MIME, EXTRA_FILE_NAME,
            EXTRA_JOB_ID, EXTRA_STARTED, EXTRA_RESULTS, EXTRA_COUNT, EXTRA_TEXT_TRUNCATED,
        ).forEach { name ->
            assertWithMessage(name).that(doc).contains("`$name`")
        }
    }
}
