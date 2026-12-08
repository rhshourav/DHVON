// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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

private const val KEY_SHORT_MIX = "shortmix"
private const val KEY_FAVORITES = "favorites"
private fun listKey(id: Long) = "p:$id"

@Composable
fun PlaylistsScreen(onOpenPlaylist: (Long) -> Unit, onOpenFolder: (String) -> Unit, onOpenNowPlaying: () -> Unit = {}, vm: PlaylistsViewModel = hiltViewModel()) {
    val lists by vm.playlists.collectAsStateWithLifecycle()
    val favs by vm.favoriteCount.collectAsStateWithLifecycle()
    val shortMix by vm.shortMix.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<PlaylistSummary?>(null) }
    var deleting by remember { mutableStateOf<PlaylistSummary?>(null) }
    val wide = LocalDhvonWindowWidth.current != DhvonWindowWidth.COMPACT

    // playMixed starts the video screen itself when the first item is a video; otherwise Now Playing opens here.
    val playShortMix: (ShortMix, Boolean) -> Unit = { mix, shuffle ->
        vm.playback.playMixed(mix.files, 0, shuffle)
        if (vm.playback.surface.value == PlayerSurface.MUSIC) onOpenNowPlaying()
    }

    if (!wide) {
        // Phone: the original single-pane screen — every row opens its own full-screen route.
        PlaylistsPane(
            shortMix, favs, lists, wide = false, selectedKey = null,
            onOpenShortMix = { onOpenFolder(Routes.SHORT_MIX) }, onPlayShortMix = playShortMix, onOpenFavorites = { onOpenFolder(Routes.FAVORITES) },
            onOpenList = onOpenPlaylist, onCreate = { creating = true }, onRename = { renaming = it }, onDelete = { deleting = it },
        )
    } else {
        // Tablet / desktop: the same list on the left; Short Mix, Favorites or the picked playlist fills the right-hand pane.
        var picked by rememberSaveable { mutableStateOf<String?>(null) }
        val valid = when {
            picked == KEY_SHORT_MIX -> shortMix != null
            picked == KEY_FAVORITES -> true
            picked?.startsWith("p:") == true -> lists.any { listKey(it.id) == picked }
            else -> false
        }
        val active: String = (if (valid) picked else null) ?: if (shortMix != null) KEY_SHORT_MIX else KEY_FAVORITES
        val folderVm: FolderViewModel = hiltViewModel()
        val playlistVm: PlaylistDetailViewModel = hiltViewModel()
        DhvonMasterDetailPane(
            master = {
                PlaylistsPane(
                    shortMix, favs, lists, wide = true, selectedKey = active,
                    onOpenShortMix = { picked = KEY_SHORT_MIX }, onPlayShortMix = playShortMix, onOpenFavorites = { picked = KEY_FAVORITES },
                    onOpenList = { picked = listKey(it) }, onCreate = { creating = true }, onRename = { renaming = it }, onDelete = { deleting = it },
                )
            },
            detail = {
                when {
                    active == KEY_SHORT_MIX -> FolderDetailContent(Routes.SHORT_MIX, false, {}, onOpenNowPlaying, vm = folderVm)
                    active == KEY_FAVORITES -> FolderDetailContent(Routes.FAVORITES, false, {}, onOpenNowPlaying, vm = folderVm)
                    else -> PlaylistDetailContent(active.removePrefix("p:").toLongOrNull() ?: 0L, false, {}, onOpenNowPlaying, vm = playlistVm)
                }
            },
        )
    }

    if (creating) TextInputDialog("New playlist", "", "Name", "Create", { vm.create(it); creating = false }, { creating = false })
    renaming?.let { pl -> TextInputDialog("Rename playlist", pl.name, "Name", "Save", { vm.rename(pl.id, it); renaming = null }, { renaming = null }) }
    deleting?.let { pl -> ConfirmDialog("Delete “${pl.name}”?", "The files themselves are not deleted.", "Delete", { vm.delete(pl.id); deleting = null }, { deleting = null }) }
}

/**
 * The playlist list with its create button. [wide] = false is the original phone layout (button bottom-start, because bottom-end belongs to the
 * round DHVON button); [wide] = true is the master pane, with the button bottom-end and the [selectedKey] row highlighted.
 */
@Composable
private fun PlaylistsPane(
    shortMix: ShortMix?,
    favs: Int,
    lists: List<PlaylistSummary>,
    wide: Boolean,
    selectedKey: String?,
    onOpenShortMix: () -> Unit,
    onPlayShortMix: (ShortMix, Boolean) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenList: (Long) -> Unit,
    onCreate: () -> Unit,
    onRename: (PlaylistSummary) -> Unit,
    onDelete: (PlaylistSummary) -> Unit,
) {
    val p = LocalDhvon.current
    val rowPad = if (wide) 12.dp else 20.dp
    Box(Modifier.fillMaxSize().background(p.background)) {
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Text("Playlists", color = p.textPrimary, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.statusBarsPadding().padding(start = 20.dp, top = 16.dp, bottom = 12.dp))
            }
            shortMix?.let { mix ->
                item {
                    SelectableRow(selectedKey == KEY_SHORT_MIX, wide) {
                        ShortMixRow(mix, onOpen = onOpenShortMix, onPlay = { onPlayShortMix(mix, false) }, onShuffle = { onPlayShortMix(mix, true) }, horizontalPadding = rowPad)
                    }
                }
            }
            item {
                SelectableRow(selectedKey == KEY_FAVORITES, wide) {
                    PlaylistRow(Icons.Rounded.Favorite, "Favorites", "$favs items", Modifier.clickable { onOpenFavorites() }, rowPad, null)
                }
            }
            if (lists.isEmpty()) item { EmptyState(Icons.AutoMirrored.Rounded.PlaylistPlay, "No playlists yet", "Create a playlist, then add songs or videos from any folder.") }
            items(lists, key = { it.id }) { pl ->
                var menu by remember { mutableStateOf(false) }
                SelectableRow(selectedKey == listKey(pl.id), wide) {
                    PlaylistRow(Icons.AutoMirrored.Rounded.PlaylistPlay, pl.name, "${pl.itemCount} items", Modifier.clickable { onOpenList(pl.id) }, rowPad) {
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, null, tint = p.textSecondary) }
                            DropdownMenu(menu, { menu = false }, containerColor = p.elevated) {
                                DropdownMenuItem({ Text("Rename") }, { menu = false; onRename(pl) }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                                DropdownMenuItem({ Text("Delete") }, { menu = false; onDelete(pl) }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                            }
                        }
                    }
                }
            }
        }
        FloatingActionButton(
            onClick = onCreate, containerColor = p.accent, contentColor = Color.White,
            modifier = Modifier.align(if (wide) Alignment.BottomEnd else Alignment.BottomStart).padding(if (wide) 16.dp else 20.dp),
        ) { Icon(Icons.Rounded.Add, "New playlist") }
    }
}

/** Phone: just the content. Master pane: the picked row gets a card surface and an accent outline, and every row an outline on mouse-over. */
@Composable
private fun SelectableRow(selected: Boolean, wide: Boolean, content: @Composable () -> Unit) {
    if (!wide) { content(); return }
    val p = LocalDhvon.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.padding(horizontal = 8.dp).clip(shape).background(if (selected) p.card else Color.Transparent)
            .dhvonPointerHover(shape, hoverBorderColor = p.accent.copy(alpha = 0.55f), idleBorderColor = if (selected) p.accent else Color.Transparent),
    ) { content() }
}

/** The pinned smart playlist: tap to browse its tracks, or Play / Shuffle straight away. Nothing is written to the playlists table. */
@Composable
private fun ShortMixRow(mix: ShortMix, onOpen: () -> Unit, onPlay: () -> Unit, onShuffle: () -> Unit, horizontalPadding: Dp = 20.dp) {
    val p = LocalDhvon.current
    val hasItems = mix.files.isNotEmpty()
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = horizontalPadding, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
private fun PlaylistRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, modifier: Modifier, horizontalPadding: Dp = 20.dp, trailing: (@Composable () -> Unit)?) {
    val p = LocalDhvon.current
    Row(modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
    /** Opened from the "playlist/{id}" route the id is fixed; the tablet / desktop master-detail pane has no argument and calls [setId]. */
    private val _id = MutableStateFlow(savedState.get<Long>("id") ?: 0L)
    val idFlow: StateFlow<Long> = _id.asStateFlow()
    val id: Long get() = _id.value
    fun setId(newId: Long) { _id.value = newId }

    val playlist: StateFlow<PlaylistEntity?> = _id.flatMapLatest { user.playlist(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val items: StateFlow<List<PlaylistItemEntity>> = _id.flatMapLatest { user.playlistItems(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The most recently played file of this playlist (the recents list is newest-first) — drives "Continue where you left off". */
    val lastPlayedUri: StateFlow<String?> = combine(user.recent, items) { recent, its ->
        val uris = its.mapTo(HashSet()) { it.toMediaFile().uri }
        recent.firstOrNull { it.uri in uris }?.uri
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun persistOrder(list: List<PlaylistItemEntity>) = viewModelScope.launch { user.reorder(list) }
    fun remove(item: PlaylistItemEntity) = viewModelScope.launch { user.removePlaylistItem(item.id) }
    fun play(list: List<PlaylistItemEntity>, index: Int, shuffle: Boolean = false) = playback.playMixed(list.map { it.toMediaFile() }, index, shuffle)
    /** Temporary queue from a multi-selection, in the order given. Never written back to the playlist. */
    fun playOrdered(items: List<PlaylistItemEntity>) = playback.playOrdered(items.map { it.toMediaFile() })
}

/** The full-screen route ("playlist/{id}"): the phone's playlist screen, and the tablet / desktop view of a playlist opened from Home. */
@Composable
fun PlaylistDetailScreen(onBack: () -> Unit, onOpenNowPlaying: () -> Unit, vm: PlaylistDetailViewModel = hiltViewModel()) {
    PlaylistDetailContent(playlistId = vm.id, showBackButton = true, onBack = onBack, onOpenNowPlaying = onOpenNowPlaying, vm = vm)
}

/**
 * A playlist's content, usable full-screen ([showBackButton] = true) or as the right-hand pane of the Playlists master-detail layout (false).
 * On tablets and desktops it also shows "Continue where you left off" and an adaptive media grid (toggle to the reorderable list to drag or remove items).
 */
@Composable
fun PlaylistDetailContent(
    playlistId: Long,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    modifier: Modifier = Modifier,
    vm: PlaylistDetailViewModel = hiltViewModel(),
) {
    val p = LocalDhvon.current
    val wide = LocalDhvonWindowWidth.current != DhvonWindowWidth.COMPACT
    LaunchedEffect(playlistId) { vm.setId(playlistId) }
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val stored by vm.items.collectAsStateWithLifecycle()
    val lastUri by vm.lastPlayedUri.collectAsStateWithLifecycle()
    var gridView by rememberSaveable(playlistId) { mutableStateOf(true) }
    // Local copy so the list reorders instantly while dragging; persisted to Room on drop.
    val local = remember { mutableStateListOf<PlaylistItemEntity>() }
    LaunchedEffect(stored) { local.clear(); local.addAll(stored) }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to -> local.add(to.index, local.removeAt(from.index)) }

    // Ordered multi-select (long-press to start): item ids in tap order. Ids rather than URIs, so a track that sits in the
    // playlist twice can be picked - and queued - twice.
    var selection by remember(playlistId) { mutableStateOf<List<Long>>(emptyList()) }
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

    Column(modifier.fillMaxSize().background(p.background)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                IconButton({ selection = emptyList() }) { Icon(Icons.Rounded.Close, "Clear selection", tint = p.textPrimary) }
                Text("${selectedItems.size} selected", color = p.textPrimary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton({ selection = local.map { it.id } }) { Icon(Icons.Rounded.SelectAll, "Select all", tint = p.textPrimary) }
                // The grid has no per-row "remove" button, so a wide layout offers it for the selection instead.
                if (wide) IconButton({ selectedItems.forEach { vm.remove(it) }; selection = emptyList() }) { Icon(Icons.Rounded.Delete, "Remove from playlist", tint = p.textPrimary) }
            } else {
                if (showBackButton) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = p.textPrimary) } else Spacer(Modifier.width(16.dp))
                Text(playlist?.name.orEmpty(), color = p.textPrimary, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (wide && local.isNotEmpty()) IconButton({ gridView = !gridView }) {
                    Icon(if (gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView, if (gridView) "List view" else "Grid view", tint = p.textSecondary)
                }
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
        if (wide && !selecting) {
            val lastItem = local.firstOrNull { it.toMediaFile().uri == lastUri }
            if (lastItem != null) DhvonContinueBar(lastItem.title, { play(local.indexOf(lastItem)) })
        }
        if (local.isEmpty()) EmptyState(Icons.AutoMirrored.Rounded.PlaylistPlay, "This playlist is empty", "Long-press files in any folder, then choose “Add to playlist”.")
        if (wide && gridView) LazyVerticalGrid(
            GridCells.Adaptive(190.dp), Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            gridItems(local, key = { it.id }) { item ->
                val file = item.toMediaFile()
                MediaGridCard(
                    file, item.id in orderOf, selecting, { if (selecting) toggle(item) else play(local.indexOf(item)) }, { toggle(item) },
                    lastPlayed = file.uri == lastUri, selectionOrder = orderOf[item.id],
                )
            }
        } else LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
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
