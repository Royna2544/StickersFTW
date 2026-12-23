#include "stickeropus_core.h"

#include <math.h>
#include <opus.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum {
    RATE = SFTW_OPUS_SAMPLE_RATE,
    BITRATE = 48000,
    WHATSAPP_SOUND_MAX_BYTES = 256 * 1024,
};

#define CHECK(condition)                                                        \
    do {                                                                        \
        if (!(condition)) {                                                     \
            fprintf(stderr, "CHECK failed at %s:%d: %s\n",                    \
                    __FILE__, __LINE__, #condition);                            \
            abort();                                                            \
        }                                                                       \
    } while (0)

static uint64_t le(const uint8_t* bytes, int count) {
    uint64_t value = 0;
    for (int i = count - 1; i >= 0; --i) value = (value << 8) | bytes[i];
    return value;
}

static uint32_t crc_of(const uint8_t* page, size_t size) {
    uint32_t crc = 0;
    for (size_t i = 0; i < size; ++i) {
        // The page's own checksum field counts as zero.
        const uint8_t byte = i >= 22 && i < 26 ? 0 : page[i];
        crc ^= (uint32_t) byte << 24;
        for (int bit = 0; bit < 8; ++bit) {
            crc = (crc & 0x80000000u) ? (crc << 1) ^ 0x04c11db7u : crc << 1;
        }
    }
    return crc;
}

static int16_t* tone(size_t sample_count, double frequency) {
    int16_t* pcm = malloc(sample_count * sizeof(*pcm));
    CHECK(pcm != NULL);
    for (size_t i = 0; i < sample_count; ++i) {
        pcm[i] = (int16_t) (12000 * sin(2 * M_PI * frequency * (double) i / RATE));
    }
    return pcm;
}

/** Walks the file as a strict reader would, returning the playable samples and
 * decoding every packet into [decoded] when it is not null. */
static uint64_t verify_stream(const SftwOpusData* data, int16_t* decoded, size_t decoded_capacity) {
    int error = 0;
    OpusDecoder* decoder = opus_decoder_create(RATE, 1, &error);
    CHECK(decoder != NULL && error == OPUS_OK);

    size_t offset = 0;
    uint32_t page_index = 0;
    uint64_t samples = 0;
    uint64_t pre_skip = 0;
    uint64_t last_granule = 0;
    int saw_last = 0;
    while (offset < data->size) {
        const uint8_t* page = data->bytes + offset;
        CHECK(data->size - offset >= 27);
        CHECK(memcmp(page, "OggS", 4) == 0);
        CHECK(!saw_last);
        const int segments = page[26];
        size_t body_size = 0;
        for (int i = 0; i < segments; ++i) body_size += page[27 + i];
        const size_t page_size = 27 + (size_t) segments + body_size;
        CHECK(data->size - offset >= page_size);
        CHECK(le(page + 18, 4) == page_index);
        CHECK(le(page + 22, 4) == crc_of(page, page_size));
        const uint64_t granule = le(page + 6, 8);
        const uint8_t* body = page + 27 + segments;
        saw_last = (page[5] & 0x04) != 0;

        if (page_index == 0) {
            CHECK(page[5] & 0x02);
            CHECK(memcmp(body, "OpusHead", 8) == 0);
            CHECK(body[9] == 1);
            CHECK(le(body + 12, 4) == RATE);
            pre_skip = le(body + 10, 2);
            CHECK(granule == 0);
        } else if (page_index == 1) {
            CHECK(memcmp(body, "OpusTags", 8) == 0);
            CHECK(granule == 0);
        } else {
            size_t packet_size = 0;
            for (int i = 0; i < segments; ++i) {
                packet_size += page[27 + i];
                if (page[27 + i] == 255) continue;
                int16_t frame[5760];
                const int count =
                        opus_decode(decoder, body, (opus_int32) packet_size, frame, 5760, 0);
                CHECK(count > 0);
                for (int s = 0; s < count && decoded != NULL; ++s) {
                    if (samples + (uint64_t) s < decoded_capacity) decoded[samples + (uint64_t) s] = frame[s];
                }
                samples += (uint64_t) count;
                body += packet_size;
                packet_size = 0;
            }
            // Contiguous: a page's granule is exactly the audio so far, except
            // that the final page may trim its own last frame.
            if (saw_last) {
                CHECK(granule <= samples && samples - granule < 960);
            } else {
                CHECK(granule == samples);
            }
            CHECK(granule > last_granule);
            last_granule = granule;
        }
        offset += page_size;
        page_index++;
    }
    CHECK(saw_last);
    opus_decoder_destroy(decoder);
    return last_granule - pre_skip;
}

static void duration_is_exact_at_every_alignment(void) {
    static const size_t counts[] = {1, 959, 960, 961, 47999, 48000, 48001, 475200, 480000};
    for (size_t i = 0; i < sizeof(counts) / sizeof(counts[0]); ++i) {
        int16_t* pcm = tone(counts[i], 440);
        SftwOpusData data = {0};
        CHECK(sftw_opus_encode_mono(pcm, counts[i], BITRATE, &data));
        CHECK(verify_stream(&data, NULL, 0) == counts[i]);
        CHECK(data.size < WHATSAPP_SOUND_MAX_BYTES);
        sftw_opus_data_clear(&data);
        CHECK(data.bytes == NULL && data.size == 0);
        free(pcm);
    }
}

/** Noise is what Opus finds hardest, so its packets are the largest it emits.
 * Ten seconds of it still has to clear the limit, or a harsh enough sound
 * would sink the pack it is in. */
static void worst_case_input_stays_inside_the_size_limit(void) {
    const size_t count = 10 * RATE;
    int16_t* pcm = malloc(count * sizeof(*pcm));
    CHECK(pcm != NULL);
    uint32_t state = 1;
    for (size_t i = 0; i < count; ++i) {
        state = state * 1664525u + 1013904223u;
        pcm[i] = (int16_t) (state >> 16);
    }
    SftwOpusData data = {0};
    CHECK(sftw_opus_encode_mono(pcm, count, BITRATE, &data));
    CHECK(verify_stream(&data, NULL, 0) == count);
    CHECK(data.size < WHATSAPP_SOUND_MAX_BYTES / 2);
    sftw_opus_data_clear(&data);
    free(pcm);
}

/** Structure alone would pass for a file full of silence. */
static void decoded_audio_is_the_audio_that_went_in(void) {
    const size_t count = RATE;
    int16_t* pcm = tone(count, 440);
    SftwOpusData data = {0};
    CHECK(sftw_opus_encode_mono(pcm, count, BITRATE, &data));
    const size_t capacity = count + 2 * 960;
    int16_t* decoded = calloc(capacity, sizeof(*decoded));
    CHECK(decoded != NULL);
    CHECK(verify_stream(&data, decoded, capacity) == count);

    const size_t pre_skip = (size_t) le(data.bytes + 28 + 10, 2);
    double cross = 0, in_energy = 0, out_energy = 0;
    for (size_t i = 4800; i < count - 4800; ++i) {
        const double in = pcm[i];
        const double out = decoded[i + pre_skip];
        cross += in * out;
        in_energy += in * in;
        out_energy += out * out;
    }
    CHECK(cross / sqrt(in_energy * out_energy) > 0.99);
    free(decoded);
    sftw_opus_data_clear(&data);
    free(pcm);
}

static void rejects_unusable_input(void) {
    int16_t sample = 0;
    SftwOpusData data = {(uint8_t*) 1, 1};
    CHECK(!sftw_opus_encode_mono(NULL, 10, BITRATE, &data));
    CHECK(data.bytes == NULL && data.size == 0);
    CHECK(!sftw_opus_encode_mono(&sample, 0, BITRATE, &data));
    CHECK(!sftw_opus_encode_mono(&sample, 1, 0, &data));
    CHECK(!sftw_opus_encode_mono(&sample, 1, BITRATE, NULL));
}

int main(void) {
    duration_is_exact_at_every_alignment();
    worst_case_input_stays_inside_the_size_limit();
    decoded_audio_is_the_audio_that_went_in();
    rejects_unusable_input();
    return EXIT_SUCCESS;
}
