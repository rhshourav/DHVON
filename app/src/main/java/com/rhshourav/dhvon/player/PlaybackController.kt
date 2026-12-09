// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.rhshourav.dhvon.VideoPlayerActivity
import com.rhshourav.dhvon.data.local.LONG_VIDEO_THRESHOLD_MS
import com.rhshourav.dhvon.data.local.PlaybackStateEntity
import com.rhshourav.dhvon.data.media.MediaRepository
import com.rhshourav.dhvon.data.media.SupportedMediaFormats
import com.rhshourav.dhvon.data.media.sortedByPreference
import com.rhshourav.dhvon.data.settings.Keys
import com.rhshourav.dhvon.data.settings.SettingsRepository
import com.rhshourav.dhvon.data.user.UserDataRepository
import com.rhshourav.dhvon.di.ApplicationScope
import com.rhshourav.dhvon.domain.MediaFile
import com.rhshourav.dhvon.domain.durationHint
import com.rhshourav.dhvon.domain.isVideoItem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** What the round button did when tapped. */
enum class ResumeResult { NONE, VIDEO, AUDIO }

/** Which screen owns playback: the music Now Playing screen (MainActivity) or VideoPlayerActivity (video mode and audio mode alike). */
enum class PlayerSurface { MUSIC, VIDEO }

data class QueueEntry(val uri: String, val title: String, val subtitle: String, val isVideo: Boolean, val durationMs: Long)

data class PlaybackUiState(
    val hasMedia: Boolean = false,
    val title: String = "",
    val subtitle: String = "",
    val uri: String = "",
    val isVideo: Boolean = false,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val durationMs: Long = 0,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queue: List<QueueEntry> = emptyList(),
    val currentIndex: Int = 0,
    val speed: Float = 1f,
    /** LibVLC, not ExoPlayer, is producing the sound (ALAC fallback): EQ / crossfeed / delay do not apply. */
    val vlcAudio: Boolean = false,
    /**
     * Where the current queue was started from — a playlist, or a folder / pseudo-folder ("@videos", "@favorites", ...) — so that when the app is
     * entered from outside (notification, Quick Settings, widget) the screens behind the player can be rebuilt. At most one is set; both are
     * null for a queue started from Home / Search, an "Open with", or a restored session.
     */
    val sourcePlaylistId: Long? = null,
    val sourceFolderPath: String? = null,
)

/** UI-facing facade over the shared player: queue building, resume, transport and a Compose-friendly state flow. */
@Singleton
class PlaybackController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val holder: PlayerHolder,
    private val userData: UserDataRepository,
    private val media: MediaRepository,
    private val settings: SettingsRepository,
    private val sleepTimer: SleepTimer,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()
    val player: ExoPlayer get() = holder.player

    private var queueSaveJob: Job? = null
    private val _surface = MutableStateFlow(PlayerSurface.MUSIC)
    /** The screen that owns playback right now — the media notification reopens that one (see DhvonPlaybackService). */
    val surface: StateFlow<PlayerSurface> = _surface.asStateFlow()
    /** The queue-building job of the newest open request. A newer request cancels it, so rapid taps can't interleave two queues. */
    private var openJob: Job? = null
    /** The folder (or pseudo-folder) the current queue was started from — so auto-advance keeps its "last played" up to date. */
    private var queueContext: String? = null
    /** The playlist the current queue was started from, if any (published as [PlaybackUiState.sourcePlaylistId]). */
    private var queuePlaylistId: Long? = null
    private var restored = false

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish(player, rebuildQueue = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION))
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) scheduleQueueSave()
            else if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) saveSession(fullQueue = false)
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) recordLastPlayed(player.currentMediaItem)
            // A file that really starts — or auto-advances into — playback loses its NEW badge (a restored, still-paused queue does not).
            if (player.playWhenReady && events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)
            ) markPlayed(player.currentMediaItem?.mediaId)
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) onTransitionForAudioFallback(player)
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) saveSession(fullQueue = false) }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { publish(holder.player, rebuildQueue = false) }

        /** Auto-advance, Next / Previous or a pick from the playlist: the video that comes up resumes like one opened from the list. */
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) resumeInQueue(mediaItem)
        }

        /** A queued/restored file that no longer exists shouldn't wedge the player: skip it, or clear the queue. */
        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND || error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION) {
                val p = holder.player
                if (p.hasNextMediaItem()) { p.seekToNextMediaItem(); p.prepare() } else { p.stop(); p.clearMediaItems() }
            } else if (vlcAudio == null && isAlacDecodeFailure(error)) {
                enterAudioFallback()          // no decoder / container support for ALAC: LibVLC takes the track instead of an error
            }
        }

        /** ALAC whose only audio track no renderer can decode doesn't always raise an error — it just stays silent. */
        override fun onTracksChanged(tracks: Tracks) {
            if (vlcAudio != null) return
            val item = holder.player.currentMediaItem ?: return
            if (item.isVideoItem) return
            val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            if (audio.isEmpty() || audio.any { it.isDecodable() }) return
            val alac = audio.any { g -> (0 until g.length).any { SupportedMediaFormats.isAlacMime(g.getTrackFormat(it).sampleMimeType) } } || alacByName(item.mediaId)
            if (alac) enterAudioFallback()
        }

        /** A headset button or notification "play / pause" reaches the parked ExoPlayer; for the VLC engine that means the same. */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (pendingMirror > 0) { pendingMirror--; return }          // our own mirror write, not a user action
            val v = vlcAudio ?: return
            if (playWhenReady != v.playing) v.setPlaying(playWhenReady)
        }
    }

    init {
        scope.launch { holder.playerFlow.collect { p -> p.addListener(listener); publish(p, true) } }
        scope.launch { sleepTimer.fired.collect { vlcAudio?.setPlaying(false) } }     // timed sleep also stops the LibVLC audio engine
        // Position checkpoint every 5 s while playing, so a killed process loses at most a few seconds.
        scope.launch { while (true) { delay(5_000); if (holder.player.isPlaying) saveSession(fullQueue = false) } }
    }

    // ------------------------------------------------------------------ session persistence (background-play robustness)

    private fun scheduleQueueSave() {
        queueSaveJob?.cancel()
        queueSaveJob = scope.launch { delay(800); saveSession(fullQueue = true) }
    }

    private fun saveSession(fullQueue: Boolean) {
        val p = holder.player
        if (p.currentMediaItem?.mediaId?.let { media.isUriBlocked(it) } == true) return      // do not track: no queue is remembered for a blocked file
        val index = p.currentMediaItemIndex.coerceAtLeast(0)
        val pos = positionMs().coerceAtLeast(0L)
        val json = if (fullQueue) {
            JSONArray().also { arr ->
                for (i in 0 until p.mediaItemCount) {
                    val m = p.getMediaItemAt(i)
                    arr.put(JSONObject().put("u", m.mediaId).put("t", m.mediaMetadata.title?.toString().orEmpty())
                        .put("a", m.mediaMetadata.artist?.toString().orEmpty()).put("v", m.isVideoItem).put("d", m.durationHint))
                }
            }.toString()
        } else null
        scope.launch {
            if (json != null) settings.set(Keys.SESSION_QUEUE, json)
            settings.set(Keys.SESSION_INDEX, index)
            settings.set(Keys.SESSION_POS, pos)
        }
    }

    /**
     * Brings back the last queue (paused, at the saved position) after the process was killed.
     * Called once media access is available; does nothing if something is already loaded or the user turned it off.
     */
    fun restoreLastSession() {
        if (restored) return
        restored = true
        scope.launch {
            val prefs = settings.settings.first()
            if (!prefs.restoreSession || holder.player.mediaItemCount > 0) return@launch
            val json = settings.get(Keys.SESSION_QUEUE).orEmpty()
            if (json.length < 3) return@launch
            val index = settings.get(Keys.SESSION_INDEX) ?: 0
            val pos = settings.get(Keys.SESSION_POS) ?: 0L
            val files = runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map {
                    val o = arr.getJSONObject(it)
                    MediaFile(0, o.getString("u"), o.optString("t"), o.optString("t"), o.optLong("d"), 0, 0, "", o.optBoolean("v"), artist = o.optString("a"))
                }
            }.getOrNull().orEmpty()
            if (files.isEmpty()) return@launch
            holder.setDecoderMode(prefs.decoderMode)
            holder.setPreferredAudioLanguage(if (prefs.preferEnglishAudio) "en" else null)
            _surface.value = if (files[index.coerceIn(files.indices)].isVideo) PlayerSurface.VIDEO else PlayerSurface.MUSIC
            val p = holder.player
            p.setMediaItems(files.map { it.toMediaItem() }, index.coerceIn(files.indices), pos)
            p.playWhenReady = false
            p.prepare()
        }
    }

    /** Remembers the playing file for its own folder and for the folder view it was started from. */
    private fun recordLastPlayed(item: MediaItem?) {
        val m = item ?: return
        val uri = m.mediaId
        val title = m.mediaMetadata.title?.toString().orEmpty()
        val physical = media.library.value.find(uri)?.folderPath?.takeIf { it.isNotBlank() }
        val ctx = queueContext
        scope.launch {
            if (physical != null) userData.setFolderLastPlayed(physical, uri, title)
            if (ctx != null && ctx != physical) userData.setFolderLastPlayed(ctx, uri, title)
        }
    }

    private var lastMarkedPlayed: String? = null

    /** Clears [uri]'s NEW badge. Public for entry points that start playback outside the queue ("Open with DHVON"). */
    fun markPlayed(uri: String?) {
        if (uri.isNullOrEmpty() || uri == lastMarkedPlayed) return
        lastMarkedPlayed = uri
        scope.launch { userData.markPlayed(uri) }
    }

    // ------------------------------------------------------------------ LibVLC audio fallback (.alac)

    /** Headless LibVLC engine; non-null while it, not ExoPlayer, produces the sound. ExoPlayer stays parked (stopped) on the same item as the queue authority. */
    private var vlcAudio: VlcAudioFallback? = null
    /** Once ExoPlayer has failed on ALAC in this process, later ALAC tracks go straight to VLC instead of failing first. */
    private var alacNeedsVlc = false
    private var resumeAfterAdvance = false
    private var pendingMirror = 0
    private var lastVlcSave = 0L

    /** True while LibVLC (not ExoPlayer) plays the current audio track. */
    val audioFallbackActive: Boolean get() = vlcAudio != null

    /** Position from whichever engine is producing the sound. */
    fun positionMs(): Long = vlcAudio?.positionMs() ?: holder.player.currentPosition

    /** For other listeners (the video screen): is this an error PlaybackController already turns into a LibVLC hand-over? */
    fun isAudioFallbackCandidate(error: PlaybackException): Boolean = vlcAudio != null || isAlacDecodeFailure(error)

    private val vlcCallbacks = object : VlcAudioFallback.Listener {
        override fun onStateChanged() { syncParkedPlayer(); publish(holder.player, rebuildQueue = false) }
        override fun onTime(positionMs: Long) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastVlcSave < 5_000) return
            lastVlcSave = now
            vlcAudio?.let { recordExternalPosition(it.positionMs(), it.durationMs) }
            saveSession(fullQueue = false)
        }
        override fun onEnded() = onVlcAudioEnded()
        override fun onError() = onVlcAudioError()
    }

    /**
     * ExoPlayer's playWhenReady mirrors VLC's playing flag, so the media notification, headset buttons and the service's
     * keep-alive check see the right state. Only writes on a difference, and counts its own writes so the listener can ignore them.
     */
    private fun syncParkedPlayer() {
        val p = holder.player
        val target = vlcAudio?.playing == true
        if (p.playWhenReady != target) { pendingMirror++; p.playWhenReady = target }
    }

    private fun Tracks.Group.isDecodable(): Boolean = (0 until length).any {
        val support = getTrackSupport(it)
        support == C.FORMAT_HANDLED || support == C.FORMAT_EXCEEDS_CAPABILITIES
    }

    private fun isAlacDecodeFailure(error: PlaybackException): Boolean {
        val item = holder.player.currentMediaItem ?: return false
        if (item.isVideoItem) return false
        val decoderIssue = when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> true
            else -> false
        }
        if (!decoderIssue) return false
        val mime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType     // also catches ALAC inside .m4a
        return SupportedMediaFormats.isAlacMime(mime) || alacByName(item.mediaId)
    }

    private fun alacByName(uri: String): Boolean {
        val name = media.library.value.find(uri)?.displayName ?: displayNameOf(uri) ?: return false
        return SupportedMediaFormats.extensionOf(name) in SupportedMediaFormats.VLC_AUDIO_FALLBACK_EXTENSIONS
    }

    private fun displayNameOf(uriString: String): String? {
        val uri = uriString.toUri()
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun shouldUseVlc(item: MediaItem?): Boolean = item != null && !item.isVideoItem && alacNeedsVlc && alacByName(item.mediaId)

    private fun wake(p: Player) { if (p.playbackState == Player.STATE_IDLE) p.prepare(); p.play() }

    /** ExoPlayer failed on an ALAC track that was meant to be playing: hand it to LibVLC at the same position. */
    private fun enterAudioFallback() {
        val p = holder.player
        val item = p.currentMediaItem ?: return
        if (vlcAudio != null || item.isVideoItem) return
        alacNeedsVlc = true
        if (!p.playWhenReady) return              // a restored / paused queue: VLC starts when the user presses play (see togglePlayPause)
        val start = p.currentPosition.coerceAtLeast(0L)
        p.stop()                                  // parked: the queue, shuffle order and repeat mode stay on ExoPlayer
        if (!startVlc(item, start)) onVlcAudioError()
    }

    private fun startVlc(item: MediaItem, startMs: Long): Boolean {
        val engine = VlcAudioFallback(context, vlcCallbacks)
        if (!engine.start(item.mediaId.toUri(), startMs, holder.player.playbackParameters.speed)) { engine.release(); return false }
        vlcAudio = engine
        lastVlcSave = SystemClock.elapsedRealtime()
        ensureService()
        syncParkedPlayer()
        publish(holder.player, rebuildQueue = false)
        return true
    }

    private fun releaseVlc() {
        val v = vlcAudio ?: return
        vlcAudio = null
        v.release()
        publish(holder.player, rebuildQueue = false)
    }

    /** A new item became current (skip, auto-advance, new queue): end the old VLC session and route the new item to the right engine. */
    private fun onTransitionForAudioFallback(p: Player) {
        val wasVlc = vlcAudio != null
        val keepPlaying = wasVlc && (vlcAudio?.playing == true || resumeAfterAdvance)
        resumeAfterAdvance = false
        if (wasVlc) releaseVlc()
        val item = p.currentMediaItem ?: return
        if (shouldUseVlc(item)) {
            if (keepPlaying || (!wasVlc && p.playWhenReady)) {
                val start = p.currentPosition.coerceAtLeast(0L)
                p.stop()                          // ExoPlayer would only fail on it again
                if (!startVlc(item, start)) onVlcAudioError()
            }
            return
        }
        if (keepPlaying) wake(p)                  // the parked player takes over again
    }

    private fun onVlcAudioEnded() {
        val v = vlcAudio ?: return
        val p = holder.player
        recordExternalPosition(0L, v.durationMs, finished = true)
        if (sleepTimer.onExternalTrackEnded()) { v.setPlaying(false); return }       // "end of track" sleep timer: stay paused
        when {
            p.repeatMode == Player.REPEAT_MODE_ONE -> v.restart()
            p.hasNextMediaItem() -> { resumeAfterAdvance = true; p.seekToNextMediaItem() }
            p.repeatMode == Player.REPEAT_MODE_ALL && p.mediaItemCount > 1 -> { resumeAfterAdvance = true; p.seekTo(0, C.TIME_UNSET) }
            else -> v.setPlaying(false)
        }
    }

    /** VLC couldn't play it either: the one case that still ends in a message. Skips on, but never loops through a repeating queue of bad files. */
    private fun onVlcAudioError() {
        releaseVlc()
        Toast.makeText(context, "Couldn't play this track", Toast.LENGTH_SHORT).show()
        val p = holder.player
        if (p.repeatMode == Player.REPEAT_MODE_OFF && p.hasNextMediaItem()) { p.seekToNextMediaItem(); wake(p) } else p.stop()
    }

    /** The Resume button's way in: the player reopens in the mode (audio or video) you used last. */
    private fun openVideoUi() {
        context.startActivity(
            Intent(context, VideoPlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(VideoPlayerActivity.EXTRA_RESTORE_LAST_MODE, true)
        )
    }

    /**
     * The round button: resume whatever was playing last.
     * A loaded (paused / restored) queue just plays; otherwise the most recently played file is started inside its own
     * folder so playback continues with the files that follow it. Audio → caller opens Now Playing; video opens itself.
     */
    suspend fun resumeLast(): ResumeResult {
        val cur = state.value
        if (cur.hasMedia) {
            ensureService()
            val p = holder.player
            if (!p.isPlaying) { if (p.playbackState == Player.STATE_ENDED) p.seekTo(0); p.play() }
            return if (cur.isVideo) { _surface.value = PlayerSurface.VIDEO; openVideoUi(); ResumeResult.VIDEO }
            else { _surface.value = PlayerSurface.MUSIC; ResumeResult.AUDIO }
        }
        val lib = media.library.value
        val last = userData.recent.first().firstNotNullOfOrNull { e -> lib.find(e.uri) } ?: return ResumeResult.NONE
        val siblings = lib.all.filter { it.folderPath == last.folderPath && it.isVideo == last.isVideo }
            .sortedByPreference(settings.settings.first().smartSortEnabled).ifEmpty { listOf(last) }
        val idx = siblings.indexOfFirst { it.uri == last.uri }.coerceAtLeast(0)
        return if (last.isVideo) { playVideo(siblings, idx, last.folderPath, openInLastMode = true); ResumeResult.VIDEO }
        else { playAudio(siblings, idx, false, last.folderPath); ResumeResult.AUDIO }
    }

    private fun ensureService() { runCatching { context.startService(Intent(context, DhvonPlaybackService::class.java)) } }

    private fun publish(p: Player, rebuildQueue: Boolean) {
        val item = p.currentMediaItem
        val old = _state.value
        val vlc = vlcAudio
        val queue = if (rebuildQueue || old.queue.size != p.mediaItemCount) {
            (0 until p.mediaItemCount).map {
                val m = p.getMediaItemAt(it)
                QueueEntry(m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(), m.isVideoItem, m.durationHint)
            }
        } else old.queue
        _state.value = PlaybackUiState(
            hasMedia = item != null,
            title = item?.mediaMetadata?.title?.toString().orEmpty(),
            subtitle = item?.mediaMetadata?.artist?.toString().orEmpty(),
            uri = item?.mediaId.orEmpty(),
            isVideo = item?.isVideoItem == true,
            isPlaying = vlc?.playing ?: p.isPlaying,
            buffering = vlc == null && p.playbackState == Player.STATE_BUFFERING,
            durationMs = vlc?.durationMs?.takeIf { it > 0 } ?: p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item?.durationHint ?: 0L,
            shuffleEnabled = p.shuffleModeEnabled,
            repeatMode = p.repeatMode,
            queue = queue,
            currentIndex = p.currentMediaItemIndex,
            speed = p.playbackParameters.speed,
            vlcAudio = vlc != null,
            sourcePlaylistId = queuePlaylistId,
            sourceFolderPath = queueContext,
        )
    }

    // ------------------------------------------------------------------ starting playback

    /**
     * Opens the video player; resumes from the last saved position when enabled in settings.
     * The screen opens first (with a spinner) and the queue is prepared right behind it, so the tap never waits on setup work.
     */
    fun playVideo(files: List<MediaFile>, index: Int, folderContext: String? = null, openInLastMode: Boolean = false) {
        if (files.isEmpty()) return
        val first = files[index]
        _surface.value = PlayerSurface.VIDEO
        launchVideoUi(first, openInLastMode)
        openJob?.cancel()
        openJob = scope.launch {
            val resume = smartResumeMs(first.uri, first.durationMs)
            setQueue(files, index, resume ?: C.TIME_UNSET, shuffle = false, folderContext = folderContext)
        }
    }

    /**
     * Starts the video screen at once with just the file being opened (URI + title) — no I/O. The queue never travels in the Intent:
     * it already lives in this singleton, and a big folder's worth of URIs could overflow the Binder limit.
     */
    private fun launchVideoUi(file: MediaFile, restoreLastMode: Boolean) {
        context.startActivity(
            Intent(context, VideoPlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(VideoPlayerActivity.EXTRA_RESTORE_LAST_MODE, restoreLastMode)
                .putExtra(VideoPlayerActivity.EXTRA_OPEN_URI, file.uri)
                .putExtra(VideoPlayerActivity.EXTRA_OPEN_TITLE, file.title)
        )
    }

    /** Plays [file] inside [list] (queue = every item of the same type, in list order). */
    fun playFrom(file: MediaFile, list: List<MediaFile>, folderContext: String? = null) {
        val same = list.filter { it.isVideo == file.isVideo }.ifEmpty { listOf(file) }
        val idx = same.indexOfFirst { it.uri == file.uri }.coerceAtLeast(0)
        if (file.isVideo) playVideo(same, idx, folderContext) else playAudio(same, idx, false, folderContext)
    }

    fun playAudio(files: List<MediaFile>, index: Int, shuffle: Boolean = false, folderContext: String? = null) {
        if (files.isEmpty()) return
        val start = if (shuffle) Random.nextInt(files.size) else index.coerceIn(files.indices)
        _surface.value = PlayerSurface.MUSIC
        openJob?.cancel()
        openJob = scope.launch { setQueue(files, start, C.TIME_UNSET, shuffle, folderContext) }
    }

    /** Mixed audio/video queues (playlists). Opens the video screen only when the starting item is a video. */
    fun playMixed(files: List<MediaFile>, index: Int, shuffle: Boolean = false, playlistId: Long? = null, folderContext: String? = null) {
        if (files.isEmpty()) return
        val start = if (shuffle) Random.nextInt(files.size) else index.coerceIn(files.indices)
        val first = files[start]
        _surface.value = if (first.isVideo) PlayerSurface.VIDEO else PlayerSurface.MUSIC
        if (first.isVideo) launchVideoUi(first, restoreLastMode = false)       // the screen first, the queue right behind it
        openJob?.cancel()
        openJob = scope.launch {
            val resume = if (first.isVideo) smartResumeMs(first.uri, first.durationMs) else null
            setQueue(files, start, resume ?: C.TIME_UNSET, shuffle, folderContext, playlistId)
        }
    }

    /**
     * Temporary queue from a multi-selection: plays [files] exactly in the order given (shuffle off), audio, video or mixed.
     * Nothing is written to any playlist. [playFrom] is not used because it keeps only items of the first file's type.
     */
    fun playOrdered(files: List<MediaFile>, playlistId: Long? = null, folderContext: String? = null) =
        playMixed(files, 0, shuffle = false, playlistId = playlistId, folderContext = folderContext)

    /** ACTION_VIEW / "Open with DHVON". Audio files opened this way are queued as audio (the video screen shows its audio mode). */
    fun playExternal(uri: String, title: String, isVideo: Boolean = true) {
        val f = MediaFile(0, uri, title, title, 0, 0, 0, "", isVideo = isVideo)
        _surface.value = PlayerSurface.VIDEO          // the video screen hosts audio files too (its audio mode)
        openJob?.cancel()
        openJob = scope.launch {
            val resume = if (isVideo) smartResumeMs(uri, 0L) else if (settings.settings.first().resumePlayback) resumePosition(uri) else null
            setQueue(listOf(f), 0, resume ?: C.TIME_UNSET, false)
        }
    }

    /**
     * Smart resume for VIDEO. A video longer than 6 minutes resumes at its saved position when that is at least 5 s in and at least 10 s
     * before the end — also when it is picked from a folder queue or a playlist. A video of 6 minutes or less always starts at 0:00,
     * whatever was saved. Null = start at 0:00. Honours the "Resume playback" setting; never resumes a blocked file.
     * [durationHintMs] is what the library knows (0 for a file opened from outside); the duration saved with the position fills the gap.
     */
    private suspend fun smartResumeMs(uri: String, durationHintMs: Long): Long? {
        if (!settings.settings.first().resumePlayback || media.isUriBlocked(uri)) return null
        val saved = userData.positionFor(uri) ?: return null
        val duration = maxOf(durationHintMs, saved.durationMs)
        if (duration <= LONG_VIDEO_THRESHOLD_MS) return null
        return saved.positionMs.takeIf { it in 5_000L..(duration - 10_000L) }
    }

    /** The queue moved on by itself (or by Next / Previous): look up the new video's saved position and jump to it, unless the user already moved. */
    private fun resumeInQueue(item: MediaItem?) {
        val m = item ?: return
        if (!m.isVideoItem) return
        scope.launch {
            val pos = smartResumeMs(m.mediaId, m.durationHint) ?: return@launch
            val p = holder.player
            if (p.currentMediaItem?.mediaId == m.mediaId && p.currentPosition < 3_000L) p.seekTo(pos)
        }
    }

    private suspend fun resumePosition(uri: String): Long? =
        userData.positionFor(uri)?.takeIf { it.positionMs > 5_000 && (it.durationMs <= 0 || it.positionMs < it.durationMs * 0.95) }?.positionMs

    private suspend fun setQueue(files: List<MediaFile>, index: Int, startMs: Long, shuffle: Boolean, folderContext: String? = null, playlistId: Long? = null) {
        queueContext = folderContext
        queuePlaylistId = playlistId
        persistCurrent()
        releaseVlc()                               // a new queue ends any LibVLC audio session
        val prefs = settings.settings.first()
        holder.setDecoderMode(prefs.decoderMode)   // rebuilds the player only if the mode actually changed
        holder.setSeekSnap(prefs.seekSnap)
        holder.setPreferredAudioLanguage(if (prefs.preferEnglishAudio) "en" else null)
        val items = withContext(Dispatchers.Default) { files.map { it.toMediaItem() } }   // a whole folder's worth of items: not on the main thread
        val p = holder.player
        p.setMediaItems(items, index, startMs)
        if (shuffle) p.shuffleFromCurrent()          // start item first, then every other item once — nothing is skipped
        p.shuffleModeEnabled = shuffle
        p.prepare()
        p.playWhenReady = true
        ensureService()
    }

    private fun persistCurrent() {
        val p = holder.player
        val item = p.currentMediaItem ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item.durationHint
        val pos = positionMs()
        scope.launch {
            userData.savePosition(PlaybackStateEntity(item.mediaId, item.mediaMetadata.title?.toString().orEmpty(), item.isVideoItem, pos, dur, System.currentTimeMillis()))
        }
    }

    /** Resume position reported by an engine other than ExoPlayer (the LibVLC software fallback). */
    fun recordExternalPosition(positionMs: Long, durationMs: Long, finished: Boolean = false) {
        val item = holder.player.currentMediaItem ?: return
        val dur = durationMs.takeIf { it > 0 } ?: item.durationHint
        scope.launch {
            userData.savePosition(
                PlaybackStateEntity(
                    item.mediaId, item.mediaMetadata.title?.toString().orEmpty(), item.isVideoItem,
                    if (finished) 0L else positionMs.coerceAtLeast(0L), dur, System.currentTimeMillis(),
                )
            )
        }
    }

    // ------------------------------------------------------------------ transport

    fun togglePlayPause() {
        vlcAudio?.let { v -> v.setPlaying(!v.playing); ensureService(); return }
        val p = holder.player
        val item = p.currentMediaItem
        if (item != null && !p.isPlaying && shouldUseVlc(item)) {
            val start = p.currentPosition.coerceAtLeast(0L)
            p.stop()
            if (!startVlc(item, start)) onVlcAudioError()
            return
        }
        if (p.isPlaying) p.pause() else { ensureService(); if (p.playbackState == Player.STATE_ENDED) p.seekTo(0); p.play() }
    }
    fun next() = holder.player.seekToNextMediaItem()
    fun previous() { if (positionMs() > 3_000) seekTo(0) else holder.player.seekToPreviousMediaItem() }
    fun seekTo(ms: Long) {
        val v = vlcAudio
        if (v != null) v.seekTo(ms.coerceAtLeast(0)) else holder.player.seekTo(ms.coerceAtLeast(0))
    }
    fun seekBy(deltaMs: Long) {
        val v = vlcAudio
        if (v != null) { v.seekTo((v.positionMs() + deltaMs).coerceIn(0, v.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)); return }
        val p = holder.player
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + deltaMs).coerceIn(0, dur))
    }
    fun skipTo(index: Int) = holder.player.seekTo(index, C.TIME_UNSET)
    /**
     * Flips shuffle for the whole queue while the current item keeps playing. This is also what makes the LibVLC software fallback
     * shuffle correctly: while VLC plays the current file, ExoPlayer stays parked on that same item as the queue authority
     * (VideoPlayerViewModel.onVlcEnded asks it for the next item), so re-ordering it re-orders — or restores — what VLC plays next.
     */
    fun toggleShuffle() {
        val p = holder.player
        val on = !p.shuffleModeEnabled
        if (on) p.shuffleFromCurrent()               // turning shuffle on mid-queue must still reach every other item
        p.shuffleModeEnabled = on
    }
    /** Off → Loop All → Loop One. */
    fun cycleRepeat() {
        val p = holder.player
        p.repeatMode = when (p.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
    fun setRepeat(mode: Int) { holder.player.repeatMode = mode }
    fun setSpeed(speed: Float) { val s = speed.coerceIn(0.25f, 4f); holder.player.setPlaybackSpeed(s); vlcAudio?.setRate(s) }
    fun stopAndClear() { persistCurrent(); releaseVlc(); queueContext = null; queuePlaylistId = null; holder.player.stop(); holder.player.clearMediaItems() }

    // ------------------------------------------------------------------ queue editing

    fun playNext(file: MediaFile) {
        val p = holder.player
        if (p.mediaItemCount == 0) playAudio(listOf(file), 0)
        else p.addMediaItem((p.currentMediaItemIndex + 1).coerceAtMost(p.mediaItemCount), file.toMediaItem())
    }
    fun addToQueue(file: MediaFile) {
        val p = holder.player
        if (p.mediaItemCount == 0) playAudio(listOf(file), 0) else p.addMediaItem(file.toMediaItem())
    }
    fun moveQueueItem(from: Int, to: Int) = holder.player.moveMediaItem(from, to)
    fun removeFromQueue(index: Int) = holder.player.removeMediaItem(index)
}
