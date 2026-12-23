#ifndef STICKERSFTW_STICKEROPUS_CORE_H_
#define STICKERSFTW_STICKEROPUS_CORE_H_

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Platform-neutral sticker sound encoder: PCM in, a complete Ogg Opus file
 * out. Like stickerwebp_core it owns no VM or Android types, so the Android
 * JNI adapter and the host test link the same code.
 */
enum {
    /** Opus runs at 48 kHz internally; callers resample to it first. */
    SFTW_OPUS_SAMPLE_RATE = 48000,
};

typedef struct {
    uint8_t* bytes;
    size_t size;
} SftwOpusData;

/**
 * Encodes mono signed 16-bit PCM at SFTW_OPUS_SAMPLE_RATE.
 *
 * The granule positions are contiguous from the first audio page to the last
 * and the final one is trimmed to exactly [sample_count] samples past the
 * pre-skip. Both matter: WhatsApp reads the duration from that last granule,
 * and WhatsApp for iOS rejects a whole pack over a gap in them.
 *
 * Output ownership follows SftwWebpData: pass a zero-initialized value, and
 * release a successful result once with sftw_opus_data_clear. Returns 1 on
 * success. A failed call leaves a non-null output as {NULL, 0}.
 */
int sftw_opus_encode_mono(
        const int16_t* pcm, size_t sample_count, int bitrate, SftwOpusData* output);

void sftw_opus_data_clear(SftwOpusData* data);

#ifdef __cplusplus
}  // extern "C"
#endif

#endif  // STICKERSFTW_STICKEROPUS_CORE_H_
