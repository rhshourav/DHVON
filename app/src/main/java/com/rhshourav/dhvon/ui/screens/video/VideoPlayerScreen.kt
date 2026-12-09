// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.screens.video

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.media.AudioManager
import android.os.SystemClock
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.rhshourav.dhvon.R
import com.rhshourav.dhvon.data.local.LONG_VIDEO_THRESHOLD_MS
import com.rhshourav.dhvon.data.local.VideoCheckpointEntity
import com.rhshourav.dhvon.data.settings.ProgressStyle
import com.rhshourav.dhvon.domain.formatDuration
import com.rhshourav.dhvon.player.buildTextureViewColorPaint
import com.rhshourav.dhvon.ui.components.DhvonSeekBar
import com.rhshourav.dhvon.ui.components.LoudControlResumeSync
import com.rhshourav.dhvon.ui.components.LoudModeClarityPill
import com.rhshourav.dhvon.ui.components.LoudModeCornerButton
import com.rhshourav.dhvon.ui.components.ShuffleToggleButton
import com.rhshourav.dhvon.ui.components.rememberSymmetricInsets
import com.rhshourav.dhvon.ui.components.rememberPositionMs
import com.rhshourav.dhvon.ui.theme.LocalDhvon
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the screen needs from the hosting Activity (window-level things Compose can't do itself). */
interface PlayerHost {
    fun currentBrightness(): Float
    fun setBrightness(value: Float)
    fun toggleOrientation()
    fun lockOrientationFor(width: Int, height: Int)
    fun enterPip()
    fun finishPlayer()
}

private enum class HudKind { NONE, BRIGHTNESS, DIM, VOLUME, SEEK, ZOOM }

/** The panel's lowest real brightness (the window can't go to exactly 0) — shown as "0 %". */
private const val BRIGHTNESS_MIN = 0.01f
/** Strongest "extra dim" overlay: 85 % black, so the screen never goes fully unreadable. */
private const val MAX_EXTRA_DIM = 0.85f
private val DimBlue = Color(0xFF3B82F6)
/** Portrait bottom row, left group: Lock button (40 dp) + 2 dp gap + icon-only Loud button (36 dp). Reserved even while Loud is hidden. */
private val LeftClusterWidth: Dp = 78.dp

/** One handler per recomposition; the gesture detector always reads the latest through rememberUpdatedState. */
/** Strips along each screen edge where touches are ignored, so Android's back / home / notification gestures never move the video. */
private class DeadZone(val left: Float, val top: Float, val right: Float, val bottom: Float)

private class GestureHandler(
    val deadZone: DeadZone,
    val onTap: (Offset) -> Unit,
    val onSeekStart: () -> Unit, val onSeekDrag: (Float) -> Unit, val onSeekEnd: () -> Unit,
    val onBrightness: (Float) -> Unit, val onVolume: (Float) -> Unit, val onVerticalEnd: () -> Unit,
    val onZoom: (Float, Offset) -> Unit,
)

/**
 * Single-pointer-state-machine gesture layer (one detector avoids the classic tap/drag/pinch conflicts):
 *  - tap / double-tap handled by the caller from [GestureHandler.onTap]
 *  - horizontal drag  → slide-to-seek
 *  - vertical drag    → left half brightness, right half volume
 *  - two fingers      → pinch zoom + pan
 */
private fun Modifier.videoGestures(handler: State<GestureHandler>): Modifier = pointerInput(Unit) { detect(handler) }

private suspend fun PointerInputScope.detect(handler: State<GestureHandler>) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val h = handler.value
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        val dz = h.deadZone
        val at = down.position
        // Started inside the edge buffer → this belongs to the system (back gesture etc.). Don't track it at all.
        if (at.x < dz.left || at.x > width - dz.right || at.y < dz.top || at.y > height - dz.bottom) return@awaitEachGesture
        var mode = 0 // 0 undecided · 1 seek · 2 brightness · 3 volume · 4 zoom
        var total = Offset.Zero
        do {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (pressed >= 2) {
                if (mode == 1) h.onSeekEnd() else if (mode == 2 || mode == 3) h.onVerticalEnd()
                mode = 4
                val zoom = event.calculateZoom()
                val pan = event.calculatePan()
                if (zoom != 1f || pan != Offset.Zero) h.onZoom(zoom, pan)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            } else if (mode != 4) {
                val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                val delta = change.positionChange()
                total += delta
                if (mode == 0 && total.getDistance() > slop) {
                    mode = if (abs(total.x) > abs(total.y)) 1 else if (down.position.x < width / 2f) 2 else 3
                    if (mode == 1) h.onSeekStart()
                }
                if (mode != 0 && change.positionChanged()) {
                    change.consume()
                    when (mode) {
                        1 -> h.onSeekDrag(delta.x)
                        2 -> h.onBrightness(-delta.y / height)
                        3 -> h.onVolume(-delta.y / height)
                    }
                }
            }
        } while (event.changes.any { it.pressed })
        when (mode) {
            0 -> h.onTap(down.position)
            1 -> h.onSeekEnd()
            2, 3 -> h.onVerticalEnd()
        }
    }
}

@Composable
fun VideoPlayerScreen(vm: VideoPlayerViewModel, host: PlayerHost, inPip: Boolean) {
    val p = LocalDhvon.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val player by vm.playerFlow.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val cues by vm.cues.collectAsStateWithLifecycle()
    val pb by vm.playback.state.collectAsStateWithLifecycle()
    val audioMode by vm.audioMode.collectAsStateWithLifecycle()
    val peaks by vm.peaks.collectAsStateWithLifecycle()
    val checkpoints by vm.checkpoints.collectAsStateWithLifecycle()
    val speaker = vm.effects.speaker
    val loudOn by speaker.userLoudModeEnabled.collectAsStateWithLifecycle()
    // Loud is offered only on the phone speaker AND at full media volume. The monitor switches Loud off by itself the moment either stops
    // holding (Volume Down, headphones / Bluetooth / USB connecting), so a hidden button never leaves it armed.
    val loudEligible by speaker.isLoudControlEligible.collectAsStateWithLifecycle()
    LoudControlResumeSync(speaker::refresh)
    // Leaving the screen (home button, another app): remember where a long video was left.
    val stopOwner = LocalLifecycleOwner.current
    DisposableEffect(stopOwner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) vm.checkpointNow() }
        stopOwner.lifecycle.addObserver(observer)
        onDispose { stopOwner.lifecycle.removeObserver(observer) }
    }
    val exoPosition by rememberPositionMs(player)
    // LibVLC software fallback: when active, position / duration / play state come from VLC and every control drives it.
    val fb by vm.fallback.collectAsStateWithLifecycle()
    val vlcPlaying by vm.vlcPlaying.collectAsStateWithLifecycle()
    val vlcPos by vm.vlcPosition.collectAsStateWithLifecycle()
    val vlcDur by vm.vlcDuration.collectAsStateWithLifecycle()
    val vlc = remember { LibVlcHandle() }
    val dsp by vm.effects.state.collectAsStateWithLifecycle()
    val extraDim by vm.extraDim.collectAsStateWithLifecycle()
    val contrast by vm.contrast.collectAsStateWithLifecycle()
    val blackOffset by vm.blackOffset.collectAsStateWithLifecycle()
    // Neutral (1.0 / 0.0) → null: no layer paint at all, so normal and HDR playback are untouched. One paint serves both engines.
    val colorPaint = remember(contrast, blackOffset) { buildTextureViewColorPaint(contrast, blackOffset) }
    val brightnessEpoch by vm.brightnessEpoch.collectAsStateWithLifecycle()
    val position = if (fb.active) vlcPos else exoPosition
    val playing = if (fb.active) vlcPlaying else ui.isPlaying
    val durationMs = if (fb.active && vlcDur > 0) vlcDur else ui.durationMs
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var lockHint by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var playlistOpen by remember { mutableStateOf(false) }
    // Every video opens in Crop / Fill; your choice sticks while you move through the queue and resets on the next open.
    var aspect by remember(brightnessEpoch) { mutableStateOf(AspectMode.FILL) }
    var zoom by remember(brightnessEpoch) { mutableFloatStateOf(1f) }
    var pan by remember(brightnessEpoch) { mutableStateOf(Offset.Zero) }
    var brightness by remember(brightnessEpoch) { mutableFloatStateOf(host.currentBrightness()) }
    var volume by remember(brightnessEpoch) { mutableFloatStateOf(vm.currentVolumePercent()) }
    var hud by remember { mutableStateOf(HudKind.NONE) }
    var hudStamp by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubTarget by remember { mutableLongStateOf(0L) }
    var scrubBase by remember { mutableLongStateOf(0L) }
    var lastScrubSeek by remember { mutableLongStateOf(0L) }
    var skipSide by remember { mutableIntStateOf(0) }
    var skipTotal by remember { mutableIntStateOf(0) }
    var skipStamp by remember { mutableIntStateOf(0) }
    var skipWindowUntil by remember { mutableLongStateOf(0L) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var pendingTap by remember { mutableStateOf<Job?>(null) }

    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.loadExternalSubtitle(uri) }

    // ---- side effects
    LaunchedEffect(ui.mediaKey, ui.videoWidth, ui.videoHeight, audioMode) {
        if (!audioMode && ui.videoWidth > 0 && ui.videoHeight > 0) host.lockOrientationFor(ui.videoWidth, ui.videoHeight)
    }
    // Audio mode is a portrait experience: rotate up when entering it; leaving restores the video's own orientation (effect above).
    LaunchedEffect(audioMode) { if (audioMode) host.lockOrientationFor(1, 2) }
    LaunchedEffect(ui.notice) { ui.notice?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); vm.consumeNotice() } }
    // LibVLC fallback: the same paint goes on VLC's TextureView. The TextureView exists once VLC's layout is attached, hence the short retry.
    val rootView = LocalView.current
    LaunchedEffect(fb.active, fb.uri, colorPaint) {
        if (!fb.active) return@LaunchedEffect
        val paint = colorPaint
        repeat(40) {
            val tv = rootView.findVlcTextureView()
            if (tv != null) { tv.setLayerPaint(paint); return@LaunchedEffect }
            delay(50)
        }
    }
    LaunchedEffect(controlsVisible, playing, menuOpen, playlistOpen, scrubbing, interaction) {
        if (controlsVisible && playing && !menuOpen && !playlistOpen && !scrubbing) { delay(settings.controlsHideSeconds * 1000L); controlsVisible = false }
    }
    LaunchedEffect(hud, hudStamp, scrubbing) { if (hud != HudKind.NONE && !scrubbing) { delay(900); hud = HudKind.NONE } }
    LaunchedEffect(skipStamp) { if (skipSide != 0) { delay(800); skipSide = 0; skipTotal = 0 } }
    LaunchedEffect(lockHint) { if (lockHint) { delay(2500); lockHint = false } }
    BackHandler(enabled = menuOpen || playlistOpen || locked) { if (playlistOpen) playlistOpen = false else if (menuOpen) menuOpen = false else lockHint = true }

    // ---- LibVLC housekeeping: ExoPlayer pauses on "becoming noisy" and when the app stops; VLC has to be told.
    if (fb.active) {
        DisposableEffect(Unit) {
            val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { vm.setVlcPlaying(false) } }
            ContextCompat.registerReceiver(ctx, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, settings.backgroundPlay) {
            val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && !settings.backgroundPlay) vm.setVlcPlaying(false) }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }

    // The Bluetooth pill sits below the top bar while the controls are showing, and tucks up to the edge when they hide.
    // Same inset on opposite edges (see rememberSymmetricInsets): the camera side no longer gets a gap the other side lacks.
    val safeInsets = rememberSymmetricInsets()
    val safeTop = safeInsets.calculateTopPadding()
    val btTopTarget = when {
        audioMode -> safeTop + 60.dp
        controlsVisible && !locked -> safeTop + if (landscape) 56.dp else 100.dp
        else -> safeTop + 10.dp
    }
    val btTop by animateDpAsState(btTopTarget, label = "bt_top")

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        if (audioMode && !inPip) {
            AudioModeUi(vm, player, ui, pb, settings, peaks, onShowVideo = { vm.setAudioMode(false) }, onClose = { host.finishPlayer() })
            BluetoothSwitchBanner(vm.effects.bluetoothConnectedEvent, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = btTop))
            return@BoxWithConstraints
        }
        val widthPx = constraints.maxWidth.toFloat()
        val fit = if (ui.videoWidth > 0 && ui.videoHeight > 0) min(widthPx / ui.videoWidth, constraints.maxHeight.toFloat() / ui.videoHeight) else 1f
        val effectiveZoom = zoom * if (aspect == AspectMode.ORIGINAL && fit > 0f) 1f / fit else 1f

        fun poke() { interaction++ }

        // Transport helpers: while the LibVLC fallback plays, the same buttons, seek bar and gestures drive VLC instead of ExoPlayer.
        fun nowMs(): Long = if (fb.active) vlcPos else player.currentPosition
        fun seekTo(ms: Long) { if (fb.active) { vlc.seekTo(ms); vm.setVlcPosition(ms) } else vm.scrubTo(ms) }
        fun finishScrub(ms: Long) {
            // ExoPlayer: the ViewModel judges the seek itself. VLC: it only sees the seek through here.
            if (fb.active) { vm.onUserSeek(if (scrubbing) scrubBase else nowMs(), ms); seekTo(ms) } else vm.finishScrub(ms)
        }
        fun seekBy(deltaMs: Long) {
            if (fb.active) seekTo((vlcPos + deltaMs).coerceIn(0L, if (durationMs > 0) durationMs else Long.MAX_VALUE)) else vm.skipBy(deltaMs)
        }
        fun togglePlayback() { if (fb.active) vm.toggleVlcPlaying() else vm.togglePlay() }
        fun previous() { if (fb.active && vlcPos > 3_000L) seekTo(0L) else vm.playback.previous() }
        /** One tap on a saved resume point. The spot we are leaving is saved first if this is a big step back, so the jump can be undone. */
        fun jumpToCheckpoint(ms: Long) { vm.onUserSeek(nowMs(), ms); seekTo(ms); poke() }
        fun skip(side: Int) {
            val sec = settings.doubleTapSeconds
            if (skipSide == side && SystemClock.uptimeMillis() < skipWindowUntil) skipTotal += sec else { skipSide = side; skipTotal = sec }
            seekBy(side * sec * 1000L)
            skipWindowUntil = SystemClock.uptimeMillis() + 800
            skipStamp++
        }
        fun handleTap(pos: Offset) {
            val now = SystemClock.uptimeMillis()
            if (!settings.gestureDoubleTap) { controlsVisible = !controlsVisible; poke(); return }
            val region = if (pos.x < widthPx * 0.35f) -1 else if (pos.x > widthPx * 0.65f) 1 else 0
            when {
                region != 0 && now < skipWindowUntil -> skip(region)                       // keep tapping to accumulate
                now - lastTapAt < 280 -> {                                                  // double tap
                    pendingTap?.cancel(); lastTapAt = 0
                    if (region == 0) togglePlayback() else skip(region)
                }
                else -> {                                                                   // maybe a single tap
                    lastTapAt = now
                    pendingTap?.cancel()
                    pendingTap = scope.launch { delay(280); controlsVisible = !controlsVisible; poke() }
                }
            }
        }

        var startHintShown by remember(ui.mediaKey) { mutableStateOf(false) }
        var startHintVisible by remember(ui.mediaKey) { mutableStateOf(false) }
        val hasResumePoints = durationMs > LONG_VIDEO_THRESHOLD_MS && checkpoints.isNotEmpty()
        LaunchedEffect(ui.mediaKey, hasResumePoints) {
            if (hasResumePoints && !startHintShown && nowMs() < 15_000L) {
                startHintShown = true; startHintVisible = true
                delay(6_000); startHintVisible = false
            }
        }

        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val sysGestures = WindowInsets.systemGestures
        val bufferPx = with(density) { settings.edgeBufferDp.dp.toPx() }
        val capPx = with(density) { 72.dp.toPx() }
        val deadZone = DeadZone(
            left = max(bufferPx, sysGestures.getLeft(density, layoutDirection).toFloat()).coerceAtMost(capPx),
            top = max(bufferPx, sysGestures.getTop(density).toFloat()).coerceAtMost(capPx),
            right = max(bufferPx, sysGestures.getRight(density, layoutDirection).toFloat()).coerceAtMost(capPx),
            bottom = max(bufferPx, sysGestures.getBottom(density).toFloat()).coerceAtMost(capPx),
        )
        val handler = rememberUpdatedState(
            GestureHandler(
                deadZone = deadZone,
                onTap = ::handleTap,
                onSeekStart = { if (settings.gestureSeek) { scrubbing = true; scrubBase = nowMs(); scrubTarget = scrubBase; hud = HudKind.SEEK; hudStamp++; if (!fb.active) vm.beginScrub() } },
                onSeekDrag = { dx ->
                    val dur = durationMs
                    if (settings.gestureSeek && scrubbing && dur > 0) {
                        val msPerPx = min(dur, 600_000L).toFloat() / widthPx * settings.seekSensitivity
                        scrubTarget = (scrubTarget + dx * msPerPx).toLong().coerceIn(0L, dur)
                        hud = HudKind.SEEK; hudStamp++
                        val now = SystemClock.uptimeMillis()
                        if (now - lastScrubSeek > 120) { seekTo(scrubTarget); lastScrubSeek = now }   // throttled live preview
                    }
                },
                onSeekEnd = { if (scrubbing) { finishScrub(scrubTarget); scrubbing = false; hudStamp++ } },
                onBrightness = { d ->
                    if (settings.gestureBrightness) {
                        // One continuous axis: swiping down lowers the real brightness to its minimum and *stays there*; going on
                        // swiping then deepens the "extra dim" overlay. Swiping up undoes the dim first, then raises brightness.
                        val step = d * 1.2f * settings.brightnessSensitivity
                        var b = brightness
                        var dim = vm.extraDim.value
                        if (step > 0f) {
                            val undo = min(dim, step)
                            dim -= undo
                            b += step - undo
                        } else if (step < 0f) {
                            val use = min(b - BRIGHTNESS_MIN, -step)
                            b -= use
                            dim += -step - use
                        }
                        brightness = b.coerceIn(BRIGHTNESS_MIN, 1f)
                        vm.setExtraDim(dim)
                        host.setBrightness(brightness)
                        hud = if (vm.extraDim.value > 0f) HudKind.DIM else HudKind.BRIGHTNESS
                        hudStamp++
                    }
                },
                onVolume = { d ->
                    if (settings.gestureVolume) {
                        // The system (or the headphone safety cap) may have changed the volume since the last swipe.
                        if (hud != HudKind.VOLUME) volume = vm.currentVolumePercent()
                        volume = (volume + d * 150f * settings.volumeSensitivity).coerceIn(0f, 150f)
                        vm.setVolumePercent(volume); hud = HudKind.VOLUME; hudStamp++
                    }
                },
                onVerticalEnd = { hudStamp++ },
                onZoom = { z, panDelta ->
                    if (settings.gestureZoom) {
                    zoom = (zoom * z).coerceIn(0.5f, 4f)
                    pan = if (zoom > 1f) pan + panDelta else Offset.Zero
                    hud = HudKind.ZOOM; hudStamp++
                    }
                },
            )
        )

        // 1 — video surface: ExoPlayer (TextureView so zoom/pan transforms are rock solid), or LibVLC for files MediaCodec can't decode
        if (fb.active) {
            val vlcLoudMode = loudOn && loudEligible
            val baseVolPercent = if (volume > 100f) volume.roundToInt() else 100
            val vlcVolumePercent = if (vlcLoudMode) maxOf(baseVolPercent, 130) else baseVolPercent
            key(fb.uri) {
                LibVlcFallbackPlayer(
                    uri = fb.uri.toUri(),
                    isPlaying = vlcPlaying,
                    playbackSpeed = ui.speed,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
                    startPositionMs = fb.startMs,
                    volumePercent = vlcVolumePercent,
                    loudMode = vlcLoudMode,
                    scaleType = aspect.toVlcScale(),
                    handle = vlc,
                    onTimeChanged = vm::onVlcTime,
                    onLengthChanged = vm::onVlcLength,
                    onEnded = { if (vm.onVlcEnded()) vlc.restart() },
                    onError = vm::onVlcError,
                    onVideoSize = { w, h -> host.lockOrientationFor(w, h) },
                    onFirstFrame = vm::onVlcFirstFrame,
                    onAudioFocusLost = { vm.setVlcPlaying(false) },
                    preferEnglishAudio = settings.preferEnglishAudio,
                )
            }
        } else {
            VideoSurface(player, aspect, effectiveZoom, pan, colorPaint, Modifier.fillMaxSize())
        }

        // 2 — subtitles (our own pipeline → supports sync offset + styling)
        AndroidView(
            factory = { c -> SubtitleView(c).apply { setApplyEmbeddedStyles(false); setApplyEmbeddedFontSizes(false) } },
            update = { sv ->
                sv.setCues(cues)
                sv.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, settings.subtitleSizeSp)
                sv.setStyle(
                    CaptionStyleCompat(
                        SubtitleColors[settings.subtitleColorIdx.coerceIn(SubtitleColors.indices)].toArgb(),
                        if (settings.subtitleBackground) 0xAA000000.toInt() else android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null,
                    )
                )
                sv.setBottomPaddingFraction(if (controlsVisible && !locked && !inPip) 0.2f else 0.06f)
            },
            modifier = Modifier.fillMaxSize(),
        )

        // 2b — extra dim: a black layer over video + subtitles for when the panel's lowest brightness is still too bright (touch-transparent)
        if (extraDim > 0.001f && !inPip) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = extraDim * MAX_EXTRA_DIM)))

        // 3 — gestures (above video, below controls so buttons still win hit-testing)
        if (!inPip) {
            if (locked) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { lockHint = true } })
            else Box(Modifier.fillMaxSize().videoGestures(handler))
        }

        if (!inPip) {
            // 4 — HUDs
            if (skipSide != 0) SkipHud(skipSide, skipTotal, Modifier.align(if (skipSide < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 56.dp))
            when (hud) {
                HudKind.BRIGHTNESS -> {
                    val pct = ((brightness - BRIGHTNESS_MIN) / (1f - BRIGHTNESS_MIN)).coerceIn(0f, 1f)
                    LevelHud(Icons.Rounded.BrightnessMedium, pct, "${(pct * 100).roundToInt()}%", Modifier.align(Alignment.Center))
                }
                HudKind.DIM -> LevelHud(Icons.Rounded.Bedtime, extraDim, "Dim ${(extraDim * 100).roundToInt()}%", Modifier.align(Alignment.Center), barColor = DimBlue)
                HudKind.VOLUME -> LevelHud(if (volume <= 0f) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, volume / 150f, "${volume.roundToInt()}%", Modifier.align(Alignment.Center))
                HudKind.SEEK -> SeekHud(scrubTarget, scrubTarget - scrubBase, Modifier.align(Alignment.Center))
                HudKind.ZOOM -> Pill("Zoom ${(zoom * 100).roundToInt()}%", Modifier.align(Alignment.Center))
                HudKind.NONE -> {}
            }
            if (ui.isPreparingVideo || (ui.buffering && !fb.active)) CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Color.White, strokeWidth = 3.dp)

            // 5 — controls
            AnimatedVisibility(controlsVisible && !locked, Modifier.fillMaxSize().alpha(1f - 0.5f * extraDim), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize()) {
                    val topActions: @Composable RowScope.() -> Unit = {
                        val btn = Modifier.size(if (landscape) 40.dp else 36.dp)   // nine buttons must fit a 360 dp phone
                        IconButton({
                            poke()
                            val on = !settings.backgroundPlay
                            vm.setBackgroundPlay(on)
                            Toast.makeText(ctx, if (on) "Background play on — sound keeps playing when you leave" else "Background play off", Toast.LENGTH_SHORT).show()
                        }, btn) { Icon(Icons.Rounded.Headphones, "Background play", tint = if (settings.backgroundPlay) p.accentSecondary else Color.White) }
                        IconButton({
                            poke()
                            when {
                                fb.active -> Toast.makeText(ctx, "Lo-Fi needs the standard player — not available with the VLC engine", Toast.LENGTH_SHORT).show()
                                else -> {
                                    val on = !dsp.lofiEnabled
                                    vm.effects.setLofiMode(on)
                                    Toast.makeText(ctx, if (on) "Lo-Fi on — slowed 0.88× with reverb" else "Lo-Fi off", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }, btn) { Icon(Icons.Rounded.Album, "Lo-Fi mode", tint = if (dsp.lofiEnabled) p.accentSecondary else Color.White) }
                        IconButton({
                            poke()
                            val active = dsp.enabled && dsp.dynamicAdaptiveEnabled
                            when {
                                fb.active -> Toast.makeText(ctx, "Auto EQ needs the standard player — not available with the VLC engine", Toast.LENGTH_SHORT).show()
                                !dsp.dspSupported -> Toast.makeText(ctx, "Auto EQ needs Android 9 or newer", Toast.LENGTH_SHORT).show()
                                else -> {
                                    if (!active && !dsp.enabled) vm.effects.setEnabled(true)   // turning Auto EQ on also wakes the EQ chain
                                    vm.effects.setDynamicAdaptive(!active)
                                    Toast.makeText(ctx, if (!active) "Auto EQ on — adapts to the sound live" else "Auto EQ off", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }, btn) { Icon(Icons.Rounded.AutoAwesome, "Auto EQ", tint = if (dsp.enabled && dsp.dynamicAdaptiveEnabled && dsp.dspSupported) p.accentSecondary else Color.White) }
                        IconButton({
                            poke()
                            // Fit → Crop/Fill → Stretch → 16:9 → 4:3 → 100 %, same modes as Quick settings → Aspect Ratio
                            val modes = AspectMode.entries
                            val next = modes[(modes.indexOf(aspect) + 1) % modes.size]
                            aspect = next
                            if (next != AspectMode.ORIGINAL) { zoom = 1f; pan = Offset.Zero }
                            Toast.makeText(ctx, "Aspect ratio: ${next.label}", Toast.LENGTH_SHORT).show()
                        }, btn) { Icon(Icons.Rounded.AspectRatio, "Aspect ratio", tint = Color.White) }
                        IconButton({ vm.setAudioMode(true) }, btn) { Icon(Icons.Rounded.GraphicEq, "Audio mode", tint = Color.White) }
                        IconButton({ poke(); host.enterPip() }, btn) { Icon(Icons.Rounded.PictureInPictureAlt, "Pop-up window", tint = Color.White) }
                        IconButton({ poke(); playlistOpen = true }, btn) { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, "Playlist", tint = Color.White) }
                        IconButton({ poke(); vm.toggleSubtitles() }, btn) {
                            Icon(if (ui.subtitlesEnabled) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionDisabled, "Subtitles", tint = if (ui.subtitlesEnabled) p.accentSecondary else Color.White)
                        }
                        IconButton({ menuOpen = !menuOpen }, btn) { Icon(Icons.Rounded.Settings, "Settings", tint = Color.White) }
                    }
                    Column(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)))
                            .padding(safeInsets).padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton({ host.finishPlayer() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
                            Text(ui.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                            if (fb.active) EngineBadge()
                            // Title row (not the 9-button action row, which already fills a 360 dp phone).
                            ShuffleToggleButton(
                                active = ui.shuffleEnabled,
                                onClick = {
                                    poke()
                                    val on = !ui.shuffleEnabled
                                    vm.toggleShuffle()
                                    Toast.makeText(ctx, if (on) "Shuffle on" else "Shuffle off", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(40.dp), offTint = Color.White,
                                enabled = pb.queue.size > 1 || ui.shuffleEnabled,
                            )
                            if (landscape) topActions()
                        }
                        if (!landscape) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { topActions() }
                    }
                    // Built-in phone speaker at full media volume only (hidden otherwise: volume below max, headphones, Bluetooth, USB DAC, HDMI, cast)
                    val speakerLoudAvailable = loudEligible
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))))
                            .padding(safeInsets).padding(horizontal = 12.dp).padding(top = 12.dp, bottom = 6.dp),
                    ) {
                        if (durationMs > LONG_VIDEO_THRESHOLD_MS && checkpoints.isNotEmpty()) {
                            CheckpointChips(checkpoints, { jumpToCheckpoint(it.positionMs) }, Modifier.padding(bottom = 6.dp))
                        }
                        // Floating clarity trade-off pill above the seek bar (only in built-in speaker mode when Loud Mode is ON)
                        LoudModeClarityPill(
                            visible = speakerLoudAvailable && loudOn,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        val dur = max(durationMs, 1L)
                        val shown = if (scrubbing) scrubTarget else position
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatDuration(shown), color = Color.White, style = MaterialTheme.typography.labelMedium)
                            DhvonSeekBar(
                                fraction = shown.coerceIn(0L, dur).toFloat() / dur,
                                style = if (settings.videoProgressStyle == ProgressStyle.WAVE) ProgressStyle.FLAT else settings.videoProgressStyle,
                                trackColor = Color.White.copy(alpha = 0.25f),
                                onScrub = { f ->
                                    if (!scrubbing && !fb.active) vm.beginScrub()
                                    if (!scrubbing) scrubBase = nowMs()
                                    scrubbing = true; scrubTarget = (f * dur).toLong()
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastScrubSeek > 120) { seekTo(scrubTarget); lastScrubSeek = now }
                                },
                                onSeekFinished = { f -> scrubTarget = (f * dur).toLong(); finishScrub(scrubTarget); scrubbing = false },
                                modifier = Modifier.weight(1f).height(32.dp).padding(horizontal = 8.dp),
                            )
                            Text(
                                if (settings.showRemainingTime) "-" + formatDuration((durationMs - shown).coerceAtLeast(0L)) else formatDuration(durationMs),
                                color = Color.White, style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        val hasQueue = pb.queue.size > 1
                        val transportControls: @Composable () -> Unit = {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton({ poke(); previous() }, Modifier.size(42.dp)) { Icon(Icons.Rounded.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(30.dp)) }
                                IconButton({ poke(); seekBy(-10_000) }, Modifier.size(42.dp)) { Icon(Icons.Rounded.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp)) }
                                Box(Modifier.size(54.dp).clip(CircleShape).background(Color(0xFFF5F7FA)).clickable { poke(); togglePlayback() }, contentAlignment = Alignment.Center) {
                                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pause", tint = Color(0xFF08090D), modifier = Modifier.size(34.dp))
                                }
                                IconButton({ poke(); seekBy(10_000) }, Modifier.size(42.dp)) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp)) }
                                IconButton({ poke(); vm.playback.next() }, Modifier.size(42.dp), enabled = hasQueue) {
                                    Icon(Icons.Rounded.SkipNext, "Next", tint = Color.White.copy(alpha = if (hasQueue) 1f else 0.35f), modifier = Modifier.size(30.dp))
                                }
                            }
                        }
                        if (landscape) {
                            Box(Modifier.fillMaxWidth()) {
                                Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    IconButton({ locked = true; controlsVisible = false; lockHint = true }, Modifier.size(40.dp)) {
                                        Icon(Icons.Rounded.LockOpen, "Lock screen", tint = Color.White, modifier = Modifier.size(22.dp))
                                    }
                                    LoudModeCornerButton(
                                        isSpeakerMode = speakerLoudAvailable,
                                        isLoudModeEnabled = loudOn,
                                        onToggleLoudMode = { poke(); speaker.setLoudModeEnabled(it) },
                                        showLabel = true,
                                    )
                                }
                                Box(Modifier.align(Alignment.Center)) { transportControls() }
                                IconButton({ poke(); host.toggleOrientation() }, Modifier.align(Alignment.CenterEnd).size(40.dp)) {
                                    Icon(Icons.Rounded.FullscreenExit, "Rotate", tint = Color.White, modifier = Modifier.size(24.dp))
                                }
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                // Fixed-width slot (Lock 40 + gap 2 + Loud 36): the Loud button fades and shrinks inside it, so hiding it never
                                // nudges the transport controls that SpaceBetween places relative to this group.
                                Row(Modifier.width(LeftClusterWidth), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    IconButton({ locked = true; controlsVisible = false; lockHint = true }, Modifier.size(40.dp)) {
                                        Icon(Icons.Rounded.LockOpen, "Lock screen", tint = Color.White, modifier = Modifier.size(22.dp))
                                    }
                                    LoudModeCornerButton(
                                        isSpeakerMode = speakerLoudAvailable,
                                        isLoudModeEnabled = loudOn,
                                        onToggleLoudMode = { poke(); speaker.setLoudModeEnabled(it) },
                                        showLabel = false,
                                    )
                                }
                                transportControls()
                                IconButton({ poke(); host.toggleOrientation() }, Modifier.size(40.dp)) {
                                    Icon(Icons.Rounded.Fullscreen, "Rotate", tint = Color.White, modifier = Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                }
            }

            // 5b — a long video that opened at the very start while resume points exist (an accidental restart): show them for a few
            // seconds even with the controls hidden. With the controls showing they are already part of them.
            AnimatedVisibility(
                startHintVisible && !locked && !controlsVisible,
                Modifier.align(Alignment.BottomCenter).padding(safeInsets).padding(bottom = 72.dp),
                enter = fadeIn(), exit = fadeOut(),
            ) { CheckpointChips(checkpoints, { jumpToCheckpoint(it.positionMs) }) }

            // 6 — quick settings menu
            if (menuOpen) {
                Box(Modifier.fillMaxSize().clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { menuOpen = false })
                QuickSettingsMenu(
                    ui, settings, aspect, onAspect = { aspect = it; if (it != AspectMode.ORIGINAL) { zoom = 1f; pan = Offset.Zero } }, vm = vm,
                    onLoadSubtitle = { subtitlePicker.launch(arrayOf("*/*")) },
                    onPip = { menuOpen = false; host.enterPip() },
                    onSeekCheckpoint = { menuOpen = false; jumpToCheckpoint(it) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(safeInsets).padding(top = 52.dp, end = 12.dp),
                )
            }

            // 6b — playlist panel: slides up from the bottom in the same glass style as the settings window
            AnimatedVisibility(playlistOpen, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { playlistOpen = false })
            }
            AnimatedVisibility(
                playlistOpen, Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            ) {
                VideoPlaylistPanel(
                    pb.queue, pb.currentIndex,
                    shuffleEnabled = ui.shuffleEnabled, onToggleShuffle = { vm.toggleShuffle() },
                    onPick = { vm.playback.skipTo(it); playlistOpen = false },
                    onRemove = { vm.playback.removeFromQueue(it) },
                    onClose = { playlistOpen = false },
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = maxHeight * 0.62f),
                )
            }

            // 7 — screen lock pill
            if (locked && lockHint) {
                Row(
                    Modifier.align(Alignment.BottomStart).padding(safeInsets).padding(24.dp).clip(CircleShape).background(p.elevated.copy(alpha = 0.95f))
                        .clickable { locked = false; lockHint = false; controlsVisible = true }.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Lock, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Text("Tap to unlock", color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
            }

            // 7b — "Switched to Bluetooth" pill (never intercepts touches)
            BluetoothSwitchBanner(vm.effects.bluetoothConnectedEvent, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = btTop))

            // error card
            ui.error?.let { msg ->
                Column(
                    Modifier.align(Alignment.Center).padding(32.dp).clip(RoundedCornerShape(20.dp)).background(p.card).padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Can't play this file", color = p.textPrimary, style = MaterialTheme.typography.titleMedium)
                    Text(msg, color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton({ vm.setDecoder(com.rhshourav.dhvon.data.settings.DecoderMode.SW) }) { Text("Try Software", color = p.textPrimary) }
                        OutlinedButton({ vm.enterVlcFallback("Chosen manually") }) { Text("Try VLC", color = p.textPrimary) }
                        Button({ host.finishPlayer() }, colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = Color.White)) { Text("Close") }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoSurface(player: Player, aspect: AspectMode, zoom: Float, pan: Offset, colorPaint: android.graphics.Paint?, modifier: Modifier) {
    val ratio = when (aspect) { AspectMode.R16_9 -> 16f / 9f; AspectMode.R4_3 -> 4f / 3f; else -> null }
    Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { c -> LayoutInflater.from(c).inflate(R.layout.view_player_texture, null, false) as PlayerView },
            update = { pv ->
                if (pv.player !== player) pv.player = player
                // Contrast / OLED black: a colour-matrix layer paint on the TextureView (see view_player_texture.xml) — applied by the
                // compositor, so it changes instantly, also while paused, and never touches the decoder. null when neutral.
                (pv.videoSurfaceView as? TextureView)?.setLayerPaint(colorPaint)
                pv.resizeMode = when (aspect) {
                    AspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    AspectMode.STRETCH, AspectMode.R16_9, AspectMode.R4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            onRelease = { it.player = null },
            modifier = (if (ratio != null) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize())
                .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
        )
    }
}

@Composable
private fun Pill(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = modifier.clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 18.dp, vertical = 10.dp))
}

/** "18:25 [+01:12]" — target time plus the delta from where the swipe began. */
@Composable
private fun SeekHud(target: Long, delta: Long, modifier: Modifier) {
    val sign = if (delta < 0) "-" else "+"
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 22.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(formatDuration(target).removePrefix("00:"), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
        Text("[$sign${formatDuration(abs(delta)).removePrefix("00:")}]", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun SkipHud(side: Int, total: Int, modifier: Modifier) {
    Column(modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.16f)).padding(horizontal = 20.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(if (side < 0) Icons.Rounded.FastRewind else Icons.Rounded.FastForward, null, tint = Color.White, modifier = Modifier.size(30.dp))
        Text("${if (side < 0) "-" else "+"}${total}s", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** Centered level indicator for brightness (0–100 %) and volume (0–150 %): icon · bar · percentage. */
@Composable
private fun LevelHud(icon: ImageVector, fraction: Float, label: String, modifier: Modifier, barColor: Color? = null) {
    Row(
        modifier.clip(RoundedCornerShape(28.dp)).background(Color.Black.copy(alpha = 0.64f)).padding(horizontal = 22.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(26.dp))
        Box(Modifier.width(170.dp).height(8.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.22f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(barColor ?: LocalDhvon.current.accent))
        }
        Text(label, color = Color.White, style = MaterialTheme.typography.titleSmall, modifier = Modifier.widthIn(min = 46.dp))
    }
}

/** Small "VLC" tag in the top bar while the software engine is playing (the DSP chain doesn't apply to it). */
@Composable
private fun EngineBadge() {
    val p = LocalDhvon.current
    Text(
        "VLC", color = Color.White, style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(end = 4.dp).clip(RoundedCornerShape(6.dp)).background(p.accent.copy(alpha = 0.85f)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

private fun AspectMode.toVlcScale(): MediaPlayer.ScaleType = when (this) {
    AspectMode.FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
    AspectMode.FILL -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
    AspectMode.STRETCH -> MediaPlayer.ScaleType.SURFACE_FILL
    AspectMode.R16_9 -> MediaPlayer.ScaleType.SURFACE_16_9
    AspectMode.R4_3 -> MediaPlayer.ScaleType.SURFACE_4_3
    AspectMode.ORIGINAL -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
}

/** The TextureView LibVLC draws into (inside its VLCVideoLayout) — the only TextureView on screen while the fallback is active. */
private fun View.findVlcTextureView(): TextureView? {
    if (this is VLCVideoLayout) return firstTextureView()
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).findVlcTextureView()?.let { return it }
    return null
}

private fun View.firstTextureView(): TextureView? {
    if (this is TextureView) return this
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).firstTextureView()?.let { return it }
    return null
}

/** "12:34" or "1:02:03" — the label of a resume point. */
internal fun formatCheckpoint(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/** Up to three one-tap resume points: a clock icon and the time to jump back to. */
@Composable
private fun CheckpointChips(points: List<VideoCheckpointEntity>, onPick: (VideoCheckpointEntity) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        points.take(3).forEach { c ->
            Row(
                Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.18f)).clickable { onPick(c) }.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(Icons.Rounded.History, "Resume point", tint = Color.White, modifier = Modifier.size(14.dp))
                Text(formatCheckpoint(c.positionMs), color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}