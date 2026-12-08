// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rhshourav.dhvon.BuildConfig
import com.rhshourav.dhvon.domain.MediaFile
import com.rhshourav.dhvon.player.PlaybackUiState
import com.rhshourav.dhvon.ui.components.DhvonWordmark
import com.rhshourav.dhvon.ui.components.MediaThumb
import com.rhshourav.dhvon.ui.components.SilverIcon
import com.rhshourav.dhvon.ui.components.dhvonGlassBorderColor
import com.rhshourav.dhvon.ui.components.dhvonPointerHover
import com.rhshourav.dhvon.ui.theme.DhvonColors
import com.rhshourav.dhvon.ui.theme.LocalDhvon

private class SideItem(val route: String, val label: String, val icon: ImageVector)

private val HomeItem = SideItem(Routes.HOME, "Home", Icons.Rounded.Home)
private val FoldersItem = SideItem(Routes.LIBRARY, "Folders", Icons.Rounded.Folder)
private val PlaylistsItem = SideItem(Routes.PLAYLISTS, "Playlists", Icons.AutoMirrored.Rounded.PlaylistPlay)
private val MoreItem = SideItem(Routes.MORE, "More", Icons.Rounded.MoreHoriz)
private val EqualizerItem = SideItem(Routes.EQUALIZER, "Equalizer", Icons.Rounded.Equalizer)
private val SettingsItem = SideItem(Routes.SETTINGS, "Settings", Icons.Rounded.Settings)

private val RailItems = listOf(HomeItem, FoldersItem, PlaylistsItem, MoreItem)
private val SidebarItems = listOf(HomeItem, FoldersItem, PlaylistsItem, EqualizerItem, SettingsItem, MoreItem)

/** Which sidebar entry a destination belongs to — a folder or playlist opened full-pane still lights up Folders / Playlists. */
private fun isSelected(item: SideItem, current: String?): Boolean = when (item.route) {
    Routes.LIBRARY -> current == Routes.LIBRARY || current == Routes.FOLDER
    Routes.PLAYLISTS -> current == Routes.PLAYLISTS || current == Routes.PLAYLIST
    Routes.SETTINGS -> current == Routes.SETTINGS || current == Routes.ABOUT
    else -> current == item.route
}

// ------------------------------------------------------------------------------------------------ MEDIUM: 76 dp rail

/**
 * Tablet rail: the spinning emblem on top (opens Now Playing, or resumes the last thing played), the four tabs in the middle,
 * Equalizer and Settings shortcuts at the bottom. A hairline closes it on the right.
 */
@Composable
internal fun DhvonNavRail(
    route: String?,
    playing: Boolean,
    onNavigate: (String) -> Unit,
    onEmblemClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalDhvon.current
    Row(modifier.fillMaxHeight()) {
        NavigationRail(
            modifier = Modifier.width(76.dp).fillMaxHeight(),
            containerColor = p.card.copy(alpha = 0.55f),
            header = {
                Spacer(Modifier.height(8.dp))
                DhvonSpinningEmblem(playing, onEmblemClick, size = 46.dp)
                Spacer(Modifier.height(6.dp))
            },
        ) {
            RailItems.forEach { item ->
                NavigationRailItem(
                    selected = isSelected(item, route), onClick = { onNavigate(item.route) },
                    icon = { Icon(item.icon, item.label) }, label = { Text(item.label) },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = Color.White, selectedTextColor = p.textPrimary, indicatorColor = p.accent,
                        unselectedIconColor = p.textSecondary, unselectedTextColor = p.textSecondary,
                    ),
                )
            }
            Spacer(Modifier.weight(1f))
            listOf(EqualizerItem, SettingsItem).forEach { item ->
                IconButton({ onNavigate(item.route) }) {
                    Icon(item.icon, item.label, tint = if (isSelected(item, route)) p.accent else p.textSecondary)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(dhvonGlassBorderColor()))
    }
}

// ------------------------------------------------------------------------------------------------ EXPANDED: 240 dp sidebar

/**
 * PC / DeX / ChromeOS sidebar: wordmark and version, a full-width search pill, the navigation pills, and a docked mini-player.
 * "More" is kept as the last pill because the sleep timer lives only on that screen.
 */
@Composable
internal fun DhvonSidebar(
    route: String?,
    playback: PlaybackUiState,
    onNavigate: (String) -> Unit,
    onSearch: () -> Unit,
    onOpenPlayer: () -> Unit,
    onPlayLast: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalDhvon.current
    Row(modifier.fillMaxHeight()) {
        Column(
            Modifier.width(240.dp).fillMaxHeight().background(p.card.copy(alpha = 0.55f))
                .statusBarsPadding().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 16.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                DhvonWordmark(Modifier.weight(1f, fill = false), logoHeight = 24.dp, fontSize = 18)
                Spacer(Modifier.weight(1f))
                Text(
                    "v${BuildConfig.VERSION_NAME}", color = p.textSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    modifier = Modifier.clip(CircleShape).background(p.elevated).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            SearchPill(onSearch)
            Spacer(Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SidebarItems.forEach { item -> SidebarPill(item, isSelected(item, route)) { onNavigate(item.route) } }
            }
            Spacer(Modifier.weight(1f))
            MiniPlayerCard(playback, onOpenPlayer, onPlayLast, onPrevious, onNext, onTogglePlay)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(dhvonGlassBorderColor()))
    }
}

@Composable
private fun SearchPill(onClick: () -> Unit) {
    val p = LocalDhvon.current
    val shape = RoundedCornerShape(21.dp)
    Row(
        Modifier.fillMaxWidth().height(42.dp).clip(shape).background(p.elevated)
            .dhvonPointerHover(shape, hoverBorderColor = p.accent.copy(alpha = 0.7f)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SilverIcon(Icons.Rounded.Search, null, Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text("Search…", color = p.textSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

@Composable
private fun SidebarPill(item: SideItem, selected: Boolean, onClick: () -> Unit) {
    val p = LocalDhvon.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (selected) p.accent else Color.Transparent)
            .dhvonPointerHover(shape, hoverBorderColor = if (selected) Color.White.copy(alpha = 0.35f) else p.accent.copy(alpha = 0.6f))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) Icon(item.icon, null, tint = Color.White, modifier = Modifier.size(22.dp)) else SilverIcon(item.icon, null, Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(item.label, color = if (selected) Color.White else p.textPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}

/**
 * The card docked at the bottom of the sidebar. A video opens the video player (via the same "resume" path as the round button);
 * music opens Now Playing. Nothing loaded yet → a quiet prompt that resumes the last session.
 */
@Composable
private fun MiniPlayerCard(
    st: PlaybackUiState,
    onOpenPlayer: () -> Unit,
    onPlayLast: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
) {
    val p = LocalDhvon.current
    val shape = RoundedCornerShape(16.dp)
    val glass = dhvonGlassBorderColor()
    if (!st.hasMedia) {
        Column(
            Modifier.fillMaxWidth().clip(shape).background(p.card).dhvonPointerHover(shape, p.accent.copy(alpha = 0.6f), glass)
                .clickable(onClick = onPlayLast).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Nothing playing", color = p.textPrimary, style = MaterialTheme.typography.titleSmall)
            Text("Tap to resume your last session", color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    val art = remember(st.uri, st.isVideo) { MediaFile(0, st.uri, st.title, st.title, st.durationMs, 0, 0, "", st.isVideo) }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(p.card).dhvonPointerHover(shape, p.accent.copy(alpha = 0.6f), glass)
            .clickable(onClick = onOpenPlayer).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MediaThumb(art, Modifier.size(44.dp), RoundedCornerShape(10.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(st.title, color = p.textPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    st.subtitle.ifBlank { if (st.isVideo) "Video" else "Unknown artist" },
                    color = p.textSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onPrevious) { SilverIcon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(26.dp)) }
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(DhvonColors.TextPrimary).clickable(onClick = onTogglePlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (st.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (st.isPlaying) "Pause" else "Play",
                    tint = DhvonColors.BackgroundPrimary, modifier = Modifier.size(22.dp),
                )
            }
            IconButton(onNext) { SilverIcon(Icons.Rounded.SkipNext, "Next", Modifier.size(26.dp)) }
        }
    }
}
