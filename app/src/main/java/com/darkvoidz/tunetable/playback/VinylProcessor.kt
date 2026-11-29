package com.darkvoidz.tunetable.playback

import com.darkvoidz.tunetable.playback.audio.AudioBlock
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Vinyl sound, and its Lo-fi preset: what a record (or an old tape) does to a
 * song, laid over it as it plays.
 *
 *  - **Warmth** rounds off the highs and adds a gentle saturation.
 *  - **Muffle** rolls the top off much further, like a tape or a far room.
 *  - **Wobble** drifts the pitch very slightly, as a platter's speed does.
 *  - **Reverb** puts the song in a big soft room — the "slowed + reverb"
 *    sound. A Freeverb-style reverb: eight damped feedback combs in
 *    parallel and four all-passes in series per channel, the right
 *    channel's tunings spread a little from the left's for width.
 *  - **Grit** coarsens it, like an old sampler.
 *  - **Crackle** adds dust, pops and a little hiss in the quiet parts.
 *
 * Every amount is read from [VinylSound] each block, so a slider moves the
 * sound at once. With the effect off it returns before touching a sample,
 * like every other stage in the chain.
 */
class VinylProcessor {

    private var sampleRate = 44_100
    private var channels = 2

    // Filters, per channel.
    private var warmState = FloatArray(2)
    private var muffleA = FloatArray(2)
    private var muffleB = FloatArray(2)

    // Wobble: a short modulated delay line.
    private var wobbleBuf = FloatArray(0)
    private var wobbleWrite = 0
    private var wobblePhase = 0.0
    private var flutterPhase = 0.0

    // Reverb: per channel, eight combs and four all-passes.
    private var combs: Array<Array<FloatArray>> = emptyArray()
    private var combIndex: Array<IntArray> = emptyArray()
    private var combFilter: Array<FloatArray> = emptyArray()
    private var allpasses: Array<Array<FloatArray>> = emptyArray()
    private var allpassIndex: Array<IntArray> = emptyArray()
    // A short pre-delay before the room answers, as a real one does.
    private var preDelay: Array<FloatArray> = emptyArray()
    private var preIndex = 0

    // Grit: sample-and-hold.
    private var holdCounter = 0
    private var held = FloatArray(2)

    // Crackle.
    private var rng = 0x2545F491
    private var popLevel = 0f
    private var popDecay = 0f
    private var hissState = 0f

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate.coerceAtLeast(8_000)
        this.channels = channelCount.coerceIn(1, 8)
        warmState = FloatArray(channels)
        muffleA = FloatArray(channels)
        muffleB = FloatArray(channels)
        held = FloatArray(channels)
        // 30 ms of wobble room.
        wobbleBuf = FloatArray((this.sampleRate * 0.03).toInt() * channels)
        // Freeverb's tunings, written for 44.1 kHz and scaled to the rate in use.
        val scale = this.sampleRate / 44_100.0
        combs = Array(channels) { c ->
            Array(COMB_TUNING.size) { i -> FloatArray(((COMB_TUNING[i] + c * STEREO_SPREAD) * scale).toInt().coerceAtLeast(1)) }
        }
        combIndex = Array(channels) { IntArray(COMB_TUNING.size) }
        combFilter = Array(channels) { FloatArray(COMB_TUNING.size) }
        allpasses = Array(channels) { c ->
            Array(ALLPASS_TUNING.size) { i -> FloatArray(((ALLPASS_TUNING[i] + c * STEREO_SPREAD) * scale).toInt().coerceAtLeast(1)) }
        }
        allpassIndex = Array(channels) { IntArray(ALLPASS_TUNING.size) }
        preDelay = Array(channels) { FloatArray((this.sampleRate * 0.025).toInt().coerceAtLeast(1)) }
        flush()
    }

    fun flush() {
        warmState.fill(0f); muffleA.fill(0f); muffleB.fill(0f); held.fill(0f)
        wobbleBuf.fill(0f)
        combs.forEach { ch -> ch.forEach { it.fill(0f) } }
        combIndex.forEach { it.fill(0) }
        combFilter.forEach { it.fill(0f) }
        allpasses.forEach { ch -> ch.forEach { it.fill(0f) } }
        allpassIndex.forEach { it.fill(0) }
        preDelay.forEach { it.fill(0f) }
        wobbleWrite = 0; preIndex = 0; holdCounter = 0
        popLevel = 0f; hissState = 0f
    }

    fun reset() = flush()

    /** Whether the last block went through the effect; see [process]. */
    private var wasRunning = false

    fun process(block: AudioBlock) {
        if (!VinylSound.enabled) {
            wasRunning = false
            return
        }
        if (block.frameCount == 0) return
        // Switched back on: start from silence, not from the echo and wobble
        // of whatever was playing the last time it ran.
        if (!wasRunning) {
            flush()
            wasRunning = true
        }
        if (block.channelCount != channels || wobbleBuf.isEmpty() || combs.isEmpty()) configure(sampleRate, block.channelCount)

        val warmth = VinylSound.warmth
        val muffle = VinylSound.muffle
        val wobble = VinylSound.wobble
        val echo = VinylSound.echo
        val grit = VinylSound.grit
        val crackle = VinylSound.crackle

        val sr = sampleRate.toFloat()
        // One-pole low-pass coefficients from a cutoff in Hz.
        fun coeff(cutoff: Float) = (1f - exp(-2f * PI.toFloat() * cutoff / sr)).coerceIn(0.001f, 1f)
        val warmCoeff = coeff(18_000f - warmth * 10_000f)
        // Muffle's cutoff falls fast at first and then slowly: 0.5 is about
        // 7 kHz (a soft, lo-fi top), 1 is 1.5 kHz (a far-off room).
        val muffleCut = 18_500f * Math.pow((1.0 - muffle).toDouble(), 1.8).toFloat() + 1_500f
        val muffleCoeff = coeff(muffleCut)
        val drive = 1f + warmth * 1.2f
        val driveNorm = 1f / tanh(drive)

        // Wobble: a slow drift with a faint faster flutter, as delay in samples.
        val wobbleFrames = wobbleBuf.size / channels
        val wobbleDepth = wobble * (wobbleFrames * 0.35f)
        val wobbleStep = 2.0 * PI * 0.55 / sr
        val flutterStep = 2.0 * PI * 6.0 / sr

        // Reverb: a bigger, longer room as it goes up — comb feedback 0.84
        // to 0.97, which is a tail (RT60) of about 1.3 s at a touch, 2.5 s
        // at Lo-fi's 0.65 and over 6 s at full — darker as it grows,
        // wetter, and the dry song stepping back a little to make room.
        val roomFeedback = 0.84f + echo * 0.13f
        val damp = 0.20f + echo * 0.25f
        val wet = echo * 0.75f
        val dry = 1f - echo * 0.30f

        val holdEvery = 1 + (grit * 4f).toInt()
        val levels = if (grit > 0.01f) Math.pow(2.0, (16 - grit * 9).toDouble()).toFloat() else 0f

        val popChance = (crackle * crackle * 0.00035f * 44_100f / sr)
        val hissGain = crackle * 0.0045f
        popDecay = exp(-1f / (sr * 0.0015f))

        val s = block.samples
        val frames = block.frameCount
        for (f in 0 until frames) {
            val base = f * channels

            // Crackle: one shared pop and hiss for both channels.
            var noise = 0f
            if (crackle > 0f) {
                if (nextFloat() < popChance) popLevel = (0.08f + nextFloat() * 0.25f) * crackle * (if (nextFloat() < 0.5f) -1f else 1f)
                hissState += 0.25f * ((nextFloat() * 2f - 1f) - hissState)
                noise = popLevel + hissState * hissGain
                popLevel *= popDecay
            }

            // Wobble's read position for this frame.
            var readFrames = 0f
            if (wobble > 0f) {
                wobblePhase += wobbleStep; flutterPhase += flutterStep
                if (wobblePhase > 2 * PI) wobblePhase -= 2 * PI
                if (flutterPhase > 2 * PI) flutterPhase -= 2 * PI
                readFrames = wobbleDepth * (0.5f + 0.5f * sin(wobblePhase).toFloat()) +
                    wobbleDepth * 0.08f * sin(flutterPhase).toFloat() + 1f
            }

            holdCounter++
            val takeNew = holdCounter >= holdEvery
            if (takeNew) holdCounter = 0

            for (c in 0 until channels) {
                var x = s[base + c]

                // Wobble.
                if (wobble > 0f) {
                    wobbleBuf[wobbleWrite * channels + c] = x
                    var rp = wobbleWrite - readFrames
                    while (rp < 0f) rp += wobbleFrames
                    val i0 = floor(rp).toInt() % wobbleFrames
                    val i1 = (i0 + 1) % wobbleFrames
                    val frac = rp - floor(rp)
                    x = wobbleBuf[i0 * channels + c] * (1f - frac) + wobbleBuf[i1 * channels + c] * frac
                }

                // Warmth: low-pass plus a soft saturation.
                if (warmth > 0f) {
                    warmState[c] += warmCoeff * (x - warmState[c])
                    x = tanh(warmState[c] * drive) * driveNorm
                }

                // Muffle: two more poles off the top.
                if (muffle > 0f) {
                    muffleA[c] += muffleCoeff * (x - muffleA[c])
                    muffleB[c] += muffleCoeff * (muffleA[c] - muffleB[c])
                    x = muffleB[c]
                }

                // Grit: hold samples and coarsen them.
                if (grit > 0.01f) {
                    if (takeNew) held[c] = (Math.round(x * levels) / levels)
                    x = held[c]
                }

                // Reverb.
                if (echo > 0f) {
                    val pre = preDelay[c]
                    val input = pre[preIndex] * REVERB_INPUT_GAIN
                    pre[preIndex] = x
                    var out = 0f
                    val chCombs = combs[c]
                    val chIdx = combIndex[c]
                    val chFilt = combFilter[c]
                    for (i in chCombs.indices) {
                        val buf = chCombs[i]
                        val y = buf[chIdx[i]]
                        chFilt[i] = y * (1f - damp) + chFilt[i] * damp
                        buf[chIdx[i]] = input + chFilt[i] * roomFeedback
                        chIdx[i] = (chIdx[i] + 1) % buf.size
                        out += y
                    }
                    val chAp = allpasses[c]
                    val apIdx = allpassIndex[c]
                    for (i in chAp.indices) {
                        val buf = chAp[i]
                        val b = buf[apIdx[i]]
                        val o = -out + b
                        buf[apIdx[i]] = out + b * 0.5f
                        apIdx[i] = (apIdx[i] + 1) % buf.size
                        out = o
                    }
                    x = x * dry + out * wet
                }

                s[base + c] = x + noise
            }
            if (wobble > 0f) wobbleWrite = (wobbleWrite + 1) % wobbleFrames
            if (echo > 0f) preIndex = (preIndex + 1) % preDelay[0].size
        }
    }

    private companion object {
        // Freeverb's comb and all-pass lengths at 44.1 kHz, and its stereo spread.
        val COMB_TUNING = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val ALLPASS_TUNING = intArrayOf(556, 441, 341, 225)
        const val STEREO_SPREAD = 23
        // Eight combs summed: scaled in so the room sits level with the song.
        const val REVERB_INPUT_GAIN = 0.015f * 2f
    }

    /** A fast pseudo-random number in [0, 1). */
    private fun nextFloat(): Float {
        var x = rng
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        rng = x
        return (x ushr 8) * (1f / (1 shl 24))
    }
}

/**
 * What [VinylProcessor] plays with, written by the settings and read on the
 * audio thread. Amounts are 0 to 1.
 */
object VinylSound {
    @Volatile var enabled = false
    @Volatile var crackle = 0f
    @Volatile var warmth = 0f
    @Volatile var wobble = 0f
    @Volatile var muffle = 0f
    @Volatile var echo = 0f
    @Volatile var grit = 0f
}
