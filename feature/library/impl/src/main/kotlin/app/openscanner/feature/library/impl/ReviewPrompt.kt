// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Where a person who liked the app is sent to say so (M1 1.25-04): the page of the store it was installed from, found from the
 * installer the system reports, or the source page when it was not installed from a store at all.
 *
 * It is a link and nothing more. No store's review API is used - they are proprietary libraries, and the app has no business
 * asking one to run - so "rate" opens a page in the person's browser or store app and the app learns nothing about what they do
 * there.
 */
object StoreLink {
    private const val PLAY = "com.android.vending"
    private val FDROID = setOf("org.fdroid.fdroid", "org.fdroid.basic")
    const val SOURCE = "https://github.com/sayantanroy47/OpenScanner"

    fun forInstaller(installer: String?, packageName: String): String = when {
        installer == PLAY -> "https://play.google.com/store/apps/details?id=$packageName"
        installer in FDROID -> "https://f-droid.org/packages/$packageName/"
        else -> SOURCE
    }

    /** The page for this install; a debug build is the release's package under another name. */
    fun of(context: Context): String {
        val packageName = context.packageName.removeSuffix(".debug")
        val installer = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        }.getOrNull()
        return forInstaller(installer, packageName)
    }
}

/**
 * Whether to ask once: after [SendToSettings.ASK_FOR_A_REVIEW_AFTER] files handed off through the share sheet, and only once
 * ever, whatever the answer (M1 1.25-04).
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ReviewPromptViewModel(
    private val store: TypedSettingsStore<SendToSettings>,
) : ViewModel() {
    /** Set at once by [answered], so the card leaves when the person answers, even if the write that remembers it fails. */
    private val dismissed = MutableStateFlow(false)

    val show: StateFlow<Boolean> = combine(store.flow.map { it.shouldAskForReview }, dismissed) { due, gone -> due && !gone }
        .stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = false)

    /**
     * The person answered, either way; the card is not shown again. A write that fails is not a crash: the card is gone for this run,
     * and the question stays due, so it can be asked again on a later launch.
     */
    fun answered() {
        dismissed.value = true
        viewModelScope.launchSafely("ReviewPrompt.answered") {
            try {
                store.update { it.copy(reviewAsked = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                // Nothing to show: the card is already gone, and the store is the only place the answer would be kept.
            }
        }
    }
}

/** The card itself: one question, a way to answer it, a way to decline. Shown over the library's bottom edge. */
@Composable
fun ReviewPromptHost(modifier: Modifier = Modifier) {
    val viewModel = osViewModel<ReviewPromptViewModel>()
    val show by viewModel.show.collectAsStateWithLifecycle()
    val context = LocalContext.current
    if (!show) return
    ReviewCard(
        onRate = {
            viewModel.answered()
            runCatching {
                val page = Intent(Intent.ACTION_VIEW, StoreLink.of(context).toUri())
                context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        },
        onLater = viewModel::answered,
        modifier = modifier,
    )
}

@Composable
internal fun ReviewCard(
    onRate: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(OsTheme.colors.surfaceRaised)
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_library_impl_review_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.os_feature_library_impl_review_message),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(
            Modifier.padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_library_impl_review_rate),
                onClick = onRate,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_library_impl_review_later),
                onClick = onLater,
            )
        }
    }
}
