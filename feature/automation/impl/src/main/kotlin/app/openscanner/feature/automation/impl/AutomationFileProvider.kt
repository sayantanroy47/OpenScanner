// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import androidx.core.content.FileProvider

/**
 * Serves the one copy of an export that an automation reply is granted a read of (M7 7.5). Only the cache folder `automation/` is
 * shared, as `os_feature_automation_impl_file_paths.xml` says. A subclass, so the manifest does not clash with the app's own FileProvider.
 */
class AutomationFileProvider : FileProvider()
