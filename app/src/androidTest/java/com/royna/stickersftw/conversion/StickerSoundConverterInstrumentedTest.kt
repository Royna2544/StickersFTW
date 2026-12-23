package com.royna.stickersftw.conversion

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.R
import com.royna.stickersftw.TestMedia
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StickerSoundConverterInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = mutableListOf<File>()

    private fun source(name: String) = TestMedia.copyToCache(name).also(files::add)
    private fun output() = File(context.cacheDir, "${UUID.randomUUID()}.opus").also(files::add)

    @After
    fun cleanUp() = files.forEach { it.delete() }

    private fun convert(name: String, startMs: Long = 0L, durationMs: Long = 0L): File {
        val output = output()
        val result = runBlocking {
            StickerSoundConverter.convert(context, source(name), output, startMs, durationMs)
        }
        assertEquals(SoundConvertResult.Success, result)
        return output
    }

    private fun assertAcceptable(sound: File, durationMs: LongRange) {
        val info = requireNotNull(OpusSoundProbe.read(sound))
        assertTrue("lasted ${info.durationMs}", info.durationMs in durationMs)
        assertTrue(info.isContiguous)
        assertTrue("took ${info.byteCount} bytes", info.byteCount <= 100 * 1024)
    }

    /** Pitch by counting zero crossings, through the platform's own decoder:
     * a file only this app's code can read would be no use to WhatsApp. */
    private fun pitchOf(sound: File): Double {
        val extractor = MediaExtractor().apply { setDataSource(sound.absolutePath) }
        val format = extractor.getTrackFormat(0)
        assertEquals("audio/opus", format.getString(MediaFormat.KEY_MIME))
        extractor.selectTrack(0)
        val codec = MediaCodec.createDecoderByType("audio/opus")
        codec.configure(format, null, null, 0)
        codec.start()
        val samples = mutableListOf<Short>()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        inputDone = size < 0
                        codec.queueInputBuffer(
                            index, 0, maxOf(size, 0), maxOf(extractor.sampleTime, 0),
                            if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                        )
                        if (!inputDone) extractor.advance()
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index < 0) continue
                val shorts = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                while (shorts.hasRemaining()) samples += shorts.get()
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec.release()
            extractor.release()
        }
        val middle = samples.subList(samples.size / 4, samples.size * 3 / 4)
        val crossings = middle.zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
        return crossings * 48_000.0 / middle.size
    }

    @Test
    fun aLongStereoMp3IsCutToWhatASoundMayHold() {
        assertAcceptable(convert("tones_12s.mp3"), 9_890L..9_900L)
    }

    @Test
    fun theSelectedPartIsTheOneThatPlays() {
        val early = convert("tones_12s.mp3", startMs = 1_000, durationMs = 2_000)
        val late = convert("tones_12s.mp3", startMs = 8_000, durationMs = 2_000)

        assertAcceptable(early, 1_990L..2_000L)
        assertAcceptable(late, 1_990L..2_000L)
        assertEquals(440.0, pitchOf(early), 5.0)
        assertEquals(880.0, pitchOf(late), 5.0)
    }

    /** Handed over as it is, this file would get the whole pack rejected. */
    @Test
    fun anM4aWithAnEditListBecomesAnAcceptableSound() {
        val sound = convert("tone_editlist.m4a")

        assertAcceptable(sound, 1_400L..1_650L)
        assertEquals(440.0, pitchOf(sound), 5.0)
    }

    @Test
    fun oggVorbisIsReencodedToo() {
        assertAcceptable(convert("tone.ogg"), 950L..1_050L)
    }

    @Test
    fun anUncompressedWavWorksTheSameWay() {
        val rate = 44_100
        val frames = rate * 2
        val wav = File(context.cacheDir, "${UUID.randomUUID()}.wav").also(files::add)
        val dataBytes = frames * 4
        val bytes = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            put("data".toByteArray()).putInt(dataBytes)
            repeat(frames) { frame ->
                val sample = (9_000 * sin(2 * PI * 660 * frame / rate)).toInt().toShort()
                putShort(sample).putShort(sample)
            }
        }
        wav.writeBytes(bytes.array())
        val output = output()

        assertEquals(
            SoundConvertResult.Success,
            runBlocking { StickerSoundConverter.convert(context, wav, output, startMs = 500, durationMs = 1_000) },
        )
        assertAcceptable(output, 990L..1_000L)
        assertEquals(660.0, pitchOf(output), 5.0)
    }

    @Test
    fun aVideoGivesUpTheAudioUnderTheChosenFrames() {
        val sound = convert("clip_with_audio.mp4", startMs = 1_700, durationMs = 1_000)

        assertAcceptable(sound, 950L..1_000L)
        assertEquals(880.0, pitchOf(sound), 8.0)
    }

    @Test
    fun aFileWithoutAudioSaysSoAndLeavesNothingBehind() {
        val silent = source("clip_silent.mp4")
        val garbage = File(context.cacheDir, "${UUID.randomUUID()}.mp3").also(files::add)
        garbage.writeText("not audio")
        val output = output()

        assertFalse(StickerSoundConverter.hasAudio(silent))
        assertTrue(StickerSoundConverter.hasAudio(source("clip_with_audio.mp4")))
        assertNull(StickerSoundConverter.durationMsOf(garbage))
        assertEquals(
            SoundConvertResult.Failed(context.getString(R.string.err_sound_no_audio)),
            runBlocking { StickerSoundConverter.convert(context, silent, output) },
        )
        assertTrue(
            runBlocking { StickerSoundConverter.convert(context, garbage, output) } is SoundConvertResult.Failed,
        )
        assertFalse(output.exists())
    }

    @Test
    fun aSelectionPastTheEndIsNotAnEmptySound() {
        val output = output()

        assertEquals(
            SoundConvertResult.Failed(context.getString(R.string.err_sound_nothing_selected)),
            runBlocking { StickerSoundConverter.convert(context, source("tone.ogg"), output, startMs = 5_000) },
        )
        assertFalse(output.exists())
    }
}
