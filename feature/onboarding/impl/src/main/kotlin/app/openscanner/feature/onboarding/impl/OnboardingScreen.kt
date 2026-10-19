// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.impl

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperCutIcon
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.osViewModel
import kotlinx.coroutines.launch

/**
 * The first-run screens (M1 1.25-01, FR-UX-012): the privacy promise, the camera permission, a first scan.
 *
 * Each can be left at once with **Skip**; the second asks for the camera with the reason beside the request and goes on whichever
 * way the person answers (the camera screen explains again if they said no); the third ends in the camera, or in the library for
 * a person who would rather look around first. However they leave, it is the last time they see these screens.
 */
@Composable
fun OnboardingScreen(
    onFinished: (scan: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<OnboardingViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
        viewModel.onAction(OnboardingAction.CameraAnswered(granted == PackageManager.PERMISSION_GRANTED))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        viewModel.onAction(OnboardingAction.CameraAnswered(allowed))
        viewModel.onAction(OnboardingAction.Next)
    }
    fun leave(scan: Boolean) {
        scope.launch {
            viewModel.markDone()
            onFinished(scan)
        }
    }

    OnboardingContent(
        state = state,
        onNext = { viewModel.onAction(OnboardingAction.Next) },
        onAllowCamera = { permission.launch(Manifest.permission.CAMERA) },
        onSkip = { leave(scan = false) },
        onScan = { leave(scan = true) },
        onLookAround = { leave(scan = false) },
        modifier = modifier,
    )
}

@Composable
internal fun OnboardingContent(
    state: OnboardingUiState,
    onNext: () -> Unit,
    onAllowCamera: () -> Unit,
    onSkip: () -> Unit,
    onScan: () -> Unit,
    onLookAround: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(OsTheme.colors.background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val page = Page.of(state.page)
            // A paper-cut picture that drifts slightly (idea board 04); still under reduce motion.
            PaperCutIcon(page.art, size = 168.dp, float = true)
            Spacer(Modifier.height(32.dp))
            Text(
                text = stringResource(page.title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(page.body),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            if (state.page == CAMERA_PAGE && state.cameraAllowed) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.os_feature_onboarding_impl_camera_on),
                    color = OsTheme.colors.success,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Spacer(Modifier.height(32.dp))
            Dots(state.page)
            Spacer(Modifier.height(24.dp))
            Actions(state, onNext, onAllowCamera, onScan, onLookAround)
        }
        // After the column, so that it is on top of it and receives the touch (a column that fills the screen would cover it).
        OsTextButton(
            text = stringResource(R.string.os_feature_onboarding_impl_skip),
            onClick = onSkip,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(12.dp),
        )
    }
}

@Composable
private fun Actions(
    state: OnboardingUiState,
    onNext: () -> Unit,
    onAllowCamera: () -> Unit,
    onScan: () -> Unit,
    onLookAround: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            state.page == CAMERA_PAGE && !state.cameraAllowed -> {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_onboarding_impl_allow_camera),
                    onClick = onAllowCamera,
                    modifier = Modifier.fillMaxWidth(),
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_onboarding_impl_not_now),
                    onClick = onNext,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            state.isLast -> {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_onboarding_impl_scan_now),
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth(),
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_onboarding_impl_look_around),
                    onClick = onLookAround,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            else -> {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_onboarding_impl_next),
                    onClick = onNext,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun Dots(current: Int) {
    val description = stringResource(R.string.os_feature_onboarding_impl_step, current + 1, OnboardingUiState.PAGES)
    Row(
        Modifier.semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(OnboardingUiState.PAGES) { index ->
            Box(
                Modifier
                    .size(if (index == current) 10.dp else 8.dp)
                    .clip(CircleShape)
                    .background(if (index == current) OsTheme.colors.accent else OsTheme.colors.outline),
            )
        }
    }
}

private const val CAMERA_PAGE = 1

private data class Page(val art: PaperCutArt, val title: Int, val body: Int) {
    companion object {
        fun of(index: Int): Page = when (index) {
            0 -> Page(
                PaperCutArt.PRIVACY,
                R.string.os_feature_onboarding_impl_privacy_title,
                R.string.os_feature_onboarding_impl_privacy_body,
            )

            1 -> Page(
                PaperCutArt.CAMERA,
                R.string.os_feature_onboarding_impl_camera_title,
                R.string.os_feature_onboarding_impl_camera_body,
            )

            else -> Page(
                PaperCutArt.PAGE,
                R.string.os_feature_onboarding_impl_scan_title,
                R.string.os_feature_onboarding_impl_scan_body,
            )
        }
    }
}
