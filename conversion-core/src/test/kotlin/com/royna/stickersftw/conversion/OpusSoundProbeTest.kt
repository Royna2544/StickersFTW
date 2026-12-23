package com.royna.stickersftw.conversion

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpusSoundProbeTest {
    /** 20 ms, CELT fullband, one frame: what the encoder emits. */
    private val packet = byteArrayOf((31 shl 3).toByte(), 1, 2, 3)

    private fun littleEndian(value: Long, count: Int) = ByteArray(count) { (value shr (8 * it)).toByte() }

    private fun page(index: Int, granule: Long, flags: Int, packets: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray())
        out.write(0)
        out.write(flags)
        out.write(littleEndian(granule, 8))
        out.write(littleEndian(1, 4))
        out.write(littleEndian(index.toLong(), 4))
        out.write(littleEndian(0, 4)) // checksum, which the probe leaves alone
        val lacing = packets.flatMap { p -> List(p.size / 255) { 255 } + p.size % 255 }
        out.write(lacing.size)
        lacing.forEach(out::write)
        packets.forEach(out::write)
        return out.toByteArray()
    }

    private fun sound(
        preSkip: Int = 312,
        /** Granule and packet count of each audio page. */
        audio: List<Pair<Long, Int>>,
    ): ByteArray {
        val head = "OpusHead".toByteArray() + byteArrayOf(1, 1) + littleEndian(preSkip.toLong(), 2) +
            littleEndian(48_000, 4) + byteArrayOf(0, 0, 0)
        val tags = "OpusTags".toByteArray() + littleEndian(0, 4) + littleEndian(0, 4)
        return page(0, 0, 2, listOf(head)) + page(1, 0, 0, listOf(tags)) +
            audio.mapIndexed { index, (granule, count) ->
                val flags = if (index == audio.lastIndex) 4 else 0
                page(index + 2, granule, flags, List(count) { packet })
            }.reduce(ByteArray::plus)
    }

    @Test
    fun readsTheDurationWhatsappWouldRead() {
        val info = requireNotNull(OpusSoundProbe.read(sound(audio = listOf(48_000L to 50, 48_312L to 1))))

        assertEquals(1_000L, info.durationMs)
        assertTrue(info.isContiguous)
    }

    /** What ffmpeg's loudnorm filter produces, and WhatsApp for iOS refuses. */
    @Test
    fun aTimestampAheadOfTheAudioIsReportedAsAGap() {
        val info = requireNotNull(OpusSoundProbe.read(sound(audio = listOf(49_000L to 50, 49_312L to 1))))

        assertFalse(info.isContiguous)
    }

    @Test
    fun theLastPageMayTrimItsPaddingButNotMoreThanItHolds() {
        val trimmed = requireNotNull(OpusSoundProbe.read(sound(audio = listOf(48_000L to 50, 48_001L to 1))))
        assertTrue(trimmed.isContiguous)

        val overTrimmed = requireNotNull(OpusSoundProbe.read(sound(audio = listOf(48_000L to 50, 47_900L to 1))))
        assertFalse(overTrimmed.isContiguous)
    }

    @Test
    fun anythingThatIsNotACompleteOggOpusFileIsUnreadable() {
        val good = sound(audio = listOf(48_000L to 50, 48_312L to 1))

        assertNull(OpusSoundProbe.read(ByteArray(0)))
        assertNull(OpusSoundProbe.read("ID3 definitely an mp3".toByteArray()))
        assertNull(OpusSoundProbe.read(good.copyOf(good.size - 1)))
        assertNull(OpusSoundProbe.read(good + byteArrayOf(0)))
        // Only pre-skip and nothing to play.
        assertNull(OpusSoundProbe.read(sound(audio = listOf(312L to 1))))
    }

    @Test
    fun everyTruncationIsHandledWithoutThrowing() {
        val good = sound(audio = listOf(48_000L to 50, 48_312L to 1))

        for (length in 0 until good.size) assertNull(OpusSoundProbe.read(good.copyOf(length)))
    }
}
