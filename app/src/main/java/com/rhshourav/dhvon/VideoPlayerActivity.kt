// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.rhshourav.dhvon.data.media.MediaKind
import com.rhshourav.dhvon.data.media.SupportedMediaFormats
import com.rhshourav.dhvon.data.settings.AppSettings
import com.rhshourav.dhvon.data.settings.SettingsRepository
import com.rhshourav.dhvon.data.settings.ThemeMode
import com.rhshourav.dhvon.player.PlaybackController
import com.rhshourav.dhvon.player.PlayerHolder
import com.rhshourav.dhvon.ui.screens.video.PlayerHost
import com.rhshourav.dhvon.ui.screens.video.VideoPlayerScreen
import com.rhshourav.dhvon.ui.screens.video.VideoPlayerViewModel
import com.rhshourav.dhvon.ui.theme.DhvonTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Full-screen video activity. It owns the things only an Activity can do: immersive mode, orientation, window
 * brightness, picture-in-picture, and the background-audio hand-off when you leave. By rhshourav.
 */
@AndroidEntryPoint
class VideoPlayerActivity : ComponentActivity(), PlayerHost {

    @Inject lateinit var holder: PlayerHolder
    @Inject lateinit var playback: PlaybackController
    @Inject lateinit var settingsRepo: SettingsRepository

    private val vm: VideoPlayerViewModel by viewModels()
    private val inPip = mutableStateOf(false)
    private var settings = AppSettings()
    /** The lookup of an externally opened file ("Open with"); a newer open cancels the one still in flight. */
    private var openJob: Job? = null

    /**
     * System Back / Back gesture. Enabled ONLY while [needsParentRebuild] holds; otherwise it stays off and Android's own Back handling
     * (with its predictive-back animation) is untouched. Compose's BackHandler for menus / the playlist panel / the lock is registered
     * later, so it still takes precedence over this one.
     */
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { leavePlayer() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Full-bleed on every edge (ALWAYS needs Android 11): otherwise Android may leave a black bar on the camera side only.
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        refreshBackCallback()
        handleIntent(intent)
        applyLaunchMode(intent)
        if (savedInstanceState == null) beginOpenIfRequested(intent)   // spinner before the first frame; not again after a process restore

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsRepo.settings.collect {
                    settings = it
                    if (it.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        setContent {
            val s by settingsRepo.settings.collectAsState(AppSettings())
            // The player is always dark, even when the app theme is Light.
            DhvonTheme(if (s.themeMode == ThemeMode.LIGHT) ThemeMode.OBSIDIAN else s.themeMode, s.accentCyan, s.compactDensity, s.accentArgb, s.textScale) {
                VideoPlayerScreen(vm, this@VideoPlayerActivity, inPip.value)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshBackCallback()      // the new intent decides whether Back is an "Open with" exit or a return to the app (see needsParentRebuild)
        // The media notification only brings the player back: same file, same position, same mode (video or audio), same picture settings.
        if (intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false)) return
        openJob?.cancel()      // a newer open replaces one that is still being looked up
        // A fresh open starts from the phone's own brightness — not from whatever the previous video was dimmed to.
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        vm.resetDisplayToPhoneLevel()
        handleIntent(intent)
        applyLaunchMode(intent)
        beginOpenIfRequested(intent)
    }

    /** A video tapped in a list brings its URI and title along: the screen shows them and a spinner while the queue is still being prepared. */
    private fun beginOpenIfRequested(intent: Intent?) {
        val uri = intent?.getStringExtra(EXTRA_OPEN_URI) ?: return
        vm.beginOpen(uri, intent.getStringExtra(EXTRA_OPEN_TITLE))
    }

    /**
     * The Resume and Open buttons reopen the player in the mode you used last (audio or video, remembered by the ViewModel).
     * Tapping a particular video in a list always plays it as video; "Open with" (handled above) decides by file type.
     */
    private fun applyLaunchMode(intent: Intent?) {
        if (intent == null || intent.action == Intent.ACTION_VIEW) return
        if (intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false)) return      // keep whichever mode the player was left in
        if (!intent.getBooleanExtra(EXTRA_RESTORE_LAST_MODE, false)) vm.setAudioMode(false)
    }

    /** "Open with DHVON" from a file manager / browser download. */
    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        val uri = data.toString()
        // First guess from what the sender told us (no I/O), so the first frame already shows the right mode; the exact answer follows below.
        SupportedMediaFormats.classify(data.lastPathSegment.orEmpty(), intent.type)?.let { vm.setAudioMode(it == MediaKind.AUDIO) }
        vm.beginOpen(uri)
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            // Provider queries can be slow (document providers, network-backed storage), so they never run on the main thread.
            val (name, mime) = withContext(Dispatchers.IO) {
                val n = runCatching {
                    contentResolver.query(data, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull() ?: data.lastPathSegment ?: "Video"
                n to runCatching { contentResolver.getType(data) }.getOrNull()
            }
            // Audio opened from a file manager gets the audio-mode screen; a video resets it (the activity is single-task).
            val isAudio = SupportedMediaFormats.classify(name, mime) == MediaKind.AUDIO
            vm.setAudioMode(isAudio)
            playback.playExternal(uri, name.substringBeforeLast('.'), isVideo = !isAudio)
            playback.markPlayed(uri)     // an externally opened file never keeps a NEW badge
        }
    }

    // ---------------------------------------------------------------- lifecycle: PiP + background audio

    override fun onStart() {
        super.onStart()
        holder.setVideoEnabled(!vm.audioMode.value)   // audio mode keeps the video renderer asleep
        applyImmersive()
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        when {
            isInPictureInPictureMode -> holder.player.pause()                 // the PiP window was dismissed
            vm.audioMode.value || settings.backgroundPlay -> holder.setVideoEnabled(false)   // audio carries on, video renderer sleeps
            else -> holder.player.pause()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (settings.autoPip && holder.player.isPlaying && !isInPictureInPictureMode && !vm.audioMode.value) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    private fun applyImmersive() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ---------------------------------------------------------------- PlayerHost

    override fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        if (b >= 0f) return b
        // No window override yet → this is the phone's own brightness setting (0–255).
        return runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f).coerceIn(0.01f, 1f)
    }

    override fun setBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value.coerceIn(0.01f, 1f) }
    }

    override fun toggleOrientation() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    override fun lockOrientationFor(width: Int, height: Int) {
        requestedOrientation = if (width >= height) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    override fun enterPip() {
        if (vm.audioMode.value) return
        val size = holder.player.videoSize
        val ratio = if (size.width > 0 && size.height > 0) (size.width.toFloat() / size.height).coerceIn(0.42f, 2.39f) else 16f / 9f
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000)).build())
        }
    }

    /** Every on-screen exit (top-bar arrow, audio-mode close, the error card's Close) arrives here via [PlayerHost]; system Back arrives via [backCallback]. */
    override fun finishPlayer() { leavePlayer() }

    // ---------------------------------------------------------------- leaving the player

    /**
     * True when nothing of DHVON sits beneath this activity, so a plain finish() would drop the user on the launcher or the previous app:
     * the player was opened from the media notification, the Quick Settings media card, the lock screen or a widget after DHVON's own
     * screens were gone (task swiped away while the playback service lived on, process recreated, ...).
     * An "Open with" from a file manager is the exception — its Back is supposed to return to the file manager, so plain finish() stays.
     * [getIntent] is replaced by every onNewIntent, so a notification tap that later brings an "Open with" player forward counts as app entry.
     */
    private fun needsParentRebuild(): Boolean = isTaskRoot && intent?.action != Intent.ACTION_VIEW

    private fun refreshBackCallback() { backCallback.isEnabled = needsParentRebuild() }

    /**
     * Leaves the player. When [needsParentRebuild], MainActivity is first started as the new ROOT of the task (NEW_TASK | CLEAR_TASK also
     * finishes this activity), flagged so its navigation stack becomes Home → the playlist / folder the queue came from. Playback keeps going.
     */
    private fun leavePlayer() {
        if (needsParentRebuild()) {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra(MainActivity.EXTRA_RESTORE_BROWSE, true)
            )
        }
        finish()
    }

    companion object {
        /** Set by the Resume / Open buttons: reopen in the mode (audio or video) you used last. */
        const val EXTRA_RESTORE_LAST_MODE = "dhvon.restore_last_mode"

        /** Set by the media notification: bring the player back exactly as it was (mode, file, position) — never restart it. */
        const val EXTRA_FROM_NOTIFICATION = "dhvon.from_notification"

        /** Set when a video is tapped in a list: its URI and title, so the screen can show a spinner and the right title at once. */
        const val EXTRA_OPEN_URI = "dhvon.open_uri"
        const val EXTRA_OPEN_TITLE = "dhvon.open_title"
    }
}
