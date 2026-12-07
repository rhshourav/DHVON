// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val PCM16_TO_FLOAT = 1f / 32_768f
/** Crossfeed low-pass corner: the head shadows mostly the highs, so only the low part of the opposite channel is fed across. */
private const val CROSSFEED_CUTOFF_HZ = 700.0
/** Spatializer band splits and acoustic damping corners. */
private const val SPATIAL_SUB_HZ = 160.0
private const val SPATIAL_AIR_HZ = 3_200.0
private const val SPATIAL_HEAD_SHADOW_HZ = 1_800.0
private const val SPATIAL_ROOM_DAMP_HZ = 2_400.0

/** Band energy of the music being played, in dB relative to full scale, refreshed every 400 ms. */
data class SpectralMetrics(
    val lowDb: Float = -30f,
    val midDb: Float = -30f,
    val highDb: Float = -30f,
    val isActiveSignal: Boolean = false,
)

/**
 * DHVON's in-pipeline audio tap. Passes 16-bit and float PCM through bit-for-bit and, on the way, does five jobs:
 *  1. **Audio delay** — a ring-buffer delay line (0–3000 ms) so the soundtrack can be pushed later to fix A/V sync.
 *  2. **Level meter** — [level] is the peak of the buffer being played; it drives the live waveform pulse.
 *  3. **Spectral analyzer** — RMS energy at Low (65 Hz) / Mid (1.2 kHz) / High (8.5 kHz) per 400 ms window, published as
 *     [metrics]; [AudioEffectsController] turns it into the live Post-EQ compensation.
 *  4. **Crossfeed & Signal-Adaptive Spatializer** ([setCrossfeed], [setSpatialSurround]) — stereo Float32 DSP with TPDF dither
 *     back to 16-bit PCM (PCM_FLOAT stays float). When both are off, samples are never re-quantised (bit-exact pass-through).
 *  5. **Bit-perfect bypass** ([bypassForBitPerfect]) — once Android has confirmed bit-perfect USB output the buffers go through
 *     completely untouched: no spatializer, no crossfeed, no delay, no level change (the read-only meters keep running).
 * Any other PCM encoding returns NOT_SET, which makes ExoPlayer skip the processor instead of failing playback.
 * DhvonRenderersFactory keeps DefaultAudioSink's float output OFF: with it on, Media3 skips this processor altogether.
 * One singleton is shared by every ExoPlayer instance DHVON builds (see [PlayerHolder]).
 */
@UnstableApi
@Singleton
class DhvonAudioProcessor @Inject constructor() : BaseAudioProcessor() {

    @Volatile var delayMs: Int = 0
        set(value) { field = value.coerceIn(0, 3000); resizePending = true }

    /** Peak amplitude of the most recent buffer, 0f..1f. */
    @Volatile var level: Float = 0f
        private set

    /**
     * True only while Android has CONFIRMED bit-perfect USB output (see [UsbDacManager]). The stream is then passed through
     * byte-for-byte so it reaches the HAL unaltered. Switching it re-creates the delay line (silence, like after a seek).
     */
    @Volatile var bypassForBitPerfect: Boolean = false
        set(value) { if (field != value) { field = value; resizePending = true } }

    @Volatile private var crossfeedMix = 0f
    @Volatile private var crossfeedDelayUs = 0
    @Volatile private var cfDirty = true

    @Volatile private var spatialEnabled = false
    @Volatile private var spatialStrength = 600
    @Volatile private var spDirty = true

    /** [mix] 0..0.5 share of the opposite ear (0 = off); [delayUs] interaural delay in microseconds. Stereo 16-bit / float only. */
    fun setCrossfeed(mix: Float, delayUs: Int) {
        val m = mix.coerceIn(0f, 0.5f)
        val d = delayUs.coerceIn(0, 1_000)
        if (m == crossfeedMix && d == crossfeedDelayUs) return
        crossfeedMix = m; crossfeedDelayUs = d
        cfDirty = true
    }

    /**
     * Enables or updates DHVON's signal-adaptive spatializer ([strength] in 0..1000, matching the UI's 0..100% slider).
     * Stereo 16-bit / float only; bypassed automatically when [bypassForBitPerfect] is active.
     */
    fun setSpatialSurround(enabled: Boolean, strength: Int) {
        val s = strength.coerceIn(0, 1_000)
        if (enabled == spatialEnabled && s == spatialStrength) return
        spatialEnabled = enabled
        spatialStrength = s
    }

    private val _metrics = MutableStateFlow(SpectralMetrics())
    val metrics: StateFlow<SpectralMetrics> = _metrics.asStateFlow()

    @Volatile private var resizePending = true
    private var ring = ByteArray(0)
    private var ringPos = 0

    private val lowFilter = BiquadBandpass()
    private val midFilter = BiquadBandpass()
    private val highFilter = BiquadBandpass()
    private var sumLowSq = 0.0
    private var sumMidSq = 0.0
    private var sumHighSq = 0.0
    private var sampleCounter = 0

    // crossfeed state (playback thread only)
    private var cfActive = false
    private var cfRingL = FloatArray(0)
    private var cfRingR = FloatArray(0)
    private var cfPos = 0
    private var cfLpL = 0f
    private var cfLpR = 0f
    private var cfK = 0f
    private var cfMix = 0f
    private var cfGain = 1f

    // adaptive spatializer state (playback thread only)
    private var spSupportedFormat = false
    private var spItdRingL = FloatArray(0)
    private var spItdRingR = FloatArray(0)
    private var spItdPos = 0
    private var spEarlyRingL = FloatArray(0)
    private var spEarlyRingR = FloatArray(0)
    private var spEarlyPosL = 0
    private var spEarlyPosR = 0
    private var spMidLow = 0f
    private var spMidBp = 0f
    private var spShadowL = 0f
    private var spShadowR = 0f
    private var spDampL = 0f
    private var spDampR = 0f
    private var spEnvMid = 0f
    private var spEnvSide = 0f
    private var spEnvCore = 0f
    private var spMixSmooth = 0f
    private var spKLow = 0f
    private var spKHigh = 0f
    private var spKShadow = 0f
    private var spKDamp = 0f
    private var spKEnv = 0f
    private var spKSmooth = 0f

    private var scratch: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var rng = 0x2545F491
    private var samplesPerWindow = 19_200

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        resizePending = true
        cfDirty = true
        spDirty = true
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) return AudioProcessor.AudioFormat.NOT_SET
        val sr = inputAudioFormat.sampleRate.toDouble().coerceAtLeast(8_000.0)
        samplesPerWindow = (sr * 0.4).toInt()
        lowFilter.configure(sr, freq = 65.0, q = 1.2)
        midFilter.configure(sr, freq = 1_200.0, q = 1.0)
        highFilter.configure(sr, freq = 8_500.0, q = 1.2)
        resetAccumulators()
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        analyse(inputBuffer)                       // read-only pass over a duplicate; the buffer is untouched
        if (bypassForBitPerfect) {                 // bit-perfect: byte-for-byte to the HAL — no spatial, no crossfeed, no delay
            val passThrough = replaceOutputBuffer(size)
            passThrough.put(inputBuffer)
            passThrough.flip()
            return
        }
        if (resizePending) resize()
        if (cfDirty) rebuildCrossfeed()
        if (spDirty) rebuildSpatializer()
        val spActive = spSupportedFormat && (spatialEnabled || spMixSmooth > 0.0005f)
        val src = if (cfActive || spActive) processStereoDsp(inputBuffer, spActive) else inputBuffer
        val out = replaceOutputBuffer(size)
        if (ring.isEmpty()) {
            out.put(src)
        } else {
            val r = ring
            var pos = ringPos
            while (src.hasRemaining()) {
                val b = src.get()
                out.put(r[pos])
                r[pos] = b
                if (++pos == r.size) pos = 0
            }
            ringPos = pos
        }
        out.flip()
    }

    override fun onQueueEndOfStream() {
        if (bypassForBitPerfect || ring.isEmpty()) return
        // Drain the tail still sitting in the delay line so the last <delay> ms of the track isn't cut off.
        val out = replaceOutputBuffer(ring.size)
        out.put(ring, ringPos, ring.size - ringPos)
        out.put(ring, 0, ringPos)
        out.flip()
        ring.fill(0)
        ringPos = 0
    }

    override fun onFlush(streamMetadata: StreamMetadata) {                       // seek → fresh zero-filled delay line, fresh filter memory
        resizePending = true
        cfDirty = true
        spDirty = true
        lowFilter.reset(); midFilter.reset(); highFilter.reset()
        resetAccumulators()
    }

    override fun onReset() {
        ring = ByteArray(0); ringPos = 0; level = 0f; resizePending = true; cfDirty = true; spDirty = true
        spMixSmooth = 0f
        lowFilter.reset(); midFilter.reset(); highFilter.reset()
        resetAccumulators()
        _metrics.value = SpectralMetrics()
    }

    private fun resize() {
        resizePending = false
        val fmt = this.inputAudioFormat
        val frames = (delayMs.toLong() * fmt.sampleRate / 1000L).toInt()
        ring = ByteArray(frames * fmt.bytesPerFrame)
        ringPos = 0
    }

    // ------------------------------------------------------------------ crossfeed + adaptive spatializer (Float32 math)

    private fun rebuildCrossfeed() {
        cfDirty = false
        val fmt = inputAudioFormat
        val mix = crossfeedMix
        val delayUs = crossfeedDelayUs
        cfActive = mix > 0.001f && fmt.channelCount == 2 &&
            (fmt.encoding == C.ENCODING_PCM_16BIT || fmt.encoding == C.ENCODING_PCM_FLOAT)
        cfPos = 0; cfLpL = 0f; cfLpR = 0f
        if (!cfActive) { cfRingL = FloatArray(0); cfRingR = FloatArray(0); return }
        val sr = fmt.sampleRate.coerceAtLeast(8_000)
        val n = ((delayUs.toLong() * sr + 500_000L) / 1_000_000L).toInt()       // 240 µs ≈ 12 samples at 48 kHz
        cfRingL = FloatArray(n); cfRingR = FloatArray(n)
        cfMix = mix
        cfGain = 1f / (1f + mix)                                                // convex mix: never louder than the input
        cfK = onePoleCoeff(CROSSFEED_CUTOFF_HZ, sr)
    }

    private fun rebuildSpatializer() {
        spDirty = false
        val fmt = inputAudioFormat
        spSupportedFormat = fmt.channelCount == 2 &&
            (fmt.encoding == C.ENCODING_PCM_16BIT || fmt.encoding == C.ENCODING_PCM_FLOAT)
        spItdPos = 0; spEarlyPosL = 0; spEarlyPosR = 0
        spMidLow = 0f; spMidBp = 0f
        spShadowL = 0f; spShadowR = 0f
        spDampL = 0f; spDampR = 0f
        spEnvMid = 0f; spEnvSide = 0f; spEnvCore = 0f
        if (!spSupportedFormat) {
            spItdRingL = FloatArray(0); spItdRingR = FloatArray(0)
            spEarlyRingL = FloatArray(0); spEarlyRingR = FloatArray(0)
            spMixSmooth = 0f
            return
        }
        val sr = fmt.sampleRate.coerceAtLeast(8_000)
        // ~0.42 ms interaural time difference for head-shadowed crosstalk cancellation
        val itdSamples = ((420L * sr + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
        // Asymmetric prime-coprime Haas early reflections (~11.3 ms L, ~17.1 ms R) to avoid comb-filter coloration
        val earlyLenL = (((113L * sr) / 10_000L).toInt().coerceAtLeast(8)) or 1
        var earlyLenR = (((171L * sr) / 10_000L).toInt().coerceAtLeast(12)) or 1
        if (earlyLenR == earlyLenL) earlyLenR += 2

        spItdRingL = FloatArray(itdSamples)
        spItdRingR = FloatArray(itdSamples)
        spEarlyRingL = FloatArray(earlyLenL)
        spEarlyRingR = FloatArray(earlyLenR)

        spKLow = onePoleCoeff(SPATIAL_SUB_HZ, sr)
        spKHigh = onePoleCoeff(SPATIAL_AIR_HZ, sr)
        spKShadow = onePoleCoeff(SPATIAL_HEAD_SHADOW_HZ, sr)
        spKDamp = onePoleCoeff(SPATIAL_ROOM_DAMP_HZ, sr)
        spKEnv = (1.0 - exp(-1.0 / (0.045 * sr))).toFloat()        // ~45 ms RMS correlation window
        spKSmooth = (1.0 - exp(-1.0 / (0.015 * sr))).toFloat()     // ~15 ms click-free parameter glide
    }

    private fun onePoleCoeff(cutoffHz: Double, sampleRate: Int): Float {
        val clamped = min(cutoffHz, sampleRate * 0.45)
        return (1.0 - exp(-2.0 * PI * clamped / sampleRate)).toFloat()
    }

    /**
     * Single-pass Float32 stereo processor running headphone crossfeed and/or signal-adaptive spatial surround.
     * Consumes [input] and returns a same-sized processed buffer (valid until the next call).
     */
    private fun processStereoDsp(input: ByteBuffer, spActive: Boolean): ByteBuffer {
        val size = input.remaining()
        if (scratch.capacity() < size) scratch = ByteBuffer.allocateDirect(size)
        scratch.clear()
        scratch.order(input.order())

        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT

        // Crossfeed locals
        val doCf = cfActive
        val cfRL = cfRingL
        val cfRR = cfRingR
        val cfN = cfRL.size
        var cPos = cfPos
        var cLpL = cfLpL
        var cLpR = cfLpR
        val cK = cfK
        val cMix = cfMix
        val cGain = cfGain

        // Spatializer locals
        val spTarget = if (spActive && spatialEnabled) spatialStrength / 1000f else 0f
        val spItdL = spItdRingL
        val spItdR = spItdRingR
        val spItdN = spItdL.size
        var sItdPos = spItdPos
        val spEarlyL = spEarlyRingL
        val spEarlyR = spEarlyRingR
        val spEarlyNL = spEarlyL.size
        val spEarlyNR = spEarlyR.size
        var sEarlyPosL = spEarlyPosL
        var sEarlyPosR = spEarlyPosR
        var sMidLow = spMidLow
        var sMidBp = spMidBp
        var sShadowL = spShadowL
        var sShadowR = spShadowR
        var sDampL = spDampL
        var sDampR = spDampR
        var sEnvMid = spEnvMid
        var sEnvSide = spEnvSide
        var sEnvCore = spEnvCore
        var sMix = spMixSmooth
        val kLow = spKLow
        val kHigh = spKHigh
        val kShadow = spKShadow
        val kDamp = spKDamp
        val kEnv = spKEnv
        val kSmooth = spKSmooth

        val stepBytes = if (isFloat) 8 else 4
        while (input.remaining() >= stepBytes) {
            var l = if (isFloat) input.getFloat() else input.getShort() * PCM16_TO_FLOAT
            var r = if (isFloat) input.getFloat() else input.getShort() * PCM16_TO_FLOAT

            if (doCf) {
                var dl = l
                var dr = r
                if (cfN > 0) {
                    dl = cfRL[cPos]; dr = cfRR[cPos]
                    cfRL[cPos] = l; cfRR[cPos] = r
                    if (++cPos == cfN) cPos = 0
                }
                cLpL += cK * (dl - cLpL)
                cLpR += cK * (dr - cLpR)
                l = (l + cMix * cLpR) * cGain
                r = (r + cMix * cLpL) * cGain
            }

            if (spActive) {
                sMix += kSmooth * (spTarget - sMix)
                if (sMix > 0.0005f) {
                    val mid = 0.5f * (l + r)
                    val side = 0.5f * (l - r)

                    // 1. Frequency-split Mid: Sub (<160 Hz), Vocal/Core (160 Hz..3.2 kHz), Air (>3.2 kHz)
                    sMidLow += kLow * (mid - sMidLow)
                    sMidBp += kHigh * (mid - sMidBp)
                    val midCore = sMidBp - sMidLow
                    val midAir = mid - sMidBp

                    // 2. Real-time stereo correlation & vocal-anchor tracking
                    sEnvMid += kEnv * (mid * mid - sEnvMid)
                    sEnvSide += kEnv * (side * side - sEnvSide)
                    val corr = (sEnvMid - sEnvSide) / (sEnvMid + sEnvSide + 1e-7f)
                    // Narrow/mono mixes receive stronger spatial expansion (up to 1.35x); already-wide mixes scale down (to 0.30x)
                    val widthAdapt = (0.30f + 0.525f * (corr + 1f)).coerceIn(0.30f, 1.35f)

                    sEnvCore += kEnv * (midCore * midCore - sEnvCore)
                    val vocalRatio = (sEnvCore / (sEnvCore + 2.0f * sEnvSide + 1e-7f)).coerceIn(0f, 1f)
                    val vocalGuard = 1f - 0.35f * vocalRatio

                    val effective = sMix * widthAdapt

                    // 3. Binaural ITD + head-shadowed crosstalk cancellation
                    val itdL = spItdL[sItdPos]
                    val itdR = spItdR[sItdPos]
                    spItdL[sItdPos] = l
                    spItdR[sItdPos] = r
                    if (++sItdPos == spItdN) sItdPos = 0

                    sShadowL += kShadow * (itdL - sShadowL)
                    sShadowR += kShadow * (itdR - sShadowR)
                    val xtalkGain = 0.28f * effective * vocalGuard
                    val binauralSide = 0.5f * xtalkGain * (sShadowL - sShadowR)

                    // 4. Asymmetric Haas early reflections for 3D stage depth
                    val reflL = spEarlyL[sEarlyPosL]
                    val reflR = spEarlyR[sEarlyPosR]
                    spEarlyL[sEarlyPosL] = midCore * 0.45f + midAir * 0.85f + side * 0.65f
                    spEarlyR[sEarlyPosR] = midCore * 0.45f + midAir * 0.85f - side * 0.65f
                    if (++sEarlyPosL == spEarlyNL) sEarlyPosL = 0
                    if (++sEarlyPosR == spEarlyNR) sEarlyPosR = 0

                    sDampL += kDamp * (reflL - sDampL)
                    sDampR += kDamp * (reflR - sDampR)
                    val roomDiff = 0.22f * effective * vocalGuard * (sDampL - sDampR)

                    // 5. Recombine with anchored sub-bass and soft-knee headroom protection
                    val sideGain = 1f + 0.85f * effective * vocalGuard
                    val expandedSide = side * sideGain + binauralSide + roomDiff + midAir * (0.036f * effective)
                    val balancedMid = sMidLow + midCore * (1f + 0.05f * sMix) + midAir * (1f + 0.10f * sMix)

                    l = softLimit(balancedMid + expandedSide)
                    r = softLimit(balancedMid - expandedSide)
                }
            }

            if (isFloat) {
                scratch.putFloat(l)
                scratch.putFloat(r)
            } else {
                scratch.putShort(toPcm16(l))
                scratch.putShort(toPcm16(r))
            }
        }

        while (input.hasRemaining()) scratch.put(input.get())     // trailing partial frame (never expected) passes through
        cfPos = cPos; cfLpL = cLpL; cfLpR = cLpR
        spItdPos = sItdPos; spEarlyPosL = sEarlyPosL; spEarlyPosR = sEarlyPosR
        spMidLow = sMidLow; spMidBp = sMidBp
        spShadowL = sShadowL; spShadowR = sShadowR
        spDampL = sDampL; spDampR = sDampR
        spEnvMid = sEnvMid; spEnvSide = sEnvSide; spEnvCore = sEnvCore
        spMixSmooth = sMix
        scratch.flip()
        return scratch
    }

    /** Linear below 0.85 (-1.4 dBFS), C1-smooth soft-knee compression toward ±1.0 above it. */
    private fun softLimit(x: Float): Float {
        val ax = if (x < 0f) -x else x
        if (ax <= 0.85f) return x
        val excess = ax - 0.85f
        val limited = 0.85f + excess / (1f + excess * 6.666667f)
        return if (x < 0f) -limited else limited
    }

    /** Float32 → PCM_16BIT with TPDF dither: (u1 − u2) / 32768 added before rounding, so the quantisation error is noise, not distortion. */
    private fun toPcm16(x: Float): Short {
        val dither = (nextUnit() - nextUnit()) / 32_768f
        return ((x + dither) * 32_768f).roundToInt().coerceIn(-32_768, 32_767).toShort()
    }

    /** xorshift32 → uniform [0, 1); allocation-free and cheap enough for the audio thread. */
    private fun nextUnit(): Float {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rng = x
        return (x ushr 8) * (1f / 16_777_216f)
    }

    // ------------------------------------------------------------------ analysis

    private fun analyse(input: ByteBuffer) {
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val view = input.duplicate().order(input.order())      // duplicate() resets byte order — restore it
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            val fb = view.asFloatBuffer()
            var peak = 0f
            while (fb.remaining() >= channels) {
                var mono = 0.0
                for (c in 0 until channels) {
                    val s = fb.get().coerceIn(-1f, 1f)
                    val a = if (s < 0f) -s else s
                    if (a > peak) peak = a
                    mono += s
                }
                feed(mono / channels)
            }
            level = peak
        } else {
            val sb = view.asShortBuffer()
            var peak = 0
            while (sb.remaining() >= channels) {
                var mono = 0.0
                for (c in 0 until channels) {
                    val s = sb.get().toInt()
                    val a = if (s < 0) -s else s
                    if (a > peak) peak = a
                    mono += s
                }
                feed(mono / (channels * 32_768.0))
            }
            level = min(1f, peak / 32_768f)
        }
    }

    private fun feed(mono: Double) {
        val l = lowFilter.process(mono)
        val m = midFilter.process(mono)
        val h = highFilter.process(mono)
        sumLowSq += l * l
        sumMidSq += m * m
        sumHighSq += h * h
        if (++sampleCounter >= samplesPerWindow) {
            publishWindowMetrics()
            resetAccumulators()
        }
    }

    private fun publishWindowMetrics() {
        val n = sampleCounter.coerceAtLeast(1).toDouble()
        fun toDb(rms: Double): Float = (20.0 * log10(rms.coerceAtLeast(1e-6))).toFloat()
        val lowDb = toDb(sqrt(sumLowSq / n))
        val midDb = toDb(sqrt(sumMidSq / n))
        val highDb = toDb(sqrt(sumHighSq / n))
        _metrics.value = SpectralMetrics(lowDb, midDb, highDb, isActiveSignal = midDb > -55f || lowDb > -55f)
    }

    private fun resetAccumulators() {
        sumLowSq = 0.0; sumMidSq = 0.0; sumHighSq = 0.0
        sampleCounter = 0
    }

    /** RBJ constant-0-dB-peak band-pass biquad. */
    private class BiquadBandpass {
        private var b0 = 0.0; private var b2 = 0.0
        private var a1 = 0.0; private var a2 = 0.0
        private var x1 = 0.0; private var x2 = 0.0
        private var y1 = 0.0; private var y2 = 0.0

        fun configure(sampleRate: Double, freq: Double, q: Double) {
            val f = min(freq, sampleRate * 0.45)        // stay below Nyquist on low sample rates
            val w0 = 2.0 * PI * f / sampleRate
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = alpha / a0
            b2 = -alpha / a0
            a1 = (-2.0 * cos(w0)) / a0
            a2 = (1.0 - alpha) / a0
            reset()
        }

        fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }

        fun process(x0: Double): Double {
            val y0 = b0 * x0 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x0
            y2 = y1; y1 = y0
            return y0
        }
    }
}