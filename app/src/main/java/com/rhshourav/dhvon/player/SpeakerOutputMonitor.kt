// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides when Loud Mode may actually run. The user's switch ([userLoudModeEnabled]) only counts while sound goes to the phone's own speaker:
 * as soon as a wired headset / headphones, a USB DAC or headset, Bluetooth or LE Audio output (or a hearing aid) is connected,
 * the overdrive is switched off so its gain can never reach earphones, and it comes back by itself when that output is unplugged
 * (if the switch is still on). The button in the players is shown only while [isExternalAudioConnected] is false.
 *
 * The switch is for the session only, like Lo-Fi mode: a new launch always starts with Loud Mode off. Needs no permission.
 * Started by [AudioEffectsController.start]; [stop] is there for completeness (it lives as long as the process, like the effects).
 */
@UnstableApi
@Singleton
class SpeakerOutputMonitor @Inject constructor(
    @ApplicationContext context: Context,
    private val overdriveProcessor: OverdriveLoudnessProcessor,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var started = false

    private val _userLoudModeEnabled = MutableStateFlow(false)
    val userLoudModeEnabled: StateFlow<Boolean> = _userLoudModeEnabled.asStateFlow()

    private val _isExternalAudioConnected = MutableStateFlow(false)
    val isExternalAudioConnected: StateFlow<Boolean> = _isExternalAudioConnected.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { refreshOutputState() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { refreshOutputState() }
    }

    /** Idempotent. */
    fun start() {
        if (started) return
        started = true
        refreshOutputState()
        runCatching { audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper())) }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
    }

    fun setLoudModeEnabled(enabled: Boolean) {
        _userLoudModeEnabled.value = enabled
        syncProcessorState()
    }

    private fun refreshOutputState() {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
        _isExternalAudioConnected.value = outputs.any { isExternalOutputDevice(it.type) }
        syncProcessorState()
    }

    private fun syncProcessorState() {
        overdriveProcessor.enabled = _userLoudModeEnabled.value && !_isExternalAudioConnected.value
    }

    private fun isExternalOutputDevice(type: Int): Boolean {
        val legacyExternal = type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        // A hearing aid is an earphone too: overdrive must never reach it.
        val hearingAid = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID
        val bleExternal = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        return legacyExternal || hearingAid || bleExternal
    }
}
