// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rhshourav.dhvon.ui.theme.LocalDhvon

/**
 * Loud Mode switch for the bottom of the audio player. Drawn ONLY while sound goes to the phone's own speaker
 * ([isSpeakerMode]); with headphones, TWS earbuds, a Bluetooth speaker or a USB DAC connected it is gone entirely.
 * While Loud Mode is on, a small pill above the button states the trade-off.
 */
@Composable
fun LoudModeBottomControl(
    isSpeakerMode: Boolean,
    isLoudModeEnabled: Boolean,
    onToggleLoudMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!isSpeakerMode) return
    val p = LocalDhvon.current

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnimatedVisibility(
            visible = isLoudModeEnabled,
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f),
        ) {
            Surface(shape = CircleShape, color = p.elevated.copy(alpha = 0.92f), border = BorderStroke(1.dp, p.accent.copy(alpha = 0.45f))) {
                Text(
                    "Loud Mode • Boosted volume at the expense of clarity",
                    style = MaterialTheme.typography.labelSmall, color = p.textPrimary, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }

        Surface(
            onClick = { onToggleLoudMode(!isLoudModeEnabled) },
            shape = CircleShape,
            color = if (isLoudModeEnabled) p.accent else p.elevated.copy(alpha = 0.75f),
            contentColor = if (isLoudModeEnabled) Color.White else p.textPrimary,
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, "Loud Mode", Modifier.size(18.dp))
                Text(if (isLoudModeEnabled) "Loud: ON" else "Loud", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Compact single-row Loud Mode toggle for the video player's bottom bar (sits beside the Lock icon).
 * Shown ONLY in built-in speaker mode ([isSpeakerMode]); completely hidden when headphones or external audio are connected.
 */
@Composable
fun LoudModeCornerButton(
    isSpeakerMode: Boolean,
    isLoudModeEnabled: Boolean,
    onToggleLoudMode: (Boolean) -> Unit,
    showLabel: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (!isSpeakerMode) return
    val p = LocalDhvon.current
    val bgColor = if (isLoudModeEnabled) p.accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.12f)
    val contentTint = if (isLoudModeEnabled) p.accent else Color.White.copy(alpha = 0.92f)

    if (showLabel) {
        Row(
            modifier = modifier
                .clip(CircleShape)
                .background(bgColor)
                .clickable { onToggleLoudMode(!isLoudModeEnabled) }
                .padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = "Loud Mode",
                tint = contentTint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Loud",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = contentTint,
            )
        }
    } else {
        Box(
            modifier = modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(bgColor)
                .clickable { onToggleLoudMode(!isLoudModeEnabled) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = "Loud Mode",
                tint = contentTint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Floating translucent pill shown above the video seek bar while Loud Mode is active on the phone speaker.
 */
@Composable
fun LoudModeClarityPill(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            shape = CircleShape,
            color = Color.Black.copy(alpha = 0.52f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
        ) {
            Text(
                text = "Loud Mode · Boosted volume at the expense of clarity",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.88f),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}