// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.annot.PdfAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * The recording panel of a voice comment (FR-ANN-010): it asks for the microphone the first time, shows whether it is recording and for
 * how long, and ends with Stop and keep (the comment is pinned where the person tapped) or Cancel (nothing is placed).
 */
@Composable
internal fun AnnotateVoicePanel(
    voice: VoicePlacement,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    // The panel is for one placement: the recorder is cancelled when the panel leaves the screen, so no recording outlives it.
    val context = LocalContext.current
    val recorder = remember { VoiceCommentRecorder(context) }
    DisposableEffect(recorder) {
        onDispose { recorder.close() }
    }
    var recording by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }
    var denied by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(recording) {
        seconds = 0
        while (recording) {
            delay(ONE_SECOND_MS)
            seconds += 1
        }
    }
    val scope = rememberCoroutineScope()
    // The recorder is prepared off the main thread: preparing the microphone can take long enough to stall the screen. A second Start
    // while the first is still preparing starts nothing, so two recorders are never prepared at once.
    val preparing = remember { AtomicBoolean(false) }
    val begin: () -> Unit = {
        denied = false
        failed = false
        if (preparing.compareAndSet(false, true)) {
            scope.launch {
                val started = withContext(Dispatchers.IO) { recorder.start() }
                preparing.set(false)
                if (started) recording = true else failed = true
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            begin()
        } else {
            denied = true
        }
    }
    val start: () -> Unit = {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            begin()
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    // A second Stop while the first is still finishing starts nothing: the first takes the audio, and a second finish would send an
    // empty recording that drops the comment.
    val finishing = remember { AtomicBoolean(false) }
    val stop: () -> Unit = {
        if (finishing.compareAndSet(false, true)) {
            // The recording is finished and read back on the IO dispatcher: a long recording is a large file, and reading
            // it would stall the screen.
            scope.launch {
                val audio = withContext(Dispatchers.IO) { recorder.stop() }
                recording = false
                onAction(PdfViewerAction.Annotate(AnnotateAction.VoiceRecorded(audio)))
                finishing.set(false)
            }
        }
    }
    val cancel: () -> Unit = {
        recorder.cancel()
        recording = false
        onAction(PdfViewerAction.Annotate(AnnotateAction.CancelVoice))
    }
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_title),
                style = AppType.pageCounter,
                color = OsTheme.colors.ink,
            )
            Text(
                text = if (recording) {
                    stringResource(
                        ViewerR.string.os_feature_viewer_impl_annotate_voice_recording,
                        formatElapsed(seconds),
                    )
                } else {
                    stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_ready)
                },
                style = AppType.metadata,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (denied) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_denied),
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (failed) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_failed),
                    style = AppType.metadata,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_cancel),
                    onClick = cancel,
                )
                Box(modifier = Modifier.width(8.dp))
                if (recording) {
                    OsPrimaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_stop),
                        onClick = stop,
                    )
                } else {
                    OsPrimaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_start),
                        onClick = start,
                    )
                }
            }
        }
    }
}

/**
 * Plays the voice comment selected on the page (FR-ANN-010): a chip that plays it, and the same chip reading Stop while it plays. A
 * comment that cannot be played says so here.
 */
@Composable
internal fun AnnotateVoicePlayback(attachment: PdfAttachment, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val player = remember(attachment) { VoiceCommentPlayer(context) }
    DisposableEffect(player) {
        onDispose { player.stop() }
    }
    var playing by remember(attachment) { mutableStateOf(false) }
    var failed by remember(attachment) { mutableStateOf(false) }
    // A start is in progress while the copy is written and prepared off the main thread; a second tap meanwhile starts nothing.
    var starting by remember(attachment) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsChip(
                text = if (playing) {
                    stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_stop_playing)
                } else {
                    stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_play)
                },
                selected = playing,
                onClick = {
                    if (playing) {
                        player.stop()
                        playing = false
                    } else if (!starting) {
                        failed = false
                        starting = true
                        // Set before the copy is prepared, so the playback's own end (which can come before the start returns) is the last word.
                        playing = true
                        scope.launch {
                            val started = withContext(Dispatchers.IO) { player.play(attachment.bytes) { playing = false } }
                            starting = false
                            if (!started) {
                                playing = false
                                failed = true
                            }
                        }
                    }
                },
                modifier = Modifier.heightIn(min = PLAY_TOUCH_HEIGHT).padding(vertical = 4.dp),
            )
        }
        if (failed) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_voice_play_failed),
                style = AppType.metadata,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private val BAR_SHAPE = RoundedCornerShape(28.dp)
private val BAR_INSET = 12.dp
private val PLAY_TOUCH_HEIGHT = 48.dp
private const val ONE_SECOND_MS = 1000L
