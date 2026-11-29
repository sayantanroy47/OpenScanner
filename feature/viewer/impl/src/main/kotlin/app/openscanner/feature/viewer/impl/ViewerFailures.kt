// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.feature.viewer.impl.R as ViewerR

/** A way out of a failure the viewer offers (P1, R.14d2). */
enum class FailureWay {
    /** Puts the password question back (a locked file). */
    ENTER_PASSWORD,

    /** Opens the document's Versions, where an earlier copy that opens may be kept (a library document). */
    VERSIONS,

    /** Hands the file to another app that reads PDFs (a file another app shared). */
    OTHER_APP,

    /** Leaves the viewer. */
    BACK,
}

/** What a failure offers: the fix first, then another way out, or none when the fix is already the way back. */
data class FailureRemedy(val fix: FailureWay, val otherWay: FailureWay?)

/**
 * The remedy for [failure], fix first (P1, R.14d2). A library document's file that is missing, unreadable, empty or stopped may have an
 * earlier version that opens, so Versions is its fix. A file another app shared can be handed to another app when [canOpenElsewhere].
 * Back is always one of the two, so a failure is never a dead end.
 */
fun remedyOf(failure: ViewerFailure, library: Boolean, canOpenElsewhere: Boolean): FailureRemedy = when (failure) {
    ViewerFailure.PASSWORD -> FailureRemedy(
        fix = FailureWay.ENTER_PASSWORD,
        otherWay = if (canOpenElsewhere) FailureWay.OTHER_APP else FailureWay.BACK,
    )

    ViewerFailure.NOT_FOUND,
    ViewerFailure.UNREADABLE,
    ViewerFailure.NO_PAGES,
    ViewerFailure.UNSAFE,
    -> when {
        library -> FailureRemedy(fix = FailureWay.VERSIONS, otherWay = FailureWay.BACK)
        canOpenElsewhere && failure != ViewerFailure.NOT_FOUND -> FailureRemedy(fix = FailureWay.OTHER_APP, otherWay = FailureWay.BACK)
        else -> FailureRemedy(fix = FailureWay.BACK, otherWay = null)
    }

    // The other app's permission has gone: only that app can grant it again, so the way back is the fix.
    ViewerFailure.NO_ACCESS -> FailureRemedy(fix = FailureWay.BACK, otherWay = null)
}

/**
 * The viewer's failure, in plain words with the fix first and another way out (`OsFailure`, R.1's states kit). The title says what
 * happened, the reason says what it means for the file (it is never changed), and the buttons are the [remedyOf] ways.
 */
@Composable
internal fun ViewerFailureState(
    failure: ViewerFailure,
    library: Boolean,
    onWay: (FailureWay) -> Unit,
    canOpenElsewhere: Boolean,
    modifier: Modifier = Modifier,
) {
    val remedy = remedyOf(failure, library = library, canOpenElsewhere = canOpenElsewhere)
    val other = remedy.otherWay
    OsFailure(
        title = stringResource(failureTitle(failure)),
        reason = stringResource(failureReason(failure)),
        fixLabel = stringResource(wayLabel(remedy.fix)),
        onFix = { onWay(remedy.fix) },
        modifier = modifier.fillMaxSize(),
        otherWayLabel = other?.let { stringResource(wayLabel(it)) },
        onOtherWay = other?.let { way -> { onWay(way) } },
    )
}

private fun failureTitle(failure: ViewerFailure): Int = when (failure) {
    ViewerFailure.NOT_FOUND -> ViewerR.string.os_feature_viewer_impl_failure_missing_title
    ViewerFailure.PASSWORD -> ViewerR.string.os_feature_viewer_impl_locked_title
    ViewerFailure.UNREADABLE -> ViewerR.string.os_feature_viewer_impl_failure_unreadable_title
    ViewerFailure.NO_PAGES -> ViewerR.string.os_feature_viewer_impl_failure_no_pages_title
    ViewerFailure.UNSAFE -> ViewerR.string.os_feature_viewer_impl_failure_unsafe_title
    ViewerFailure.NO_ACCESS -> ViewerR.string.os_feature_viewer_impl_failure_no_access_title
}

private fun failureReason(failure: ViewerFailure): Int = when (failure) {
    ViewerFailure.NOT_FOUND -> ViewerR.string.os_feature_viewer_impl_failure_missing
    ViewerFailure.PASSWORD -> ViewerR.string.os_feature_viewer_impl_locked_reason
    ViewerFailure.UNREADABLE -> ViewerR.string.os_feature_viewer_impl_failure_unreadable
    ViewerFailure.NO_PAGES -> ViewerR.string.os_feature_viewer_impl_failure_no_pages
    ViewerFailure.UNSAFE -> ViewerR.string.os_feature_viewer_impl_failure_unsafe
    ViewerFailure.NO_ACCESS -> ViewerR.string.os_feature_viewer_impl_failure_no_access
}

private fun wayLabel(way: FailureWay): Int = when (way) {
    FailureWay.ENTER_PASSWORD -> ViewerR.string.os_feature_viewer_impl_locked_enter
    FailureWay.VERSIONS -> ViewerR.string.os_feature_viewer_impl_failure_versions
    FailureWay.OTHER_APP -> ViewerR.string.os_feature_viewer_impl_failure_other_app
    FailureWay.BACK -> ViewerR.string.os_feature_viewer_impl_back
}

/**
 * Hands the PDF at [uri] to another app that reads PDFs, through the system chooser, with read access to that one file. False when no
 * app can take it, so the screen can say so rather than do nothing.
 */
internal fun openInAnotherApp(context: Context, uri: String, chooserTitle: String): Boolean {
    // The read grant is also carried on the clip: the system chooser hands the grant on through the clip, so without it the app
    // the person picks may not be able to read the file.
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri.toUri(), PDF_MIME)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(null, uri.toUri()) }
    return try {
        context.startActivity(Intent.createChooser(view, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (missing: ActivityNotFoundException) {
        false
    } catch (refused: SecurityException) {
        // The system will not grant the file to the chooser: the same answer as no app, so the screen says so instead of crashing.
        false
    }
}

private const val PDF_MIME = "application/pdf"
