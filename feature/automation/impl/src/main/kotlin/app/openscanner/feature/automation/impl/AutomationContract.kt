// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

/**
 * The names an automation app uses to talk to OpenScanner (M7 7.5, FR-WFL-004): the actions it sends, the extras they carry, and the
 * broadcasts OpenScanner sends back. `docs/integrations/automation.md` is the human copy of this list, and a test holds the two to
 * the same names.
 */
object AutomationContract {
    /** Commands: a scan, an export, an upload, a search. */
    const val ACTION_SCAN = "app.openscanner.automation.SCAN"
    const val ACTION_EXPORT = "app.openscanner.automation.EXPORT"
    const val ACTION_UPLOAD = "app.openscanner.automation.UPLOAD"
    const val ACTION_QUERY = "app.openscanner.automation.QUERY"

    /** Replies and events, sent to the packages the request names or the person ticked. */
    const val EVENT_RESULT = "app.openscanner.event.RESULT"
    const val EVENT_SCAN_FINISHED = "app.openscanner.event.SCAN_FINISHED"
    const val EVENT_OCR_DONE = "app.openscanner.event.OCR_DONE"

    /** The automation key, sent by an app that is not holding the permission. */
    const val EXTRA_KEY = "app.openscanner.extra.KEY"

    /** Command extras, in the plain form every automation app can type. */
    const val EXTRA_MODE = "mode"
    const val EXTRA_DOCUMENT_ID = "document_id"
    const val EXTRA_FORMAT = "format"
    const val EXTRA_DESTINATION = "destination"
    const val EXTRA_TEXT = "text"
    const val EXTRA_REQUEST_ID = "request_id"
    const val EXTRA_REPLY_PACKAGE = "reply_package"

    /** Reply and event extras. */
    const val EXTRA_COMMAND = "command"
    const val EXTRA_OK = "ok"
    const val EXTRA_ERROR = "error"
    const val EXTRA_TITLE = "title"
    const val EXTRA_PAGE_COUNT = "page_count"
    const val EXTRA_CREATED = "created"
    const val EXTRA_URI = "uri"
    const val EXTRA_MIME = "mime"
    const val EXTRA_FILE_NAME = "file_name"
    const val EXTRA_JOB_ID = "job_id"
    const val EXTRA_STARTED = "started"
    const val EXTRA_RESULTS = "results"
    const val EXTRA_COUNT = "count"
    const val EXTRA_TEXT_TRUNCATED = "text_truncated"

    /** The component names a permission-protected entry is recognised by (its alias, not the activity behind it). */
    const val PERMITTED_SCAN_ACTIVITY = "app.openscanner.feature.automation.impl.AutomationPermittedScanActivity"

    /** The app's own scan intent, which `LaunchRoutes` answers with the camera; the mode goes in [LAUNCH_MODE_EXTRA]. */
    const val APP_SCAN_ACTION = "app.openscanner.action.SCAN"
    const val LAUNCH_MODE_EXTRA = "app.openscanner.extra.MODE"
    const val MAIN_ACTIVITY = "app.openscanner.app.MainActivity"
}
