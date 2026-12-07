// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * "Loud Mode" for the phone's own speaker: trades dynamic range and clarity for the most perceived volume, for movies in noisy places.
 *
 *  1. 1-pole high-pass at ~150 Hz — a phone speaker can't play the sub-bass anyway, and removing it frees amplifier headroom (and keeps
 *     OEM speaker-protection from turning the hardware volume down).
 *  2. +5.5 dB peaking boost at 2.5 kHz (Q 1.2) — whispered dialogue cuts through background noise.
 *  3. tanh soft clipping, then a hard clamp to the 16-bit range — more RMS energy, and never a wrap-around crackle.
 *
 * Only 16-bit PCM with 1–8 channels goes through it (anything else is left to the rest of the chain). While [enabled] is false every
 * byte is passed through untouched. One singleton is shared by every ExoPlayer instance DHVON builds (see [PlayerHolder]); it is switched
 * by [SpeakerOutputMonitor], which also turns it off whenever headphones, USB or Bluetooth audio are connected.
 */
@UnstableApi
@Singleton
class OverdriveLoudnessProcessor @Inject constructor() : BaseAudioProcessor() {

    private companion object {
        const val MAX_CHANNELS = 8
        const val HIGH_PASS_CUTOFF_HZ = 150f
        const val PRESENCE_FREQ_HZ = 2500f
        const val PRESENCE_GAIN_DB = 5.5f
        const val PRESENCE_Q = 1.2f
    }

    /** Filters start from silence each time Loud Mode is switched on, so stale state from earlier never clicks into the sound. */
    @Volatile var enabled: Boolean = false
        set(value) {
            if (value && !field) resetPending = true
            field = value
        }

    /** Pre-saturation drive (~ +10 dB). */
    @Volatile var driveGain: Float = 3.2f

    @Volatile private var resetPending = false

    // 1-pole high-pass state per channel
    private var hpAlpha = 0.98f
    private val hpPrevIn = FloatArray(MAX_CHANNELS)
    private val hpPrevOut = FloatArray(MAX_CHANNELS)

    // Biquad peaking-EQ coefficients and state per channel
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private val eqX1 = FloatArray(MAX_CHANNELS)
    private val eqX2 = FloatArray(MAX_CHANNELS)
    private val eqY1 = FloatArray(MAX_CHANNELS)
    private val eqY2 = FloatArray(MAX_CHANNELS)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..MAX_CHANNELS) {
            return AudioFormat.NOT_SET           // ExoPlayer then skips this processor instead of failing playback
        }
        val sampleRate = inputAudioFormat.sampleRate.toFloat().coerceAtLeast(8_000f)

        // 150 Hz 1-pole high-pass
        val rc = 1.0f / (2.0f * PI.toFloat() * HIGH_PASS_CUTOFF_HZ)
        hpAlpha = rc / (rc + 1.0f / sampleRate)

        // 2.5 kHz peaking filter (RBJ cookbook), kept below Nyquist on low sample rates
        val a = 10.0.pow(PRESENCE_GAIN_DB / 40.0).toFloat()
        val w0 = 2.0f * PI.toFloat() * minOf(PRESENCE_FREQ_HZ, sampleRate * 0.45f) / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0f * PRESENCE_Q)
        val a0 = 1f + alpha / a
        b0 = (1f + alpha * a) / a0
        b1 = (-2f * cosW0) / a0
        b2 = (1f - alpha * a) / a0
        a1 = (-2f * cosW0) / a0
        a2 = (1f - alpha / a) / a0

        resetFilterStates()
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)

        if (!enabled) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        if (resetPending) {
            resetPending = false
            resetFilterStates()
        }

        val channels = inputAudioFormat.channelCount
        val frames = remaining / (2 * channels)
        val drive = driveGain

        for (frame in 0 until frames) {
            for (ch in 0 until channels) {
                val sample = inputBuffer.short / 32768f

                // 1. high-pass (< 150 Hz out)
                val hp = hpAlpha * (hpPrevOut[ch] + sample - hpPrevIn[ch])
                hpPrevIn[ch] = sample
                hpPrevOut[ch] = hp

                // 2. dialogue presence boost
                val eq = b0 * hp + b1 * eqX1[ch] + b2 * eqX2[ch] - a1 * eqY1[ch] - a2 * eqY2[ch]
                eqX2[ch] = eqX1[ch]
                eqX1[ch] = hp
                eqY2[ch] = eqY1[ch]
                eqY1[ch] = eq

                // 3. soft clip + hard clamp. A non-finite value can't happen with finite input, but if it ever did the filters restart
                //    instead of locking up on NaN; Math.round (unlike roundToInt) returns 0 for NaN rather than throwing.
                if (!eq.isFinite()) {
                    resetFilterStates()
                    out.putShort(0)
                    continue
                }
                val saturated = tanh((eq * drive).toDouble()).toFloat()
                out.putShort(Math.round(saturated * 32767f).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        while (inputBuffer.hasRemaining()) out.put(inputBuffer.get())     // a trailing partial frame (never expected) passes through
        out.flip()
    }

    override fun onFlush(streamMetadata: StreamMetadata) { resetFilterStates() }

    override fun onReset() { resetFilterStates() }

    private fun resetFilterStates() {
        hpPrevIn.fill(0f)
        hpPrevOut.fill(0f)
        eqX1.fill(0f)
        eqX2.fill(0f)
        eqY1.fill(0f)
        eqY2.fill(0f)
    }
}