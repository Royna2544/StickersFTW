package com.royna.stickersftw.conversion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundPcmTest {
    private fun tone(rate: Int, frequency: Double, seconds: Double = 0.5, amplitude: Double = 12_000.0) =
        ShortArray((rate * seconds).toInt()) {
            (amplitude * sin(2 * PI * frequency * it / rate)).toInt().toShort()
        }

    /** Root mean square, away from the edges where the kernel runs off the
     * end of the recording. */
    private fun ShortArray.level(margin: Int = 2_000): Double {
        val middle = slice(margin until size - margin)
        return sqrt(middle.sumOf { it.toDouble() * it } / middle.size)
    }

    @Test
    fun durationSurvivesEveryCommonRate() {
        for (rate in listOf(8_000, 11_025, 16_000, 22_050, 24_000, 32_000, 44_100, 88_200, 96_000)) {
            val output = SoundPcm.resampleToTarget(tone(rate, 300.0, seconds = 1.0), rate)
            assertEquals("rate $rate", SoundPcm.TARGET_RATE, output.size)
        }
    }

    @Test
    fun aToneComesOutAsTheSameTone() {
        for (rate in listOf(8_000, 22_050, 44_100, 96_000)) {
            val output = SoundPcm.resampleToTarget(tone(rate, 1_000.0), rate)
            val expected = tone(SoundPcm.TARGET_RATE, 1_000.0)
            val worst = (2_000 until output.size - 2_000).maxOf { abs(output[it] - expected[it]) }
            // 12 of 12,000 is -60 dB, inaudible under the tone it rides on.
            assertTrue("rate $rate was off by $worst", worst <= 12)
        }
    }

    /** 30 kHz is inaudible at 96 kHz but would alias to a loud 18 kHz whine
     * if every other sample were simply dropped. */
    @Test
    fun downsamplingRemovesWhatTheTargetRateCannotHold() {
        val output = SoundPcm.resampleToTarget(tone(96_000, 30_000.0), 96_000)

        assertTrue("leaked at ${output.level()}", output.level() < 12.0)
    }

    @Test
    fun aSteadyLevelStaysSteady() {
        val output = SoundPcm.resampleToTarget(ShortArray(44_100) { 10_000 }, 44_100)

        assertTrue(output.slice(2_000 until output.size - 2_000).all { abs(it - 10_000) <= 1 })
    }

    @Test
    fun fullScaleInputClampsInsteadOfWrapping() {
        // A square wave overshoots once it is bandlimited.
        val square = ShortArray(44_100) { if (it / 50 % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        val output = SoundPcm.resampleToTarget(square, 44_100)

        for (index in 1 until output.size) {
            val jumped = abs(output[index] - output[index - 1])
            assertTrue("wrapped at $index", jumped < 60_000)
        }
    }

    @Test
    fun audioAlreadyAtTheTargetRateIsNotTouched() {
        val source = tone(SoundPcm.TARGET_RATE, 440.0)

        assertSame(source, SoundPcm.resampleToTarget(source, SoundPcm.TARGET_RATE))
    }

    @Test
    fun anUnusualRateStillWorks() {
        // Shares almost no factor with 48,000, so nearly every output sample
        // has a kernel of its own.
        val output = SoundPcm.resampleToTarget(tone(44_056, 1_000.0), 44_056)

        assertEquals(12_000 / sqrt(2.0), output.level(), 20.0)
    }

    @Test
    fun onlyTheEdgesThatWereCutAreFaded() {
        val rate = 48_000
        val whole = ShortArray(rate) { 1_000 }
        SoundPcm.fadeCutEdges(whole, rate, cutStart = false, cutEnd = false)
        assertArrayEquals(ShortArray(rate) { 1_000 }, whole)

        val cut = ShortArray(rate) { 1_000 }
        SoundPcm.fadeCutEdges(cut, rate, cutStart = false, cutEnd = true)
        assertEquals(1_000, cut.first().toInt())
        assertEquals(0, cut.last().toInt())
        assertEquals(1_000, cut[rate - 480 - 1].toInt())
    }

    @Test
    fun aVeryShortSoundCanStillBeFaded() {
        SoundPcm.fadeCutEdges(ShortArray(1) { 5 }, 48_000, cutStart = true, cutEnd = true)
        SoundPcm.fadeCutEdges(ShortArray(0), 48_000, cutStart = true, cutEnd = true)
    }
}
