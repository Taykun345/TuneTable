package com.darkvoidz.tunetable

import com.darkvoidz.tunetable.playback.VinylProcessor
import com.darkvoidz.tunetable.playback.VinylSound
import com.darkvoidz.tunetable.playback.audio.AudioBlock
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VinylProcessorTest {

    @After
    fun off() {
        VinylSound.enabled = false
    }

    private fun sineBlock(frames: Int): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        block.setFrameCount(frames)
        for (f in 0 until frames) {
            val v = 0.5f * sin(2 * PI * 440 * f / 44_100).toFloat()
            block.samples[f * 2] = v
            block.samples[f * 2 + 1] = v
        }
        return block
    }

    @Test
    fun offLeavesTheSoundUntouched() {
        VinylSound.enabled = false
        val processor = VinylProcessor().apply { configure(44_100, 2) }
        val block = sineBlock(4096)
        val before = block.samples.copyOf()
        processor.process(block)
        assertArrayEquals(before, block.samples, 0f)
    }

    @Test
    fun lofiAtFullStrengthStaysFiniteAndBounded() {
        VinylSound.apply {
            enabled = true; crackle = 1f; warmth = 1f; wobble = 1f; muffle = 1f; echo = 1f; grit = 1f
        }
        val processor = VinylProcessor().apply { configure(44_100, 2) }
        // Several seconds, so the echo's feedback has time to build if it were going to run away.
        repeat(60) {
            val block = sineBlock(4096)
            processor.process(block)
            for (i in 0 until block.frameCount * 2) {
                val x = block.samples[i]
                assertTrue("sample is not a number", x.isFinite())
                assertTrue("sample ran away: $x", abs(x) < 4f)
            }
        }
    }
}
