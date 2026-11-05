// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.domain.convert.ConversionFailure

/**
 * The sentence a person reads when a conversion fails. One string per failure, so a new failure cannot reach the screen
 * without a sentence for it: the `when` is exhaustive.
 */
internal fun ConversionFailure.messageRes(): Int = when (this) {
    ConversionFailure.NO_IMAGES -> R.string.os_feature_convert_impl_failure_no_images
    ConversionFailure.NO_READABLE_IMAGES -> R.string.os_feature_convert_impl_failure_no_readable
    ConversionFailure.UNREADABLE_FILE -> R.string.os_feature_convert_impl_failure_unreadable
    ConversionFailure.PASSWORD_PROTECTED -> R.string.os_feature_convert_impl_failure_password
    ConversionFailure.NO_PAGES -> R.string.os_feature_convert_impl_failure_no_pages
    ConversionFailure.RENDER_FAILED -> R.string.os_feature_convert_impl_failure_render
    ConversionFailure.WRITE_FAILED -> R.string.os_feature_convert_impl_failure_write
    ConversionFailure.QUEUE_FAILED -> R.string.os_feature_convert_impl_failure_queue
    ConversionFailure.ARCHIVE_TOO_LARGE -> R.string.os_feature_convert_impl_failure_too_large
    ConversionFailure.WEB_UNAVAILABLE -> R.string.os_feature_convert_impl_failure_web_unavailable
    ConversionFailure.WEB_REFUSED -> R.string.os_feature_convert_impl_failure_web_refused
    ConversionFailure.NO_TEXT -> R.string.os_feature_convert_impl_failure_no_text
    ConversionFailure.RECOGNITION_FAILED -> R.string.os_feature_convert_impl_failure_recognition
    ConversionFailure.ENCRYPTED_FILE -> R.string.os_feature_convert_impl_failure_encrypted
    ConversionFailure.UNSUPPORTED_COMPRESSION -> R.string.os_feature_convert_impl_failure_unsupported_compression
}
