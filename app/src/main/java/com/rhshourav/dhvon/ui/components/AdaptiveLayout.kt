// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.components

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.rhshourav.dhvon.domain.formatDuration
import com.rhshourav.dhvon.ui.theme.LocalDhvon
import kotlin.math.abs
import kotlin.math.roundToInt

// ------------------------------------------------------------------------------------------------ breakpoints

/**
 * Window-size classes, measured from the real window width (so freeform DeX / ChromeOS windows and split-screen react as they resize).
 *  - [COMPACT]  < 600 dp   phones — the original single-pane UI, untouched
 *  - [MEDIUM]   600–839 dp tablets — navigation rail + master-detail
 *  - [EXPANDED] ≥ 840 dp   PC mode / DeX / ChromeOS — persistent sidebar + master-detail
 */
enum class DhvonWindowWidth {
    COMPACT, MEDIUM, EXPANDED;

    companion object {
        fun fromWidth(width: Dp): DhvonWindowWidth = when {
            width >= 840.dp -> EXPANDED
            width >= 600.dp -> MEDIUM
            else -> COMPACT
        }
    }
}

/** Provided once by the nav shell (see DhvonNav.kt). Anything below it can branch on it without being handed a parameter. */
val LocalDhvonWindowWidth = staticCompositionLocalOf { DhvonWindowWidth.COMPACT }

val DhvonWindowWidth.isWide: Boolean get() = this != DhvonWindowWidth.COMPACT

// ------------------------------------------------------------------------------------------------ chrome helpers

/** Hairline used between panes and around cards: faint white on dark themes, faint black on light. */
@Composable
fun dhvonGlassBorderColor(): Color {
    val p = LocalDhvon.current
    return if (p.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.08f)
}

/**
 * Two panes side by side with a hairline between them. When [masterWidth] is left unspecified the master takes 38 % of the width,
 * kept between 250 dp and 310 dp (360 dp on EXPANDED), so a 600 dp tablet still leaves a usable detail pane.
 */
@Composable
fun DhvonMasterDetailPane(
    modifier: Modifier = Modifier,
    masterWidth: Dp = Dp.Unspecified,
    master: @Composable BoxScope.() -> Unit,
    detail: @Composable BoxScope.() -> Unit,
) {
    val expanded = LocalDhvonWindowWidth.current == DhvonWindowWidth.EXPANDED
    val border = dhvonGlassBorderColor()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val cap = if (expanded) 360.dp else 310.dp
        val resolved = if (masterWidth.isSpecified) masterWidth else (maxWidth * 0.38f).coerceIn(250.dp, cap)
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(resolved).fillMaxHeight(), content = master)
            Box(Modifier.width(1.dp).fillMaxHeight().background(border))
            Box(Modifier.weight(1f).fillMaxHeight(), content = detail)
        }
    }
}

/**
 * Mouse / trackpad hover highlight (DeX, ChromeOS, Android desktop). Draws [idleBorderColor] normally — pass the accent there to mark a
 * selected row — and [hoverBorderColor] while the pointer is over it. Touch input never triggers it, and it consumes nothing.
 */
@Composable
fun Modifier.dhvonPointerHover(
    shape: Shape,
    hoverBorderColor: Color,
    idleBorderColor: Color = Color.Transparent,
    borderWidth: Dp = 1.dp,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    return this.hoverable(source).border(borderWidth, if (hovered) hoverBorderColor else idleBorderColor, shape)
}

/** The accent-tinted "Continue where you left off" bar, styled exactly like the one in the folder browser. */
@Composable
fun DhvonContinueBar(title: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalDhvon.current
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.accent.copy(alpha = 0.16f))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.PlayArrow, null, tint = p.accent)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Continue where you left off", color = p.textSecondary, style = MaterialTheme.typography.labelMedium)
            Text(title, color = p.textPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ------------------------------------------------------------------------------------------------ keyboard

/** What each desktop shortcut does. Anything left at its default is simply not handled (the key falls through). */
class DhvonKeyActions(
    val togglePlayPause: () -> Unit,
    val seekByMs: (Long) -> Unit,
    /** ±5 per arrow-up / arrow-down. */
    val volumeStepPercent: (Int) -> Unit = {},
    val toggleMute: () -> Unit = {},
    /** F — fullscreen, or "hide the HUD" on screens that have no fullscreen. */
    val toggleFullscreen: () -> Unit = {},
    /** Esc — return true when something was closed / left, false to let the key through. */
    val escape: () -> Boolean = { false },
)

/**
 * Space / K play-pause · ← → seek ∓10 s · ↑ ↓ volume ±5 % · M mute · F fullscreen · Esc close or leave.
 * Ctrl / Alt / Meta combinations are never touched, and held keys only repeat for the seek and volume arrows.
 * Call `requester.requestFocus()` once (e.g. in a LaunchedEffect) so the keys work without a click first.
 */
fun Modifier.dhvonKeyboardShortcuts(requester: FocusRequester, actions: DhvonKeyActions, seekStepMs: Long = 10_000L): Modifier =
    this.focusRequester(requester).focusable().onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        if (e.isCtrlPressed || e.isAltPressed || e.isMetaPressed) return@onPreviewKeyEvent false
        val repeat = e.nativeKeyEvent.repeatCount > 0
        when (e.key) {
            Key.DirectionLeft -> { actions.seekByMs(-seekStepMs); true }
            Key.DirectionRight -> { actions.seekByMs(seekStepMs); true }
            Key.DirectionUp -> { actions.volumeStepPercent(5); true }
            Key.DirectionDown -> { actions.volumeStepPercent(-5); true }
            Key.Spacebar, Key.K -> { if (!repeat) actions.togglePlayPause(); true }
            Key.M -> { if (!repeat) actions.toggleMute(); true }
            Key.F -> { if (!repeat) actions.toggleFullscreen(); true }
            Key.Escape -> if (repeat) true else actions.escape()
            else -> false
        }
    }

/** Raises or lowers the media stream by [deltaPercent] of its range (always at least one step), with the system volume panel. */
fun Context.adjustMusicVolumePercent(deltaPercent: Int) {
    runCatching {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val step = (max * abs(deltaPercent) / 100f).roundToInt().coerceAtLeast(1)
        val target = (am.getStreamVolume(AudioManager.STREAM_MUSIC) + if (deltaPercent >= 0) step else -step).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
    }
}

fun Context.toggleMusicMute() {
    runCatching {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
    }
}

// ------------------------------------------------------------------------------------------------ side-docked drawer + seek hover (video player building blocks)

/**
 * Right-hand drawer that sits NEXT to the content in a Row instead of covering it: put the video in `Modifier.weight(1f)` and this beside it,
 * and the picture resizes smoothly when the drawer opens. 340 dp, card surface, glass hairline on its left edge.
 */
@Composable
fun DhvonDockedDrawer(
    visible: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = 340.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val p = LocalDhvon.current
    val border = dhvonGlassBorderColor()
    AnimatedVisibility(
        visible = visible, modifier = modifier,
        enter = expandHorizontally(expandFrom = Alignment.End),
        exit = shrinkHorizontally(shrinkTowards = Alignment.End),
    ) {
        Box(
            Modifier.width(width).fillMaxHeight().background(p.card)
                .drawBehind { drawLine(border, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 1.dp.toPx()) },
            content = content,
        )
    }
}

/**
 * Reports where the pointer is along this element as 0..1 (null once it leaves, or a touch ends). Mouse hover and touch scrubbing both
 * report, nothing is consumed — so it can sit on top of a seek bar that handles its own gestures.
 */
fun Modifier.dhvonHoverFraction(onFraction: (Float?) -> Unit): Modifier = this.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull() ?: continue
            when (event.type) {
                PointerEventType.Enter, PointerEventType.Move ->
                    if (size.width > 0) onFraction((change.position.x / size.width).coerceIn(0f, 1f))
                PointerEventType.Exit -> onFraction(null)
                PointerEventType.Release -> if (change.type == PointerType.Touch) onFraction(null)
            }
        }
    }
}

/** Floating dark pill with the time under the pointer (e.g. 00:54), centred on [fraction] and clamped inside its own width. */
@Composable
fun DhvonSeekHoverPill(fraction: Float?, durationMs: Long, modifier: Modifier = Modifier) {
    if (fraction == null || durationMs <= 0L) return
    var pillWidth by remember { mutableIntStateOf(0) }
    BoxWithConstraints(modifier.fillMaxWidth().height(30.dp)) {
        val trackPx = constraints.maxWidth
        Text(
            formatDuration((durationMs * fraction).toLong()),
            color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
            modifier = Modifier
                .offset { IntOffset((trackPx * fraction - pillWidth / 2f).roundToInt().coerceIn(0, (trackPx - pillWidth).coerceAtLeast(0)), 0) }
                .onSizeChanged { pillWidth = it.width }
                .clip(CircleShape).background(Color.Black.copy(alpha = 0.72f)).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
