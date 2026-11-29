// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.core.net.toUri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A picture the person chose from the photo picker, read into the form an image stamp keeps (FR-ANN-004). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.Q])
class AnnotatePicturesTest {
    @Test
    fun a_picture_that_cannot_be_opened_is_refused_as_null_and_nothing_is_thrown() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val missing = "content://app.openscanner.test.gone/picture.jpg".toUri()
        assertThat(decodePicture(resolver, missing)).isNull()
    }
}
