package com.royna.stickersftw

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID

/** Fixtures from `androidTest/assets/sound`, all generated tones and flat
 * colours:
 * - `tones_12s.mp3`: stereo 44.1 kHz, 440 Hz for six seconds then 880 Hz
 * - `tone_editlist.m4a`: 22.05 kHz with the edit list ffmpeg adds by default
 * - `tone.ogg`: Vorbis
 * - `clip_with_audio.mp4`: 440 Hz for a second and a half, then 880 Hz
 * - `clip_silent.mp4`, `clip_too_wide.mp4` (2560px): video only */
object TestMedia {
    fun copyToCache(name: String): File {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = File(instrumentation.targetContext.cacheDir, "${UUID.randomUUID()}-$name")
        instrumentation.context.assets.open("sound/$name").use { input ->
            target.outputStream().use(input::copyTo)
        }
        return target
    }
}
