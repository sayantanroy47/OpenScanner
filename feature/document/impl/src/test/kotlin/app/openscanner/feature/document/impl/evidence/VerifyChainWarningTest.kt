// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import app.openscanner.core.evidence.AttestationCheck
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The verdict warns when the key's chain does not hold, even though the record's bytes may be intact (A8b-020). */
class VerifyChainWarningTest {
    @Test
    fun `a chain that does not check out is warned about`() {
        assertThat(chainWarning(AttestationCheck.Result.INVALID)).isTrue()
    }

    @Test
    fun `a chain rooted outside Google is warned about`() {
        assertThat(chainWarning(AttestationCheck.Result.OTHER_ROOT)).isTrue()
    }

    @Test
    fun `a Google-rooted chain is not warned about`() {
        assertThat(chainWarning(AttestationCheck.Result.GOOGLE_ROOT)).isFalse()
    }

    @Test
    fun `a record with no chain is not warned about here`() {
        assertThat(chainWarning(AttestationCheck.Result.NONE)).isFalse()
    }
}
