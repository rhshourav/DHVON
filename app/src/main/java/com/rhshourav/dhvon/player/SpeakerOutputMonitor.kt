// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.rhshourav.dhvon.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides when Loud Mode may be offered, and when it has to stop.
 *
 * The Loud control is eligible only while BOTH hold, at the same moment:
 *  1. **Speaker only** — media audio goes to the phone's own built-in speaker. Any connected wired headset / headphones / line out, USB DAC /
 *     headset / accessory (also an active [UsbDacManager] session), Bluetooth (A2DP, SCO, LE Audio, hearing aid), HDMI or dock output vetoes it,
 *     and on Android 13+ Android's own routing answer ([resolveActiveRoute]) must be the speaker too, which also rules out casting / mirroring.
 *  2. **Full volume** — the media stream ([AudioManager.STREAM_MUSIC]) is at its maximum.
 *
 * [isLoudControlEligible] is what the players show or hide the Loud button with.
 *
 * **Auto-disengage.** The moment either condition stops holding (Volume Down, headphones / earbuds / a DAC connecting, ...) the user's switch
 * is cleared and the overdrive processor is silenced — before the button is even hidden. Loud never stays armed behind a hidden button and
 * never comes back by itself: when the conditions return the button reappears **off**, and the user has to switch it on again.
 *
 * Volume is followed through the system's `VOLUME_CHANGED_ACTION` broadcast (registered in [start], removed in [stop]; no permission needed)
 * and re-read by [refresh] when a screen comes back to the front. Because that broadcast is not part of the public SDK and some ROMs skip it,
 * a small watchdog re-checks every [WATCHDOG_MS] ms for as long as Loud is actually switched on, so the safety rule never depends on it alone.
 *
 * The switch is for the session only, like Lo-Fi mode: a new launch always starts with Loud Mode off.
 * Started by [AudioEffectsController.start]; [stop] is there for completeness (it lives as long as the process, like the effects).
 */
@UnstableApi
@Singleton
class SpeakerOutputMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val overdriveProcessor: OverdriveLoudnessProcessor,
    /** Its diagnostics tell when a USB DAC session is active, which always keeps Loud away. */
    private val usbDac: UsbDacManager,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var started = false
    private var usbWatch: Job? = null
    private var watchdog: Job? = null

    private val _userLoudModeEnabled = MutableStateFlow(false)
    /** The user's Loud switch. Cleared automatically whenever [isLoudControlEligible] turns false. */
    val userLoudModeEnabled: StateFlow<Boolean> = _userLoudModeEnabled.asStateFlow()

    private val _isExternalAudioConnected = MutableStateFlow(false)
    /** Some output other than the phone speaker is connected (headset, USB, Bluetooth, HDMI, ...). */
    val isExternalAudioConnected: StateFlow<Boolean> = _isExternalAudioConnected.asStateFlow()

    private val _isLoudControlEligible = MutableStateFlow(false)
    /** True only while audio goes to the built-in speaker alone AND the media volume is at maximum. Drives the visibility of every Loud button. */
    val isLoudControlEligible: StateFlow<Boolean> = _isLoudControlEligible.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { onOutputsChanged() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { onOutputsChanged() }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        // Every stream's change lands here; re-reading is two cheap calls, so there is no need to look at which stream it was.
        override fun onReceive(context: Context?, intent: Intent?) { syncState() }
    }

    private val settleResync = Runnable { syncState() }

    /** Idempotent. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        runCatching { audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler) }
        runCatching {
            ContextCompat.registerReceiver(context, volumeReceiver, IntentFilter(VOLUME_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        usbWatch = scope.launch { usbDac.diagnostics.map { it.isUsbConnected }.distinctUntilChanged().collect { syncState() } }
        syncState()
    }

    /** Stops listening and disarms Loud Mode: nothing keeps watching, so nothing may stay boosted. */
    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { context.unregisterReceiver(volumeReceiver) }
        mainHandler.removeCallbacks(settleResync)
        usbWatch?.cancel(); usbWatch = null
        watchdog?.cancel(); watchdog = null
        overdriveProcessor.enabled = false
        _userLoudModeEnabled.value = false
        _isLoudControlEligible.value = false
    }

    /**
     * Re-reads the route and the volume right now. Screens call it each time they return to the foreground (volume keys pressed in another app,
     * a device plugged in meanwhile). Starts the monitor first if nothing has started it yet.
     */
    fun refresh() { if (!started) start() else syncState() }

    /**
     * The Loud button. Turning it OFF always works; turning it ON is accepted only while the control is eligible *right now* (the state is
     * re-read first, never trusted from cache), so a stale or late tap can never arm the overdrive at the wrong volume or on the wrong output.
     */
    @Synchronized
    fun setLoudModeEnabled(enabled: Boolean) {
        syncState()
        if (enabled && !_isLoudControlEligible.value) return
        _userLoudModeEnabled.value = enabled
        syncState()
    }

    // ------------------------------------------------------------------ evaluation

    /** Connected devices change first; Android settles which one media really uses a moment later (see AudioEffectsController), so look again. */
    private fun onOutputsChanged() {
        syncState()
        mainHandler.removeCallbacks(settleResync)
        mainHandler.postDelayed(settleResync, ROUTE_SETTLE_MS)
    }

    /**
     * The one place eligibility is computed and the safety rule is enforced. Order matters: the audio-thread flag goes first, so the overdrive
     * is already quiet when the UI learns that the button has to go.
     */
    @Synchronized
    private fun syncState() {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink } }.getOrDefault(emptyList())
        val usbSession = usbDac.diagnostics.value.isUsbConnected
        val external = usbSession || outputs.any { isExternalOutputDevice(it.type) }
        val eligible = !external && isRoutedToBuiltInSpeaker(outputs) && isMusicVolumeAtMax()
        val loudActive = _userLoudModeEnabled.value && eligible

        overdriveProcessor.enabled = loudActive
        _isExternalAudioConnected.value = external
        _isLoudControlEligible.value = eligible
        _userLoudModeEnabled.value = loudActive      // auto-disengage: an ineligible control can't keep Loud switched on
        updateWatchdog(loudActive)
    }

    /** Only runs while Loud is actually on: a Volume Down is then noticed even where the volume broadcast never arrives. */
    private fun updateWatchdog(loudActive: Boolean) {
        if (!loudActive) {
            watchdog?.cancel(); watchdog = null
            return
        }
        if (watchdog?.isActive == true) return
        watchdog = scope.launch { while (isActive) { delay(WATCHDOG_MS); syncState() } }
    }

    private fun isMusicVolumeAtMax(): Boolean = runCatching {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        max > 0 && audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) >= max
    }.getOrDefault(false)

    /**
     * A built-in speaker has to be present, and Android's own answer for where media goes (Android 13+: `getAudioDevicesForAttributes`;
     * before that the connected devices are all there is) must be that speaker or nothing specific. A route to the earpiece, a remote submix
     * (casting / mirroring) or anything else is not "speaker only".
     */
    private fun isRoutedToBuiltInSpeaker(outputs: List<AudioDeviceInfo>): Boolean {
        if (outputs.none { isBuiltInSpeaker(it.type) }) return false
        val routed = resolveActiveRoute(audioManager)
        return routed == null || isBuiltInSpeaker(routed.type)
    }

    private fun isBuiltInSpeaker(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE)

    /** Everything that is not the phone's own speaker: if one of these is connected, nothing overdriven may be offered. */
    private fun isExternalOutputDevice(type: Int): Boolean {
        val wiredOrUsb = type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_LINE_ANALOG ||
            type == AudioDeviceInfo.TYPE_LINE_DIGITAL ||
            type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        val bluetoothClassic = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        val displayOrDock = type == AudioDeviceInfo.TYPE_HDMI ||
            type == AudioDeviceInfo.TYPE_HDMI_ARC ||
            type == TYPE_HDMI_EARC ||
            type == AudioDeviceInfo.TYPE_DOCK ||
            type == AudioDeviceInfo.TYPE_AUX_LINE
        // A hearing aid is an earphone too: overdrive must never reach it.
        val hearingAid = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID
        val leAudio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER || type == TYPE_BLE_BROADCAST)
        return wiredOrUsb || bluetoothClassic || displayOrDock || hearingAid || leAudio
    }

    private companion object {
        /** Not part of the public SDK (AudioManager.VOLUME_CHANGED_ACTION is @hide); a protected system broadcast every major ROM sends. */
        const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        /** Android needs about this long after a device change before it reports the new media route (AudioEffectsController waits the same). */
        const val ROUTE_SETTLE_MS = 600L
        const val WATCHDOG_MS = 500L
        // AudioDeviceInfo type ids written out, so nothing here depends on which SDK level introduced the named constant.
        const val TYPE_HDMI_EARC = 29
        const val TYPE_BLE_BROADCAST = 30
    }
}