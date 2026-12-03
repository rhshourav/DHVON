// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.rhshourav.dhvon.data.local.PlaylistEntity
import com.rhshourav.dhvon.data.local.PlaylistItemEntity
import com.rhshourav.dhvon.data.local.PlaylistSummary
import com.rhshourav.dhvon.data.media.MediaRepository
import com.rhshourav.dhvon.data.settings.SettingsRepository
import com.rhshourav.dhvon.data.user.UserDataRepository
import com.rhshourav.dhvon.data.user.toMediaFile
import com.rhshourav.dhvon.domain.MediaFile
import com.rhshourav.dhvon.domain.formatDuration
import com.rhshourav.dhvon.player.PlaybackController
import com.rhshourav.dhvon.player.PlayerSurface
import com.rhshourav.dhvon.ui.components.*
import com.rhshourav.dhvon.ui.nav.Routes
import com.rhshourav.dhvon.ui.theme.LocalDhvon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import javax.inject.Inject

/** The smart "Short Mix" playlist: stored nowhere, rebuilt from the library whenever the library or the settings change. */
data class ShortMix(val maxMinutes: Int, val files: List<MediaFile>)

@HiltViewModel
class PlaylistsViewModel @Inject constructor(
    private val user: UserDataRepository,
    media: MediaRepository,
    settingsRepo: SettingsRepository,
    val playback: PlaybackController,
) : ViewModel() {
    /** Null while the Auto Short Playlist is switched off in Settings. Blocked folders are already missing from the library. */
    val shortMix: StateFlow<ShortMix?> = combine(media.library, settingsRepo.settings) { lib, s ->
        if (!s.autoShortPlaylistEnabled) null
        else ShortMix(s.autoShortPlaylistMaxMinutes, MediaRepository.shortMix(lib.all, s.autoShortPlaylistMaxMinutes, s.autoShortPlaylistFilter))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val playlists: StateFlow<List<PlaylistSummary>> = user.playlists.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val favoriteCount: StateFlow<Int> = user.favorites.map { it.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    fun create(name: String) = viewModelScope.launch { user.createPlaylist(name) }
    fun rename(id: Long, name: String) = viewModelScope.launch { user.renamePlaylist(id, name) }
    fun delete(id: Long) = viewModelScope.launch { user.deletePlaylist(id) }
}

@Composable
fun PlaylistsScreen(onOpenPlaylist: (Long) -> Unit, onOpenFolder: (String) -> Unit, onOpenNowPlaying: () -> Unit = {}, vm: PlaylistsViewModel = hiltViewModel()) {
    val p = LocalDhvon.current
    val lists by vm.playlists.collectAsStateWithLifecycle()
    val favs by vm.favoriteCount.collectAsStateWithLifecycle()
    val shortMix by vm.shortMix.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<PlaylistSummary?>(null) }
    var deleting by remember { mutableStateOf<PlaylistSummary?>(null) }

    Box(Modifier.fillMaxSize().background(p.background)) {
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Text("Playlists", color = p.textPrimary, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.statusBarsPadding().padding(start = 20.dp, top = 16.dp, bottom = 12.dp))
            }
            shortMix?.let { mix ->
                // playMixed starts the video screen itself when the first item is a video; otherwise Now Playing opens here.
                fun play(shuffle: Boolean) {
                    vm.playback.playMixed(mix.files, 0, shuffle)
                    if (vm.playback.surface.value == PlayerSurface.MUSIC) onOpenNowPlaying()
                }
                item { ShortMixRow(mix, onOpen = { onOpenFolder(Routes.SHORT_MIX) }, onPlay = { play(false) }, onShuffle = { play(true) }) }
            }
            item {
                PlaylistRow(Icons.Rounded.Favorite, "Favorites", "$favs items", Modifier.clickable { onOpenFolder(Routes.FAVORITES) }, null)
            }
            if (lists.isEmpty()) item { EmptyState(Icons.AutoMirrored.Rounded.PlaylistPlay, "No playlists yet", "Create a playlist, then add songs or videos from any folder.") }
            items(lists, key = { it.id }) { pl ->
                var menu by remember { mutableStateOf(false) }
                PlaylistRow(Icons.AutoMirrored.Rounded.PlaylistPlay, pl.name, "${pl.itemCount} items", Modifier.clickable { onOpenPlaylist(pl.id) }) {
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, null, tint = p.textSecondary) }
                        DropdownMenu(menu, { menu = false }, containerColor = p.elevated) {
                            DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = pl }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                            DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = pl }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                        }
                    }
                }
            }
        }
        FloatingActionButton(
            onClick = { creating = true }, containerColor = p.accent, contentColor = Color.White,
            modifier = Modifier.align(Alignment.BottomStart).padding(20.dp),   // bottom-end belongs to the round DHVON button
        ) { Icon(Icons.Rounded.Add, "New playlist") }
    }
    if (creating) TextInputDialog("New playlist", "", "Name", "Create", { vm.create(it); creating = false }, { creating = false })
    renaming?.let { pl -> TextInputDialog("Rename playlist", pl.name, "Name", "Save", { vm.rename(pl.id, it); renaming = null }, { renaming = null }) }
    deleting?.let { pl -> ConfirmDialog("Delete “${pl.name}”?", "The files themselves are not deleted.", "Delete", { vm.delete(pl.id); deleting = null }, { deleting = null }) }
}

/** The pinned smart playlist: tap to browse its tracks, or Play / Shuffle straight away. Nothing is written to the playlists table. */
@Composable
private fun ShortMixRow(mix: ShortMix, onOpen: () -> Unit, onPlay: () -> Unit, onShuffle: () -> Unit) {
    val p = LocalDhvon.current
    val hasItems = mix.files.isNotEmpty()
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(p.accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = p.accent, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Short Mix (< ${mix.maxMinutes} min)", color = p.textPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                Text(
                    "AUTO", color = Color.White, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp, maxLines = 1, softWrap = false,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(p.accent).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Text("${mix.files.size} item${if (mix.files.size == 1) "" else "s"}", color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onShuffle, enabled = hasItems) { Icon(Icons.Rounded.Shuffle, "Shuffle", tint = if (hasItems) p.textPrimary else p.textSecondary.copy(alpha = 0.4f)) }
        IconButton(onPlay, enabled = hasItems) { Icon(Icons.Rounded.PlayArrow, "Play", tint = if (hasItems) p.accent else p.textSecondary.copy(alpha = 0.4f)) }
    }
}

@Composable
private fun PlaylistRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, modifier: Modifier, trailing: (@Composable () -> Unit)?) {
    val p = LocalDhvon.current
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(p.card), contentAlignment = Alignment.Center) { SilverIcon(icon, null, Modifier.size(26.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = p.textPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        trailing?.invoke()
    }
}

// ---------------------------------------------------------------------------------------------------- detail

@HiltViewModel
class PlaylistDetailViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val user: UserDataRepository,
    val playback: PlaybackController,
) : ViewModel() {
    val id: Long = savedState.get<Long>("id") ?: 0L
    val playlist: StateFlow<PlaylistEntity?> = user.playlist(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val items: StateFlow<List<PlaylistItemEntity>> = user.playlistItems(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun persistOrder(list: List<PlaylistItemEntity>) = viewModelScope.launch { user.reorder(list) }
    fun remove(item: PlaylistItemEntity) = viewModelScope.launch { user.removePlaylistItem(item.id) }
    fun play(list: List<PlaylistItemEntity>, index: Int, shuffle: Boolean = false) = playback.playMixed(list.map { it.toMediaFile() }, index, shuffle)
    /** Temporary queue from a multi-selection, in the order given. Never written back to the playlist. */
    fun playOrdered(items: List<PlaylistItemEntity>) = playback.playOrdered(items.map { it.toMediaFile() })
}

@Composable
fun PlaylistDetailScreen(onBack: () -> Unit, onOpenNowPlaying: () -> Unit, vm: PlaylistDetailViewModel = hiltViewModel()) {
    val p = LocalDhvon.current
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val stored by vm.items.collectAsStateWithLifecycle()
    // Local copy so the list reorders instantly while dragging; persisted to Room on drop.
    val local = remember { mutableStateListOf<PlaylistItemEntity>() }
    LaunchedEffect(stored) { local.clear(); local.addAll(stored) }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to -> local.add(to.index, local.removeAt(from.index)) }

    // Ordered multi-select (long-press to start): item ids in tap order. Ids rather than URIs, so a track that sits in the
    // playlist twice can be picked - and queued - twice.
    var selection by remember { mutableStateOf<List<Long>>(emptyList()) }
    val orderOf = remember(selection) { selection.withIndex().associate { (i, id) -> id to i + 1 } }
    val selectedItems = selection.mapNotNull { id -> local.firstOrNull { it.id == id } }
    val selecting = selectedItems.isNotEmpty()
    fun toggle(item: PlaylistItemEntity) { selection = if (item.id in selection) selection - item.id else selection + item.id }
    BackHandler(enabled = selecting) { selection = emptyList() }

    fun play(index: Int, shuffle: Boolean = false) {
        vm.play(local.toList(), index, shuffle)
        if (!shuffle && local.getOrNull(index)?.isVideo == false) onOpenNowPlaying()
        if (shuffle) onOpenNowPlaying()
    }
    // "Play in order": the selection becomes a temporary queue in exact tap order (audio, video or mixed); the playlist itself is untouched.
    fun playSelectedInOrder() {
        val first = selectedItems.firstOrNull() ?: return
        vm.playOrdered(selectedItems)
        selection = emptyList()
        if (!first.isVideo) onOpenNowPlaying()
    }

    Column(Modifier.fillMaxSize().background(p.background)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                IconButton({ selection = emptyList() }) { Icon(Icons.Rounded.Close, "Clear selection", tint = p.textPrimary) }
                Text("${selectedItems.size} selected", color = p.textPrimary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton({ selection = local.map { it.id } }) { Icon(Icons.Rounded.SelectAll, "Select all", tint = p.textPrimary) }
            } else {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = p.textPrimary) }
                Text(playlist?.name.orEmpty(), color = p.textPrimary, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        if (local.isNotEmpty() && !selecting) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ play(0) }, colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = Color.White)) {
                    Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Play all")
                }
                OutlinedButton({ play(0, shuffle = true) }) { Icon(Icons.Rounded.Shuffle, null, tint = p.textPrimary); Spacer(Modifier.width(6.dp)); Text("Shuffle", color = p.textPrimary) }
            }
        }
        if (local.isEmpty()) EmptyState(Icons.AutoMirrored.Rounded.PlaylistPlay, "This playlist is empty", "Long-press files in any folder, then choose “Add to playlist”.")
        LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(local, key = { it.id }) { item ->
                ReorderableItem(reorder, key = item.id) { dragging ->
                    val picked = item.id in orderOf
                    Row(
                        Modifier.fillMaxWidth().shadow(if (dragging) 8.dp else 0.dp)
                            .background(if (dragging) p.elevated else if (picked) p.accent.copy(alpha = 0.16f) else p.background)
                            .combinedClickable(onClick = { if (selecting) toggle(item) else play(local.indexOf(item)) }, onLongClick = { toggle(item) })
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton({}, modifier = Modifier.draggableHandle(onDragStopped = { vm.persistOrder(local.toList()) })) {
                            Icon(Icons.Rounded.DragHandle, "Reorder", tint = p.textSecondary)
                        }
                        Box {
                            MediaThumb(item.toMediaFile(), Modifier.size(width = if (item.isVideo) 84.dp else 52.dp, height = 52.dp), RoundedCornerShape(10.dp))
                            if (selecting) SelectionMark(picked, Modifier.align(Alignment.TopStart).padding(4.dp), orderOf[item.id])
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.title, color = p.textPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(if (item.isVideo) "Video" else item.artist.ifBlank { "Audio" }, formatDuration(item.durationMs)).joinToString(" • "), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton({ vm.remove(item) }) { Icon(Icons.Rounded.Close, "Remove", tint = p.textSecondary) }
                    }
                }
            }
        }
        // ---- ordered multi-select: bottom action bar
        if (selectedItems.isNotEmpty()) PlayQueueBar(selectedItems.size, { playSelectedInOrder() })
    }
}
