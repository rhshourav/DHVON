// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rhshourav.dhvon.data.media.ArtworkLoader
import com.rhshourav.dhvon.data.media.MediaRepository
import com.rhshourav.dhvon.data.settings.AppSettings
import com.rhshourav.dhvon.data.settings.SettingsRepository
import com.rhshourav.dhvon.data.update.AppUpdateChecker
import com.rhshourav.dhvon.data.user.UserDataRepository
import com.rhshourav.dhvon.player.AudioEffectsController
import com.rhshourav.dhvon.player.PlaybackController
import com.rhshourav.dhvon.ui.theme.AppIconManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RootViewModel @Inject constructor(
    val playback: PlaybackController,
    private val settingsRepo: SettingsRepository,
    private val media: MediaRepository,
    private val effects: AudioEffectsController,
    private val user: UserDataRepository,
    val artwork: ArtworkLoader,
    private val updateChecker: AppUpdateChecker,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    /** URIs that currently carry the NEW badge; provided to the whole UI through LocalNewUris. */
    val newUris: StateFlow<Set<String>> = user.newUris.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Folder paths that hold at least one file still tagged NEW; a folder loses its tag once every new file in it has been played. */
    val newFolders: StateFlow<Set<String>> = combine(media.library, newUris) { lib, fresh ->
        if (fresh.isEmpty()) emptySet<String>() else lib.all.asSequence().filter { it.uri in fresh }.map { it.folderPath }.toSet()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Called once the user has granted media access (or picked a SAF folder). */
    fun onMediaAccess() { media.start(); effects.start(); playback.restoreLastSession() }

    fun addSafTree(uri: Uri) { viewModelScope.launch { settingsRepo.addSafTree(uri.toString()) } }

    // ---- media notification → Now Playing. A flag rather than an event: a cold start has to survive the splash and the permission screen first.
    private val _openNowPlaying = MutableStateFlow(false)
    val openNowPlaying: StateFlow<Boolean> = _openNowPlaying.asStateFlow()
    fun requestOpenNowPlaying() { _openNowPlaying.value = true }
    fun consumeOpenNowPlaying() { _openNowPlaying.value = false }

    // ---- a brand-new MainActivity entered from outside (notification, Quick Settings card, the player closing as the task root): its NavController
    //      holds only Home, so the shell rebuilds Home → [playlist / folder the queue came from] once. Same flag-not-event reasoning as above.
    private val _rebuildBrowse = MutableStateFlow(false)
    val rebuildBrowse: StateFlow<Boolean> = _rebuildBrowse.asStateFlow()
    fun requestBrowseRebuild() { _rebuildBrowse.value = true }
    fun consumeBrowseRebuild() { _rebuildBrowse.value = false }

    // One quiet GitHub check per launch; the About screen shows the result.
    init { viewModelScope.launch { updateChecker.checkForUpdates() } }

    // The launcher icon follows the theme / accent. Only the wanted icon is recorded here (straight from the stored settings, so the placeholder
    // default above can never trigger a switch); AppIconManager changes the launcher alias once DHVON is in the background with nothing playing.
    init {
        AppIconManager.register(appContext)
        viewModelScope.launch {
            settingsRepo.settings.map { AppIconManager.variantFor(it) }.distinctUntilChanged()
                .collect { AppIconManager.requestSync(appContext, it) }
        }
    }
}