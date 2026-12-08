// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.screens

import androidx.compose.material.icons.automirrored.rounded.ViewList
import android.os.Build
import androidx.core.net.toUri
import com.rhshourav.dhvon.data.media.OpResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.rhshourav.dhvon.data.media.MediaRepository
import com.rhshourav.dhvon.data.settings.Keys
import com.rhshourav.dhvon.data.settings.SettingsRepository
import com.rhshourav.dhvon.data.settings.ViewMode
import com.rhshourav.dhvon.data.user.UserDataRepository
import com.rhshourav.dhvon.domain.FolderCategory
import com.rhshourav.dhvon.domain.MediaFolder
import com.rhshourav.dhvon.domain.StorageInfo
import com.rhshourav.dhvon.ui.components.*
import com.rhshourav.dhvon.ui.nav.Routes
import com.rhshourav.dhvon.ui.theme.LocalDhvon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val media: MediaRepository,
    private val settingsRepo: SettingsRepository,
    private val user: UserDataRepository,
) : ViewModel() {
    private val category = MutableStateFlow(FolderCategory.ALL)

    data class UiState(
        val loaded: Boolean = false,
        val category: FolderCategory = FolderCategory.ALL,
        val folders: List<MediaFolder> = emptyList(),
        val videoCount: Int = 0, val audioCount: Int = 0, val favoriteCount: Int = 0,
        val lastFolder: MediaFolder? = null,
        val storage: StorageInfo = StorageInfo(0, 0),
        val viewMode: ViewMode = ViewMode.LIST,
    )

    val state: StateFlow<UiState> = combine(media.library, category, settingsRepo.settings, user.lastFolder, user.favorites) { lib, cat, s, last, favs ->
        val all = MediaRepository.foldersOf(lib.all)
        UiState(
            loaded = lib.loaded, category = cat,
            folders = if (cat == FolderCategory.ALL) all else all.filter { it.category == cat },
            videoCount = lib.videos.size, audioCount = lib.audios.size, favoriteCount = favs.size,
            lastFolder = all.firstOrNull { it.path == last },
            storage = media.storageInfo(), viewMode = s.viewMode,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    // ---- deleting a whole folder (every media file the library knows inside it)
    private val _events = Channel<FileEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** Android shows ONE consent dialog for the whole batch (Android 11+). */
    fun deleteFolder(folder: MediaFolder) = viewModelScope.launch {
        val uris = media.library.value.all.filter { it.folderPath == folder.path }.map { it.uri.toUri() }
        if (uris.isEmpty()) { _events.send(FileEvent.Message("Nothing to delete in this folder")); return@launch }
        handle(withContext(Dispatchers.IO) { media.requestDelete(uris) }, PendingOp.Delete(uris, folder.path))
    }

    fun onGrantResult(ok: Boolean, op: PendingOp) = viewModelScope.launch {
        if (!ok || op !is PendingOp.Delete) { _events.send(FileEvent.Message("Cancelled")); return@launch }
        // Android 11+ already deleted the files; on 10 and below the consent only unlocks them, so delete again.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) finish(op)
        else handle(withContext(Dispatchers.IO) { media.requestDelete(op.uris) }, op)
    }

    private suspend fun handle(res: OpResult, op: PendingOp.Delete) = when (res) {
        OpResult.Done -> finish(op)
        is OpResult.NeedsGrant -> _events.send(FileEvent.Grant(res.sender, op))
        OpResult.NeedsStoragePermission -> _events.send(FileEvent.NeedWritePermission(op))
        is OpResult.Failed -> _events.send(FileEvent.Message(res.message))
    }

    private suspend fun finish(op: PendingOp.Delete) {
        op.folderPath?.let { withContext(Dispatchers.IO) { media.removeEmptyFolder(it) } }
        media.refresh()
        _events.send(FileEvent.Message("Folder deleted"))
    }

    /** One tap: the folder leaves the library at once (the settings change triggers a rescan) and Settings → Blocked folders can undo it. */
    fun blockFolder(folder: MediaFolder) = viewModelScope.launch {
        settingsRepo.addBlockedFolder(folder.path)
        _events.send(FileEvent.Message("“${folder.name}” is blocked — undo it in Settings → Blocked folders"))
    }

    fun setCategory(c: FolderCategory) { category.value = c }

    /** Master-detail: picking a folder in the left pane counts as opening it, so "Continue in …" on every layout stays in step. */
    fun markFolderOpened(path: String) { viewModelScope.launch { user.markFolderOpened(path) } }
    fun setViewMode(m: ViewMode) { viewModelScope.launch { settingsRepo.setEnum(Keys.VIEW, m) } }
}

@Composable
fun LibraryScreen(
    onOpenFolder: (String) -> Unit,
    onSearch: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenNowPlaying: () -> Unit = {},
    vm: LibraryViewModel = hiltViewModel(),
) {
    val p = LocalDhvon.current
    val ui by vm.state.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<MediaFolder?>(null) }
    val width = LocalDhvonWindowWidth.current
    FileEventHost(vm.events) { ok, op -> vm.onGrantResult(ok, op) }

    // Phones keep the original single-pane screen below, unchanged; tablets and desktops get folders on the left, the folder's media on the right.
    if (width != DhvonWindowWidth.COMPACT) LibraryMasterDetail(ui, vm, width, onSearch, onPickFolder, onOpenNowPlaying, onDelete = { deleting = it })
    else Column(Modifier.fillMaxSize().background(p.background)) {
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Folders", color = p.textPrimary, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onPickFolder) { SilverIcon(Icons.Rounded.CreateNewFolder, "Add folder", Modifier.size(26.dp)) }
                IconButton(onClick = onSearch) { SilverIcon(Icons.Rounded.Search, "Search", Modifier.size(26.dp)) }
            }
        }
        ui.lastFolder?.let { last ->
            item {
                Row(
                    Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.accent.copy(alpha = 0.16f))
                        .clickable { onOpenFolder(last.path) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, null, tint = p.accent)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Continue in ${last.name}", color = p.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Text("Last opened folder", color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = p.textSecondary)
                }
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(FolderCategory.entries.toList()) { c -> DhvonChip(c.label, ui.category == c, { vm.setCategory(c) }) }
            }
        }
        item {
            Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Folders", color = p.textPrimary, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.setViewMode(if (ui.viewMode == ViewMode.GRID) ViewMode.LIST else ViewMode.GRID) }) {
                    Icon(if (ui.viewMode == ViewMode.GRID) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView, "Toggle view", tint = p.textSecondary)
                }
            }
        }
        if (ui.loaded && ui.folders.isEmpty()) {
            item { EmptyState(Icons.Rounded.FolderOff, "No folders here", "Try another category, or add a folder with the + button.") }
        } else if (ui.viewMode == ViewMode.LIST) {
            items(ui.folders, key = { it.path }) { f -> FolderRow(f, { onOpenFolder(f.path) }, onDelete = { deleting = f }, onBlock = { vm.blockFolder(f) }) }
        } else {
            items(ui.folders.chunked(2), key = { it.first().path }) { pair ->
                Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { f -> FolderCard(f, { onOpenFolder(f.path) }, Modifier.weight(1f), onDelete = { deleting = f }, onBlock = { vm.blockFolder(f) }) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    StorageBar(ui.storage, Modifier.fillMaxWidth().padding(start = 20.dp, end = 96.dp, top = 10.dp, bottom = 10.dp))
    }

    deleting?.let { f ->
        ConfirmDialog(
            "Delete “${f.name}”?",
            "This deletes ${f.summary} from your device. Android will ask you to confirm, and it can't be undone.",
            "Delete",
            onConfirm = { vm.deleteFolder(f); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

/**
 * Left pane: header, "Continue in …", category chips, folder rows (the open one gets a card surface and an accent outline) and the storage bar.
 * Right pane: [FolderDetailContent] for the selected folder — by default the last-opened one, else the first.
 */
@Composable
private fun LibraryMasterDetail(
    ui: LibraryViewModel.UiState,
    vm: LibraryViewModel,
    width: DhvonWindowWidth,
    onSearch: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    onDelete: (MediaFolder) -> Unit,
) {
    val p = LocalDhvon.current
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    // A folder that vanished (deleted / blocked) falls back to the default; with a category filter on, the pick is kept even when filtered out of the list.
    val selectedPath = picked?.takeIf { sel -> ui.category != FolderCategory.ALL || ui.folders.any { it.path == sel } }
        ?: ui.lastFolder?.path ?: ui.folders.firstOrNull()?.path
    fun select(path: String) { picked = path; vm.markFolderOpened(path) }

    DhvonMasterDetailPane(
        master = {
            Column(Modifier.fillMaxSize().background(p.background)) {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Folders", color = p.textPrimary, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                            IconButton(onClick = onPickFolder) { SilverIcon(Icons.Rounded.CreateNewFolder, "Add folder", Modifier.size(26.dp)) }
                            // The PC sidebar already carries the search pill.
                            if (width != DhvonWindowWidth.EXPANDED) IconButton(onClick = onSearch) { SilverIcon(Icons.Rounded.Search, "Search", Modifier.size(26.dp)) }
                        }
                    }
                    ui.lastFolder?.let { last ->
                        item {
                            Row(
                                Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.accent.copy(alpha = 0.16f))
                                    .clickable { select(last.path) }.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.History, null, tint = p.accent)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Continue in ${last.name}", color = p.textPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                    Text("Last opened folder", color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(FolderCategory.entries.toList()) { c -> DhvonChip(c.label, ui.category == c, { vm.setCategory(c) }) }
                        }
                    }
                    if (ui.loaded && ui.folders.isEmpty()) {
                        item { EmptyState(Icons.Rounded.FolderOff, "No folders here", "Try another category, or add a folder with the + button.") }
                    } else items(ui.folders, key = { it.path }) { f ->
                        val shape = RoundedCornerShape(14.dp)
                        val open = f.path == selectedPath
                        Box(
                            Modifier.padding(horizontal = 8.dp).clip(shape).background(if (open) p.card else Color.Transparent)
                                .dhvonPointerHover(shape, hoverBorderColor = p.accent.copy(alpha = 0.55f), idleBorderColor = if (open) p.accent else Color.Transparent),
                        ) {
                            FolderRow(f, { select(f.path) }, onDelete = { onDelete(f) }, onBlock = { vm.blockFolder(f) })
                        }
                    }
                }
                StorageBar(ui.storage, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp))
            }
        },
        detail = {
            val path = selectedPath
            if (path != null) {
                val folderVm: FolderViewModel = hiltViewModel()
                FolderDetailContent(folderPath = path, showBackButton = false, onBack = {}, onOpenNowPlaying = onOpenNowPlaying, vm = folderVm)
            } else if (ui.loaded) {
                Column(Modifier.fillMaxSize().background(p.background), verticalArrangement = Arrangement.Center) {
                    EmptyState(Icons.Rounded.FolderOff, "No folders yet", "Add a folder with the + button, or play something from Home.")
                }
            }
        },
    )
}
