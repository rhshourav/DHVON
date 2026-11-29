// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Headless LibVLC player for audio that ExoPlayer can't decode (Apple Lossless on a phone without an ALAC MediaCodec decoder or FFmpeg build).
 * There is no surface: [PlaybackController] owns it, keeps ExoPlayer parked on the same item as the queue authority, and routes transport,
 * position and "ended" through here. VLC decodes the audio too, so DHVON's DSP chain (EQ, crossfeed, delay) does not apply to it.
 *
 * ExoPlayer handles audio focus and "becoming noisy" itself; VLC doesn't, so both are handled here. All callbacks arrive on the main thread.
 */
class VlcAudioFallback(context: Context, private val listener: Listener) {

    interface Listener {
        /** The playing flag or the length changed. */
        fun onStateChanged()
        fun onTime(positionMs: Long)
        fun onEnded()
        fun onError()
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null
    private var fd: ParcelFileDescriptor? = null
    private var released = false
    private var noisyRegistered = false
    private var rate = 1f

    @Volatile var durationMs: Long = 0L
        private set
    @Volatile var playing: Boolean = false
        private set

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { setPlaying(false) }
    }

    private val focusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) main.post { if (!released && playing) setPlaying(false) }
            }
            .build()
    }

    /** Starts playing [uri] at [startMs]. Returns false when LibVLC couldn't be set up (the caller then reports the failure). */
    fun start(uri: Uri, startMs: Long, speed: Float): Boolean {
        rate = speed
        var vlc: LibVLC? = null
        var mp: MediaPlayer? = null
        return try {
            vlc = LibVLC(app, arrayListOf("--no-video"))
            mp = MediaPlayer(vlc)
            val media = if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
                fd = app.contentResolver.openFileDescriptor(uri, "r")      // LibVLC can't open content:// itself
                Media(vlc, fd!!.fileDescriptor)
            } else {
                Media(vlc, uri)
            }
            media.addOption(":no-video")
            if (startMs > 1_500L) media.addOption(":start-time=" + String.format(Locale.US, "%.3f", startMs / 1000.0))
            mp.media = media
            media.release()
            libVlc = vlc
            player = mp
            mp.setEventListener { e ->
                // LibVLC calls from its own thread; everything below hops to the main thread first.
                when (e.type) {
                    MediaPlayer.Event.Playing -> main.post { if (!released) { player?.setRate(rate); playing = true; listener.onStateChanged() } }
                    MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> main.post { if (!released) { playing = false; listener.onStateChanged() } }
                    MediaPlayer.Event.LengthChanged -> { val l = e.lengthChanged; main.post { if (!released) { durationMs = l; listener.onStateChanged() } } }
                    MediaPlayer.Event.TimeChanged -> { val t = e.timeChanged; main.post { if (!released) listener.onTime(t) } }
                    MediaPlayer.Event.EndReached -> main.post { if (!released) listener.onEnded() }
                    MediaPlayer.Event.EncounteredError -> main.post { if (!released) listener.onError() }
                    else -> Unit
                }
            }
            requestFocus()
            registerNoisy()
            mp.play()
            playing = true                    // optimistic; the Playing / Paused events keep it honest
            true
        } catch (t: Throwable) {
            runCatching { mp?.release() }
            runCatching { vlc?.release() }
            runCatching { fd?.close() }
            fd = null; player = null; libVlc = null
            false
        }
    }

    fun setPlaying(on: Boolean) {
        val mp = player ?: return
        if (released) return
        if (on) { requestFocus(); registerNoisy(); mp.play() } else { mp.pause(); abandonFocus(); unregisterNoisy() }
        playing = on
        listener.onStateChanged()
    }

    /** Live position (VLC's own clock), so a seek bar polling a few times a second moves smoothly. */
    fun positionMs(): Long = player?.time?.takeIf { it >= 0 } ?: 0L

    fun seekTo(ms: Long) { player?.setTime(ms.coerceAtLeast(0L)) }

    fun setRate(newRate: Float) { rate = newRate; player?.setRate(newRate) }

    /** Repeat-one: VLC stopped at the end, so go back to the start and play again. */
    fun restart() { player?.let { it.setTime(0L); it.play(); playing = true; listener.onStateChanged() } }

    /** stop() can block, so tear-down never runs on the main thread. */
    fun release() {
        if (released) return
        released = true
        playing = false
        abandonFocus()
        unregisterNoisy()
        val mp = player
        val vlc = libVlc
        val file = fd
        player = null; libVlc = null; fd = null
        runCatching { mp?.setEventListener(null) }
        thread(name = "dhvon-vlc-audio-release") {
            runCatching { mp?.stop() }
            runCatching { mp?.release() }
            runCatching { vlc?.release() }
            runCatching { file?.close() }
        }
    }

    private fun requestFocus() { runCatching { audioManager.requestAudioFocus(focusRequest) } }
    private fun abandonFocus() { runCatching { audioManager.abandonAudioFocusRequest(focusRequest) } }

    private fun registerNoisy() {
        if (noisyRegistered) return
        noisyRegistered = runCatching {
            ContextCompat.registerReceiver(app, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        runCatching { app.unregisterReceiver(noisyReceiver) }
        noisyRegistered = false
    }
}
