package com.royna.stickersftw.conversion

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Turns whatever a device decoder produced into the one shape the Opus
 * encoder takes: mono, 16-bit, 48 kHz. */
object SoundPcm {
    const val TARGET_RATE = 48_000

    /** Kernel reach on each side, in zero crossings. Sixteen puts the
     * stopband below what 16-bit samples can hold, for a cost that does not
     * register next to decoding the file. */
    private const val ZERO_CROSSINGS = 16

    /** Leaves room for the kernel to roll off before the new Nyquist. */
    private const val PASSBAND = 0.95

    private const val FADE_MS = 10

    /** Bandlimited resampling with a windowed sinc.
     *
     * Not linear interpolation: most music is 44.1 kHz, and interpolating
     * that up to 48 leaves audible images of the top octave, while taking 96
     * down to 48 that way folds everything above 24 kHz back into the sound.
     *
     * The two rates reduce to a small ratio, so only that many distinct
     * kernels exist (160 for 44.1 kHz) and each is computed once. */
    fun resampleToTarget(source: ShortArray, sourceRate: Int): ShortArray {
        require(sourceRate > 0)
        if (sourceRate == TARGET_RATE || source.isEmpty()) return source

        val divisor = gcd(sourceRate, TARGET_RATE)
        val up = TARGET_RATE / divisor
        val down = sourceRate / divisor
        val cutoff = min(1.0, TARGET_RATE.toDouble() / sourceRate) * PASSBAND
        val reach = (ZERO_CROSSINGS / cutoff).toInt() + 1
        val kernels = arrayOfNulls<FloatArray>(up)

        val outputSize = ((source.size.toLong() * up + down - 1) / down).toInt()
        return ShortArray(outputSize) { index ->
            val scaled = index.toLong() * down
            val centre = (scaled / up).toInt()
            val phase = (scaled % up).toInt()
            val kernel = kernels[phase]
                ?: kernel(phase.toDouble() / up, cutoff, reach).also { kernels[phase] = it }

            val first = max(0, centre - reach + 1)
            val last = min(source.lastIndex, centre + reach)
            var sum = 0f
            for (position in first..last) {
                sum += source[position] * kernel[position - (centre - reach + 1)]
            }
            toSample(sum)
        }
    }

    /** Ramps an edge that was cut out of a longer recording. The waveform is
     * wherever it happens to be at a cut, and starting or stopping there is
     * heard as a click. An edge that is the recording's own is left alone. */
    fun fadeCutEdges(pcm: ShortArray, sampleRate: Int, cutStart: Boolean, cutEnd: Boolean) {
        val length = min(sampleRate * FADE_MS / 1000, pcm.size / 2)
        for (i in 0 until length) {
            val gain = i.toFloat() / length
            if (cutStart) pcm[i] = toSample(pcm[i] * gain)
            if (cutEnd) pcm[pcm.lastIndex - i] = toSample(pcm[pcm.lastIndex - i] * gain)
        }
    }

    fun toSample(value: Float): Short =
        value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    /** Weights for the source samples from `reach - 1` before the output
     * position to `reach` after it. */
    private fun kernel(fraction: Double, cutoff: Double, reach: Int): FloatArray {
        val weights = DoubleArray(reach * 2) { tap ->
            val distance = tap - (reach - 1) - fraction
            val x = PI * distance * cutoff
            val sinc = if (distance == 0.0) 1.0 else sin(x) / x
            val window = if (distance <= -reach || distance >= reach) {
                0.0
            } else {
                val w = PI * distance / reach
                0.42 + 0.5 * cos(w) + 0.08 * cos(2 * w)
            }
            sinc * window
        }
        // Each phase samples the kernel at different points, so their sums
        // differ slightly; evening them out keeps a steady level steady.
        val total = weights.sum()
        return FloatArray(weights.size) { (weights[it] / total).toFloat() }
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}
