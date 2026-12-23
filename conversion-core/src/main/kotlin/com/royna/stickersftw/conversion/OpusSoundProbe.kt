package com.royna.stickersftw.conversion

import java.io.File
import java.io.IOException

/** What WhatsApp looks at in a sticker sound. */
data class SoundInfo(
    val durationMs: Long,
    val byteCount: Long,
    /** False when a page's timestamp disagrees with the audio before it.
     * WhatsApp for iOS rejects the pack for that, and a pack made here can be
     * passed on to someone using it. */
    val isContiguous: Boolean,
)

/** Reads an Ogg Opus file the way WhatsApp's own validator does: container
 * and codec from the first page, duration from the last page's granule
 * position less the pre-skip.
 *
 * Only ever pointed at files this app encoded, so it accepts exactly the shape
 * those have -- one stream, one page per header -- and answers null to
 * anything else rather than guessing. */
object OpusSoundProbe {
    private const val PAGE_HEADER_BYTES = 27
    private const val HEAD_BYTES = 19
    private const val SAMPLES_PER_MS = 48L

    fun read(file: File): SoundInfo? = try {
        // Checked before reading so a wrong path to something huge cannot be
        // pulled into memory just to be told it is not a sound.
        if (!file.isFile || file.length() > MAX_PLAUSIBLE_BYTES) null else read(file.readBytes())
    } catch (_: IOException) {
        null
    }

    fun read(bytes: ByteArray): SoundInfo? {
        var offset = 0
        var pageIndex = 0
        var preSkip = 0L
        var samples = 0L
        var lastGranule = 0L
        var contiguous = true
        var sawLastPage = false

        while (offset < bytes.size) {
            if (sawLastPage || bytes.size - offset < PAGE_HEADER_BYTES) return null
            if (!bytes.startsWith("OggS", offset)) return null
            val segmentCount = bytes.unsigned(offset + 26)
            val bodyStart = offset + PAGE_HEADER_BYTES + segmentCount
            if (bodyStart > bytes.size) return null
            val lacing = IntArray(segmentCount) { bytes.unsigned(offset + PAGE_HEADER_BYTES + it) }
            val bodyEnd = bodyStart + lacing.sum()
            if (bodyEnd > bytes.size) return null
            val granule = bytes.littleEndian(offset + 6, 8)
            sawLastPage = bytes.unsigned(offset + 5) and 0x04 != 0

            when (pageIndex) {
                0 -> {
                    if (bodyEnd - bodyStart < HEAD_BYTES || !bytes.startsWith("OpusHead", bodyStart)) return null
                    preSkip = bytes.littleEndian(bodyStart + 10, 2)
                }
                1 -> if (!bytes.startsWith("OpusTags", bodyStart)) return null
                else -> {
                    val pageSamples = samplesIn(bytes, bodyStart, lacing) ?: return null
                    samples += pageSamples
                    // Only the last page may stop short of its own packets,
                    // which is how the padding in the final one is trimmed.
                    contiguous = contiguous && if (sawLastPage) {
                        granule in (samples - pageSamples + 1)..samples
                    } else {
                        granule == samples
                    }
                    lastGranule = granule
                }
            }
            offset = bodyEnd
            pageIndex++
        }

        if (!sawLastPage || lastGranule <= preSkip) return null
        return SoundInfo(
            durationMs = (lastGranule - preSkip) / SAMPLES_PER_MS,
            byteCount = bytes.size.toLong(),
            isContiguous = contiguous,
        )
    }

    /** Audio in the packets of one page, at 48 kHz, from each packet's table
     * of contents byte (RFC 6716 section 3.1). */
    private fun samplesIn(bytes: ByteArray, bodyStart: Int, lacing: IntArray): Long? {
        var total = 0L
        var packetStart = bodyStart
        var packetSize = 0
        for (segment in lacing) {
            packetSize += segment
            if (segment == 255) continue
            if (packetSize == 0) return null
            val toc = bytes.unsigned(packetStart)
            val config = toc shr 3
            val frameSamples = when {
                config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
                config < 16 -> intArrayOf(480, 960)[config and 1]
                else -> intArrayOf(120, 240, 480, 960)[config and 3]
            }
            val frames = when (toc and 3) {
                0 -> 1
                1, 2 -> 2
                else -> {
                    if (packetSize < 2) return null
                    bytes.unsigned(packetStart + 1) and 0x3F
                }
            }
            total += frameSamples.toLong() * frames
            packetStart += packetSize
            packetSize = 0
        }
        // A packet continued onto the next page is legal Ogg, but this app
        // never writes one.
        return total.takeIf { packetSize == 0 }
    }

    private fun ByteArray.unsigned(index: Int): Int = this[index].toInt() and 0xFF

    private fun ByteArray.littleEndian(start: Int, count: Int): Long =
        (count - 1 downTo 0).fold(0L) { value, i -> (value shl 8) or unsigned(start + i).toLong() }

    private fun ByteArray.startsWith(ascii: String, start: Int): Boolean =
        size - start >= ascii.length && ascii.indices.all { this[start + it] == ascii[it].code.toByte() }

    private const val MAX_PLAUSIBLE_BYTES = 4L * 1024 * 1024
}
