// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The fix first and another way out for every viewer failure (P1, R.14d2). */
class ViewerFailuresTest {
    @Test
    fun a_locked_file_asks_for_the_password_first_and_offers_back() {
        assertThat(remedyOf(ViewerFailure.PASSWORD, library = true, canOpenElsewhere = false))
            .isEqualTo(FailureRemedy(FailureWay.ENTER_PASSWORD, FailureWay.BACK))
    }

    @Test
    fun a_locked_outside_file_can_go_to_another_app_instead() {
        assertThat(remedyOf(ViewerFailure.PASSWORD, library = false, canOpenElsewhere = true))
            .isEqualTo(FailureRemedy(FailureWay.ENTER_PASSWORD, FailureWay.OTHER_APP))
    }

    @Test
    fun a_library_document_that_will_not_open_looks_in_versions_first() {
        for (failure in listOf(ViewerFailure.NOT_FOUND, ViewerFailure.UNREADABLE, ViewerFailure.NO_PAGES, ViewerFailure.UNSAFE)) {
            assertThat(remedyOf(failure, library = true, canOpenElsewhere = false))
                .isEqualTo(FailureRemedy(FailureWay.VERSIONS, FailureWay.BACK))
        }
    }

    @Test
    fun an_outside_file_that_will_not_open_goes_to_another_app_first() {
        for (failure in listOf(ViewerFailure.UNREADABLE, ViewerFailure.NO_PAGES, ViewerFailure.UNSAFE)) {
            assertThat(remedyOf(failure, library = false, canOpenElsewhere = true))
                .isEqualTo(FailureRemedy(FailureWay.OTHER_APP, FailureWay.BACK))
        }
    }

    @Test
    fun with_nothing_else_to_offer_back_is_the_fix() {
        assertThat(remedyOf(ViewerFailure.UNREADABLE, library = false, canOpenElsewhere = false))
            .isEqualTo(FailureRemedy(FailureWay.BACK, null))
        assertThat(remedyOf(ViewerFailure.NO_ACCESS, library = false, canOpenElsewhere = true))
            .isEqualTo(FailureRemedy(FailureWay.BACK, null))
    }

    @Test
    fun every_failure_offers_two_ways_unless_the_fix_is_already_back() {
        for (failure in ViewerFailure.entries) {
            for (library in listOf(true, false)) {
                for (elsewhere in listOf(true, false)) {
                    val remedy = remedyOf(failure, library, elsewhere)
                    if (remedy.fix == FailureWay.BACK) {
                        assertThat(remedy.otherWay).isNull()
                    } else {
                        assertThat(remedy.otherWay).isNotNull()
                        assertThat(remedy.otherWay).isNotEqualTo(remedy.fix)
                    }
                    // Another app is offered only where there is a file to hand it.
                    if (!elsewhere) assertThat(listOf(remedy.fix, remedy.otherWay)).doesNotContain(FailureWay.OTHER_APP)
                }
            }
        }
    }
}
