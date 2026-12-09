// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.rhshourav.dhvon.MainActivity
import com.rhshourav.dhvon.R
import com.rhshourav.dhvon.VideoPlayerActivity
import com.rhshourav.dhvon.data.local.PlaybackStateEntity
import com.rhshourav.dhvon.data.user.UserDataRepository
import com.rhshourav.dhvon.domain.durationHint
import com.rhshourav.dhvon.domain.isVideoItem
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import javax.inject.Inject

/**
 * Foreground MediaSessionService: owns the MediaSession around the shared ExoPlayer, which gives us
 * background audio, the lock-screen / notification controls, Bluetooth + headset-button handling and audio focus
 * (focus + "becoming noisy" are configured on the player itself). Resume positions are persisted to Room here.
 */
@AndroidEntryPoint
class DhvonPlaybackService : MediaSessionService() {

    @Inject lateinit var holder: PlayerHolder
    @Inject lateinit var userData: UserDataRepository
    @Inject lateinit var effects: AudioEffectsController
    @Inject lateinit var playback: PlaybackController

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var recorder: PlaybackRecorder

    override fun onCreate() {
        super.onCreate()
        effects.start()
        recorder = PlaybackRecorder(userData, scope)
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_dhvon_mono) }
        )
        val mediaSession = MediaSession.Builder(this, holder.player).setId("dhvon").build()
        session = mediaSession
        // Where a tap on the media notification goes follows the screen that owns playback (music Now Playing / the video screen). The first
        // emission runs inline, so the target is set before the notification is first built.
        scope.launch { playback.surface.collect { updateNotificationTarget(it == PlayerSurface.VIDEO) } }
        // The UI drives the shared player directly (no MediaController ever connects), so Media3 would never learn about this
        // session and would never post the media notification. Registering it here is what puts the controls
        // on the lock screen / shade — including when video is playing in background-audio mode.
        addSession(mediaSession)
        // Decoder switches rebuild the player — keep the session (and the recorder) pointed at the live one.
        scope.launch {
            holder.playerFlow.collect { p ->
                session?.player = p
                recorder.attach(p)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * What a tap on the media notification opens. Music: Now Playing in MainActivity. Video (video mode *or* audio mode, which is the same
     * activity): VideoPlayerActivity, flagged so it comes back exactly as it was instead of restarting the file or resetting its mode.
     */
    private fun updateNotificationTarget(isVideoSession: Boolean) {
        session?.setSessionActivity(buildPlayerPendingIntent(this, isVideoSession))
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing only if audio is actually playing; otherwise there is nothing to keep alive.
        if (!holder.player.playWhenReady || holder.player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        recorder.flushNow()
        holder.player.pause()
        session?.release()
        session = null
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * The ONE place that knows how to open the player from outside the app: the media notification, the Quick Settings / lock-screen media
 * card (both show whatever [MediaSession.setSessionActivity] holds) and any home-screen widget. Build widget PendingIntents with
 * [buildPlayerPendingIntent] too, so every entry point behaves the same.
 *
 * Deliberately NOT a TaskStackBuilder: its root intent carries FLAG_ACTIVITY_CLEAR_TASK, which would finish a player that is already on
 * screen and rebuild it, losing its audio / video mode and picture settings (the notification is meant to bring it back exactly as it was).
 * Instead the player shares MainActivity's task (see the manifest), the intents bring the existing instance forward, and when the player
 * turns out to be the bottom of a brand-new task, VideoPlayerActivity.leavePlayer() puts MainActivity underneath on the way out.
 *
 *  - video session (video mode *or* audio mode, same activity): VideoPlayerActivity, flagged so it comes back as it was.
 *  - music session: MainActivity, which opens Now Playing (and, on a fresh instance, rebuilds the browse screens behind it).
 */
fun buildPlayerEntryIntent(context: Context, video: Boolean): Intent =
    if (video) {
        Intent(context, VideoPlayerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            putExtra(VideoPlayerActivity.EXTRA_FROM_NOTIFICATION, true)
        }
    } else {
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING, true)
        }
    }

/** [buildPlayerEntryIntent] as an immutable PendingIntent; the two kinds use different request codes so they never overwrite each other. */
fun buildPlayerPendingIntent(context: Context, video: Boolean): PendingIntent =
    PendingIntent.getActivity(
        context, if (video) 1002 else 1001, buildPlayerEntryIntent(context, video),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

private const val MIN_SAVE_POSITION_MS = 2_000L

/** Saves resume position every 5 s while playing, on pause, and on end/auto-advance. */
class PlaybackRecorder(private val repo: UserDataRepository, private val scope: CoroutineScope) : Player.Listener {
    private var player: Player? = null
    private var ticker: Job? = null

    fun attach(p: Player) {
        player?.removeListener(this)
        player = p
        p.addListener(this)
        ticker?.cancel()
        ticker = scope.launch { while (isActive) { delay(5_000); if (p.isPlaying) save() } }
    }

    fun flushNow() = save()

    override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) save() }

    override fun onPlaybackStateChanged(playbackState: Int) { if (playbackState == Player.STATE_ENDED) save(finished = true) }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
            oldPosition.mediaItem?.let { persist(it, 0L, it.durationHint) } // finished → counts as watched
        }
    }

    private fun save(finished: Boolean = false) {
        val p = player ?: return
        val item = p.currentMediaItem ?: return
        // A video that has just started (or was skipped to) sits at ~0:00 and buffers: saving that would erase the resume point smart resume
        // is about to read. Only an explicit "finished" resets the position.
        if (!finished && p.currentPosition < MIN_SAVE_POSITION_MS) return
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item.durationHint
        persist(item, if (finished) 0L else p.currentPosition, duration)
    }

    private fun persist(item: MediaItem, positionMs: Long, durationMs: Long) {
        scope.launch {
            repo.savePosition(
                PlaybackStateEntity(
                    uri = item.mediaId, title = item.mediaMetadata.title?.toString().orEmpty(),
                    isVideo = item.isVideoItem, positionMs = positionMs, durationMs = durationMs,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }
}
