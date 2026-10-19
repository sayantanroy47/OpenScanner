// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

/**
 * The instant every screenshot test stamps its writes with: 2025-10-09 08:53:20 UTC.
 *
 * A baseline that shows "saved 8:29 PM" was recorded at 8:29 PM and fails at 8:30. The repository takes its clock as
 * a parameter so a test can pass `{ SCREENSHOT_NOW }`, and the screenshot rule fixes the zone, so the same pixels come
 * out on every machine at every time of day.
 */
const val SCREENSHOT_NOW: Long = 1_760_000_000_000L
