// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AutomationSettingsTest {
    @Test
    fun the_defaults_are_off_and_send_nothing_and_include_no_text() {
        val settings = AutomationSettings.Default
        assertThat(settings.enabled).isFalse()
        assertThat(settings.eventPackages).isEmpty()
        assertThat(settings.includeText).isFalse()
        assertThat(settings.outputFolder).isNull()
    }

    @Test
    fun ticking_a_package_adds_it_once_and_unticking_removes_it() {
        val ticked = AutomationSettings.Default
            .withEventPackage(KnownAutomationApps.TASKER, on = true)
            .withEventPackage(KnownAutomationApps.TASKER, on = true)
        assertThat(ticked.eventPackages).containsExactly(KnownAutomationApps.TASKER)
        assertThat(ticked.withEventPackage(KnownAutomationApps.TASKER, on = false).eventPackages).isEmpty()
    }

    @Test
    fun the_known_apps_are_the_three_the_settings_list() {
        assertThat(KnownAutomationApps.packages).containsExactly(
            "net.dinglisch.android.taskerm",
            "com.arlosoft.macrodroid",
            "com.llamalab.automate",
        ).inOrder()
    }
}
