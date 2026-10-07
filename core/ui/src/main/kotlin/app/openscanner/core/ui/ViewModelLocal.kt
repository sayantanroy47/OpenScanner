// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Builds a ViewModel from the dependencies a screen already holds.
 *
 * The app cannot name a feature and core:ui cannot either (ARD 5.2), so a screen receives its
 * dependencies and creates its own ViewModel here. That keeps every ViewModel constructor-injected
 * and testable, with no registry and no code generation: the screen is the wiring for its own state,
 * and caching still comes from the ViewModelStoreOwner.
 */
@Composable
inline fun <reified VM : ViewModel> osViewModel(key: String? = null, crossinline create: () -> VM): VM {
    val factory = remember(key) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
        }
    }
    return viewModel(key = key, factory = factory)
}
