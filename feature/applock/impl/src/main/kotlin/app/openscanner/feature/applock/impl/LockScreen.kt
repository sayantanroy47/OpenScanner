// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperCutIcon
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.applock.api.AppLockState

/**
 * The lock: a full-screen covering of the app, which asks for the PIN, or the biometric when that is offered (FR-SEC-004).
 *
 * It is drawn in the same language as the first-run screens: a paper-cut picture, a calm headline, the words, and the
 * actions at the foot. The PIN pad sits on a glass panel, the Quiet glass surface the rest of the app uses for things that
 * float above the paper.
 *
 * [AppLockGate] puts this over the app; it is not a screen the navigation can reach, so nothing behind it is laid out
 * differently while it is up.
 */
@Composable
internal fun LockScreen(
    biometricOffered: Boolean,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<LockViewModel>(key = "app_lock_screen")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onBiometric = rememberBiometricPrompt { viewModel.onAction(LockAction.BiometricSucceeded) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Offered once each time the lock comes up, so cancelling the prompt does not bring it straight back. The lock can now come
    // up while the app is in the background, where the prompt cannot show, so it waits until the app is in front.
    LaunchedEffect(biometricOffered) {
        if (biometricOffered) lifecycle.withResumed { onBiometric() }
    }
    LockScreenContent(
        state = state,
        biometricOffered = biometricOffered,
        onAction = viewModel::onAction,
        onBiometric = onBiometric,
        modifier = modifier,
    )
}

/** The lock screen as a function of its state, so it can be photographed in every state without a ViewModel. */
@Composable
internal fun LockScreenContent(
    state: LockUiState,
    biometricOffered: Boolean,
    onAction: (LockAction) -> Unit,
    onBiometric: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(OsTheme.colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // The shield is decoration. On a phone of 800 dp or less it pushed Unlock below the fold, where nothing said it was, and a
        // PIN typed in full seemed to do nothing; there the pad and the button come first.
        val roomy = maxHeight >= ROOMY_HEIGHT
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = if (roomy) 40.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (roomy) {
                PaperCutIcon(PaperCutArt.PRIVACY, size = 112.dp, float = true)
                Spacer(Modifier.height(24.dp))
            }
            Text(
                text = stringResource(R.string.os_feature_applock_impl_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(
                    if (biometricOffered) {
                        R.string.os_feature_applock_impl_body_biometric
                    } else {
                        R.string.os_feature_applock_impl_body_pin
                    },
                ),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            GlassSurface(
                state = rememberGlassState(),
                shape = RoundedCornerShape(OsTheme.shape.panel),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    PinDots(entered = state.digits.length)
                    // A minimum, not a height: at 200 % font a wrong-PIN line wraps to two or three lines, and a fixed 44 dp box let it run
                    // down over the PIN pad.
                    Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                        PinMessageText(state.message)
                    }
                    PinPad(
                        onDigit = { onAction(LockAction.Digit(it)) },
                        onDelete = { onAction(LockAction.Delete) },
                        enabled = state.keysEnabled,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_applock_impl_unlock),
                onClick = { onAction(LockAction.Submit) },
                enabled = state.canSubmit,
                modifier = Modifier.fillMaxWidth(),
            )
            if (biometricOffered) {
                Spacer(Modifier.height(8.dp))
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_applock_impl_use_biometric),
                    onClick = onBiometric,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // Only when the PIN cannot be read: the way out that keeps the documents (A11b-007). The confirmation says what it does.
            if (state.resetOffered) {
                Spacer(Modifier.height(8.dp))
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_applock_impl_reset_action),
                    onClick = { onAction(LockAction.AskReset) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (state.confirmingReset) {
            ConfirmSheet(
                title = stringResource(R.string.os_feature_applock_impl_reset_title),
                consequence = stringResource(R.string.os_feature_applock_impl_reset_body),
                confirmLabel = stringResource(R.string.os_feature_applock_impl_reset_confirm),
                keepLabel = stringResource(R.string.os_feature_applock_impl_cancel),
                onConfirm = { onAction(LockAction.ConfirmReset) },
                onDismiss = { onAction(LockAction.CancelReset) },
                danger = false,
            )
        }
    }
}

/** The height from which the lock screen has room for its shield above the PIN pad and the Unlock button. */
private val ROOMY_HEIGHT = 830.dp

/**
 * Covers the app with the lock while it is up, and with a blank page while the lock state is not yet known.
 *
 * The content underneath stays composed, so the navigation keeps its place and comes back as it was. It is hidden from
 * accessibility and its touches are swallowed. The lock is shown in a full-screen window of its own, above any sheet or
 * dialog the content had open. Back, while locked, sends the app to the background rather than through the screen
 * underneath.
 */
@Composable
fun AppLockGate(
    lock: AppLockController,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val state by lock.state.collectAsStateWithLifecycle()
    val covered = state !is AppLockState.Open
    val context = LocalContext.current
    // The activity's lifecycle, handed into the lock's window, so the biometric prompt waits for the activity to be in front.
    val lifecycleOwner = LocalLifecycleOwner.current
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)) {
            content()
        }
        when (val current = state) {
            AppLockState.Open -> Unit

            AppLockState.Unknown -> Box(
                Modifier
                    .fillMaxSize()
                    .background(OsTheme.colors.background)
                    .swallowTouches(),
            )

            // The lock is its own window. A bottom sheet or dialog the content had open is a window of its own above the
            // activity's, so a lock drawn in the activity's window would sit under it, and the sheet would stay usable. A
            // window added now goes above every window already open, and Back goes to it first.
            is AppLockState.Locked -> Dialog(
                onDismissRequest = {},
                properties = DialogProperties(
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    BackHandler {
                        context.fragmentActivity()?.moveTaskToBack(true)
                    }
                    LockScreen(
                        biometricOffered = current.biometricOffered,
                        modifier = Modifier.fillMaxSize().swallowTouches(),
                    )
                }
            }
        }
    }
}

/** Consumes every pointer event, so nothing under this layer receives a touch. */
private fun Modifier.swallowTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent().changes.forEach { it.consume() }
        }
    }
}
