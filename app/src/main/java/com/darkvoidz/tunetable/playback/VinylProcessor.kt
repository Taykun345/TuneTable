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
 *  - **Echo** puts a soft room around the song.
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

    // Echo: two feedback delays per channel, with a damped loop.
    private var echoBufA = FloatArray(0)
    private var echoBufB = FloatArray(0)
    private var echoIndexA = 0
    private var echoIndexB = 0
    private var echoDamp = FloatArray(2)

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
        echoDamp = FloatArray(channels)
        // 30 ms of wobble room; echoes at about 113 ms and 157 ms.
        wobbleBuf = FloatArray((this.sampleRate * 0.03).toInt() * channels)
        echoBufA = FloatArray((this.sampleRate * 0.113).toInt() * channels)
        echoBufB = FloatArray((this.sampleRate * 0.157).toInt() * channels)
        flush()
    }

    fun flush() {
        warmState.fill(0f); muffleA.fill(0f); muffleB.fill(0f); held.fill(0f); echoDamp.fill(0f)
        wobbleBuf.fill(0f); echoBufA.fill(0f); echoBufB.fill(0f)
        wobbleWrite = 0; echoIndexA = 0; echoIndexB = 0; holdCounter = 0
        popLevel = 0f; hissState = 0f
    }

    fun reset() = flush()

    fun process(block: AudioBlock) {
        if (!VinylSound.enabled || block.frameCount == 0) return
        if (block.channelCount != channels || wobbleBuf.isEmpty()) configure(sampleRate, block.channelCount)

        val warmth = VinylSound.warmth
        val muffle = VinylSound.muffle
        val wobble = VinylSound.wobble
        val echo = VinylSound.echo
        val grit = VinylSound.grit
        val crackle = VinylSound.crackle

        val sr = sampleRate.toFloat()
        // One-pole low-pass coefficients from a cutoff in Hz.
        fun coeff(cutoff: Float) = (1f - exp(-2f * PI.toFloat() * cutoff / sr)).coerceIn(0.001f, 1f)
        val warmCoeff = coeff(18_000f - warmth * 11_000f)
        val muffleCoeff = coeff(20_000f - muffle * 17_500f)
        val drive = 1f + warmth * 1.2f
        val driveNorm = 1f / tanh(drive)

        // Wobble: a slow drift with a faint faster flutter, as delay in samples.
        val wobbleFrames = wobbleBuf.size / channels
        val wobbleDepth = wobble * (wobbleFrames * 0.35f)
        val wobbleStep = 2.0 * PI * 0.55 / sr
        val flutterStep = 2.0 * PI * 6.0 / sr

        val echoFramesA = echoBufA.size / channels
        val echoFramesB = echoBufB.size / channels
        val feedback = 0.25f + echo * 0.35f
        val wet = echo * 0.45f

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

                // Echo.
                if (echo > 0f) {
                    val a = echoBufA[echoIndexA * channels + c]
                    val b = echoBufB[echoIndexB * channels + c]
                    echoDamp[c] += 0.35f * ((a + b) * 0.5f - echoDamp[c])
                    val fed = x + echoDamp[c] * feedback
                    echoBufA[echoIndexA * channels + c] = fed
                    echoBufB[echoIndexB * channels + c] = fed
                    x += (a + b) * 0.5f * wet
                }

                s[base + c] = x + noise
            }
            if (wobble > 0f) wobbleWrite = (wobbleWrite + 1) % wobbleFrames
            if (echo > 0f) {
                echoIndexA = (echoIndexA + 1) % echoFramesA
                echoIndexB = (echoIndexB + 1) % echoFramesB
            }
        }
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
