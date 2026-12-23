package com.royna.stickersftw.conversion

/** Thin binding over `opus_sound_encoder.c`.
 *
 * libopus is built from source rather than reached through MediaCodec because
 * the platform's Opus encoder and Ogg muxer only exist from Android 10, and
 * this app runs on 7. The AAC encoder goes back far enough, but WhatsApp
 * refuses an M4A containing an edit list, and whether MediaMuxer writes one is
 * up to the Android version. */
object NativeOpusEncoder {
    init {
        System.loadLibrary("stickeropus")
    }

    /** Encodes mono 48 kHz PCM into a complete Ogg Opus file, or null. */
    fun encode(pcm: ShortArray, bitrate: Int): ByteArray? =
        nativeEncodeMono(pcm, pcm.size, bitrate)

    @JvmStatic
    private external fun nativeEncodeMono(pcm: ShortArray, sampleCount: Int, bitrate: Int): ByteArray?
}
