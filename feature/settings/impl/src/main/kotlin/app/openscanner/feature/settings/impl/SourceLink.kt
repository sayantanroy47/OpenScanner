// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

/**
 * The source address as the About row and the licence notices show it: the link without its scheme, as "github.com/owner/repo" (A11c-020).
 *
 * The link itself is `R.string.os_feature_settings_impl_source_url`, which the build writes from the `openscanner.sourceUrl` property.
 */
internal fun sourceAddressShown(url: String): String =
    url.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
