// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.api

/**
 * The shared-element key of one page's picture on the Review stack (R.11, D2).
 *
 * The camera's tray draws a page under this key too (`osSharedElement`), so the page lifts from the tray and lands on the
 * stack instead of appearing there. Both screens name the page with this one function, so the two cannot drift apart.
 */
fun reviewPageSharedKey(pageId: String): String = "review-page-$pageId"
