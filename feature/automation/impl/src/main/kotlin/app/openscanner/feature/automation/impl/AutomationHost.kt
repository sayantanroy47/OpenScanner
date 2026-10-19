// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

/**
 * What the automation components need from the app (M7 7.5). A receiver or an activity is built by the system, so it reaches the
 * graph through the application, which implements this interface and returns the service from its graph.
 */
interface AutomationHost {
    /** The automation's work: the guard, the commands, and the events. */
    val automationService: AutomationService
}
