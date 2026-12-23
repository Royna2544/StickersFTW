package com.royna.stickersftw.conversion

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import com.royna.stickersftw.R
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

sealed interface SoundConvertResult {
    data object Success : SoundConvertResult
    data class Failed(val reason: String) : SoundConvertResult
}

/** Turns the audio of any file the device can decode, a video included, into
 * a sticker sound WhatsApp accepts.
 *
 * Everything is re-encoded, even a file that already looks right. WhatsApp
 * rejects a whole pack over one sound it does not like, and the ways a file
 * from elsewhere can be subtly wrong (an edit list, a gap in the timestamps,
 * a stereo track, ten and a bit seconds) are not visible to the user. */
object StickerSoundConverter {
    private const val TAG = "StickerSoundConverter"
    private const val DEQUEUE_TIMEOUT_US = 10_000L

    /** About 60KB for the longest sound. WhatsApp recommends staying under
     * 100KB, and mono Opus has little left to gain past this. */
    private const val BITRATE = 48_000

    /** How far before the selection to start decoding. A compressed frame
     * leans on the ones before it, so the first one after a seek comes out
     * wrong and has to land outside the part that is kept. */
    private const val PREROLL_US = 100_000L

    /** Length of the audio track, or null when there is none or it will not
     * say. */
    fun durationMsOf(file: File): Long? = withAudioTrack(file) { _, format ->
        format.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }
            ?.getLong(MediaFormat.KEY_DURATION)
            ?.let { it / 1000 }
            ?.takeIf { it > 0 }
    }

    fun hasAudio(file: File): Boolean = withAudioTrack(file) { _, _ -> true } ?: false

    /** Encodes up to [durationMs] of [input]'s audio from [startMs]. A
     * [durationMs] of zero means as much as a sound may hold. */
    suspend fun convert(
        context: Context,
        input: File,
        output: File,
        startMs: Long = 0L,
        durationMs: Long = 0L,
    ): SoundConvertResult {
        fun failed(reason: Int) = SoundConvertResult.Failed(context.getString(reason))
        val keepMs = effectiveTrimDurationMs(durationMs, SizeBudget.SOUND_TARGET_DURATION_MS)
        return try {
            val decoded = decodeMono(input, startMs.coerceAtLeast(0L), keepMs)
                ?: return failed(R.string.err_sound_no_audio)
            if (decoded.samples.isEmpty()) return failed(R.string.err_sound_nothing_selected)
            SoundPcm.fadeCutEdges(
                decoded.samples,
                decoded.sampleRate,
                cutStart = startMs > 0L,
                cutEnd = decoded.wasCutShort,
            )
            val pcm = SoundPcm.resampleToTarget(decoded.samples, decoded.sampleRate)
            val encoded = NativeOpusEncoder.encode(pcm, BITRATE)
                ?: return failed(R.string.err_sound_encode)
            output.parentFile?.mkdirs()
            output.writeBytes(encoded)
            // Checked against the same rules as the hand-off, so a sound that
            // would sink its pack is refused here, where only it is lost.
            if (OpusSoundProbe.read(output)?.isContiguous != true) {
                output.delete()
                return failed(R.string.err_sound_encode)
            }
            SoundConvertResult.Success
        } catch (cancelled: CancellationException) {
            output.delete()
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "could not make a sound from ${input.name}", e)
            output.delete()
            failed(R.string.err_sound_decode)
        }
    }

    private class DecodedSound(
        val samples: ShortArray,
        val sampleRate: Int,
        /** There was more audio after the last sample kept. */
        val wasCutShort: Boolean,
    )

    /** Null when [file] has no audio track at all. */
    private suspend fun decodeMono(file: File, startMs: Long, keepMs: Long): DecodedSound? {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = audioTrackOf(extractor) ?: return null
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)

            val startUs = startMs * 1000
            if (startUs > 0) {
                extractor.seekTo(
                    (startUs - PREROLL_US).coerceAtLeast(0L),
                    MediaExtractor.SEEK_TO_PREVIOUS_SYNC,
                )
            }

            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()

            val collector = MonoCollector(startUs, keepMs)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (!collector.isFull) {
                coroutineContext.ensureActive()
                if (!inputDone) inputDone = feed(extractor, codec)

                val index = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    collector.setFormat(codec.outputFormat)
                } else if (index >= 0) {
                    if (info.size > 0) {
                        val buffer = requireNotNull(codec.getOutputBuffer(index))
                        buffer.position(info.offset).limit(info.offset + info.size)
                        // Not every decoder announces its format first.
                        if (!collector.hasFormat) collector.setFormat(codec.outputFormat)
                        collector.add(buffer.slice().order(ByteOrder.nativeOrder()), info.presentationTimeUs)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            return collector.finish()
        } finally {
            decoder?.let {
                runCatching { it.stop() }
                it.release()
            }
            extractor.release()
        }
    }

    /** Hands the decoder one more compressed sample. True once the track has
     * run out. */
    private fun feed(extractor: MediaExtractor, codec: MediaCodec): Boolean {
        val index = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
        if (index < 0) return false
        val size = codec.getInputBuffer(index)?.let { extractor.readSampleData(it, 0) } ?: -1
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
        extractor.advance()
        return false
    }

    /** Mixes decoder output down to mono as it arrives, keeping only the
     * selected window. A three minute song decodes to 30MB, of which at most
     * ten seconds are wanted. */
    private class MonoCollector(private val startUs: Long, private val keepMs: Long) {
        private var sampleRate = 0
        private var channels = 0
        private var encoding = AudioFormat.ENCODING_PCM_16BIT
        private var samples = ShortArray(0)
        private var count = 0
        private var overflowed = false

        val hasFormat: Boolean get() = sampleRate > 0

        /** Waits for one sample past the end, which is what tells a selection
         * that was cut from one that simply reached the end of the file. */
        val isFull: Boolean get() = overflowed

        fun setFormat(format: MediaFormat) {
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            // Some AAC decoders correct themselves once they find the
            // high-frequency extension. That happens before any audio; a
            // change after it would splice two rates into one sound.
            check(count == 0 || rate == sampleRate) { "sample rate changed from $sampleRate to $rate" }
            sampleRate = rate
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            check(sampleRate > 0 && channels > 0) { "unusable output format $format" }
            if (count == 0) samples = ShortArray((keepMs * sampleRate / 1000).toInt())
        }

        fun add(buffer: ByteBuffer, presentationTimeUs: Long) {
            val sample: (Int) -> Float
            val available: Int
            when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> {
                    val shorts = buffer.asShortBuffer()
                    available = shorts.remaining()
                    sample = { shorts.get(it).toFloat() }
                }
                AudioFormat.ENCODING_PCM_FLOAT -> {
                    val floats = buffer.asFloatBuffer()
                    available = floats.remaining()
                    sample = { floats.get(it) * 32_768f }
                }
                else -> error("unsupported PCM encoding $encoding")
            }

            val frames = available / channels
            val early = ((startUs - presentationTimeUs) * sampleRate + 999_999) / 1_000_000
            for (frame in early.coerceIn(0L, frames.toLong()).toInt() until frames) {
                if (count == samples.size) {
                    overflowed = true
                    return
                }
                var sum = 0f
                for (channel in 0 until channels) sum += sample(frame * channels + channel)
                samples[count++] = SoundPcm.toSample(sum / channels)
            }
        }

        fun finish() = DecodedSound(samples.copyOf(count), sampleRate, overflowed)
    }

    private fun audioTrackOf(extractor: MediaExtractor): Int? =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }

    private fun <T> withAudioTrack(file: File, block: (MediaExtractor, MediaFormat) -> T?): T? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            audioTrackOf(extractor)?.let { block(extractor, extractor.getTrackFormat(it)) }
        } catch (_: Exception) {
            null
        } finally {
            extractor.release()
        }
    }
}
