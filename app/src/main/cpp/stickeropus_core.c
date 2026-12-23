#include "stickeropus_core.h"

#include <opus.h>
#include <stdlib.h>
#include <string.h>

enum {
    /** 20 ms, the frame size Opus is tuned for. */
    FRAME_SAMPLES = 960,
    /** One second per page. Short enough that a reader never waits on a page,
     * long enough that page headers stay a rounding error in the file size. */
    PACKETS_PER_PAGE = 50,
    /** RFC 6716 3.2.1: the most one Opus frame can occupy. */
    MAX_PACKET_BYTES = 1275,
    MAX_SEGMENTS = 255,
    PAGE_HEADER_BYTES = 27,

    PAGE_FIRST = 0x02,
    PAGE_LAST = 0x04,
};

/** Any fixed value does: the file holds one logical stream, and a constant
 * keeps the same sound encoding to the same bytes. */
static const uint32_t STREAM_SERIAL = 0x53465457u;

typedef struct {
    uint8_t* bytes;
    size_t size;
    size_t capacity;
    uint32_t next_page;
    int failed;
} OggWriter;

typedef struct {
    uint8_t lacing[MAX_SEGMENTS];
    int segment_count;
    uint8_t body[PACKETS_PER_PAGE * MAX_PACKET_BYTES];
    size_t body_size;
    int packet_count;
} PendingPage;

static void put_le(uint8_t* target, uint64_t value, int byte_count) {
    for (int i = 0; i < byte_count; ++i) target[i] = (uint8_t) (value >> (8 * i));
}

/** Ogg's CRC-32: polynomial 0x04c11db7, unreflected, zero initial value and no
 * final xor, so none of the usual zlib variants can stand in for it. Bitwise
 * rather than table driven because a sound is tens of kilobytes. */
static uint32_t ogg_crc(const uint8_t* bytes, size_t size) {
    uint32_t crc = 0;
    for (size_t i = 0; i < size; ++i) {
        crc ^= (uint32_t) bytes[i] << 24;
        for (int bit = 0; bit < 8; ++bit) {
            crc = (crc & 0x80000000u) ? (crc << 1) ^ 0x04c11db7u : crc << 1;
        }
    }
    return crc;
}

static uint8_t* reserve(OggWriter* writer, size_t extra) {
    if (writer->failed) return NULL;
    if (writer->capacity - writer->size < extra) {
        size_t capacity = writer->capacity ? writer->capacity : 4096;
        while (capacity - writer->size < extra) capacity *= 2;
        uint8_t* grown = realloc(writer->bytes, capacity);
        if (grown == NULL) {
            writer->failed = 1;
            return NULL;
        }
        writer->bytes = grown;
        writer->capacity = capacity;
    }
    uint8_t* target = writer->bytes + writer->size;
    writer->size += extra;
    return target;
}

static void write_page(
        OggWriter* writer,
        const uint8_t* lacing,
        int segment_count,
        const uint8_t* body,
        size_t body_size,
        uint64_t granule_position,
        int flags) {
    const size_t page_size = PAGE_HEADER_BYTES + (size_t) segment_count + body_size;
    uint8_t* page = reserve(writer, page_size);
    if (page == NULL) return;

    memcpy(page, "OggS", 4);
    page[4] = 0;
    page[5] = (uint8_t) flags;
    put_le(page + 6, granule_position, 8);
    put_le(page + 14, STREAM_SERIAL, 4);
    put_le(page + 18, writer->next_page++, 4);
    put_le(page + 22, 0, 4);
    page[26] = (uint8_t) segment_count;
    memcpy(page + PAGE_HEADER_BYTES, lacing, (size_t) segment_count);
    memcpy(page + PAGE_HEADER_BYTES + segment_count, body, body_size);
    // The checksum covers the whole page with its own field still zero.
    put_le(page + 22, ogg_crc(page, page_size), 4);
}

static void write_headers(OggWriter* writer, int pre_skip) {
    uint8_t head[19];
    memcpy(head, "OpusHead", 8);
    head[8] = 1;  // version
    head[9] = 1;  // channels
    put_le(head + 10, (uint64_t) pre_skip, 2);
    put_le(head + 12, SFTW_OPUS_SAMPLE_RATE, 4);
    put_le(head + 16, 0, 2);  // output gain
    head[18] = 0;             // mono/stereo channel mapping
    const uint8_t head_lacing = sizeof(head);
    // The two headers each need a page to themselves, both at granule zero.
    write_page(writer, &head_lacing, 1, head, sizeof(head), 0, PAGE_FIRST);

    static const char vendor[] = "StickersFTW";
    const size_t vendor_size = sizeof(vendor) - 1;
    uint8_t tags[8 + 4 + sizeof(vendor) - 1 + 4];
    memcpy(tags, "OpusTags", 8);
    put_le(tags + 8, vendor_size, 4);
    memcpy(tags + 12, vendor, vendor_size);
    put_le(tags + 12 + vendor_size, 0, 4);  // no user comments
    const uint8_t tags_lacing = sizeof(tags);
    write_page(writer, &tags_lacing, 1, tags, sizeof(tags), 0, 0);
}

static void flush_page(OggWriter* writer, PendingPage* page, uint64_t granule_position, int flags) {
    write_page(writer, page->lacing, page->segment_count, page->body, page->body_size,
               granule_position, flags);
    page->segment_count = 0;
    page->body_size = 0;
    page->packet_count = 0;
}

static void append_packet(PendingPage* page, const uint8_t* packet, int size) {
    int remaining = size;
    while (remaining >= 255) {
        page->lacing[page->segment_count++] = 255;
        remaining -= 255;
    }
    // Always written, even as zero: a lacing value under 255 is what ends a
    // packet, so one whose size divides evenly still needs it.
    page->lacing[page->segment_count++] = (uint8_t) remaining;
    memcpy(page->body + page->body_size, packet, (size_t) size);
    page->body_size += (size_t) size;
    page->packet_count++;
}

static int write_audio(
        OggWriter* writer, OpusEncoder* encoder, const int16_t* pcm, size_t sample_count, int pre_skip) {
    PendingPage* page = calloc(1, sizeof(*page));
    if (page == NULL) return 0;

    // The decoder drops pre_skip samples from the front, so the encoder has to
    // be fed that much silence past the end to push the real tail out.
    const uint64_t end = (uint64_t) sample_count + (uint64_t) pre_skip;
    uint64_t position = 0;
    int ok = 1;
    while (position < end) {
        int16_t frame[FRAME_SAMPLES] = {0};
        if (position < sample_count) {
            const size_t available = sample_count - (size_t) position;
            const size_t count = available < FRAME_SAMPLES ? available : FRAME_SAMPLES;
            memcpy(frame, pcm + position, count * sizeof(*frame));
        }
        uint8_t packet[MAX_PACKET_BYTES];
        const int size = opus_encode(encoder, frame, FRAME_SAMPLES, packet, sizeof(packet));
        if (size <= 0) {
            ok = 0;
            break;
        }
        const int segments = size / 255 + 1;
        if (page->packet_count == PACKETS_PER_PAGE || page->segment_count + segments > MAX_SEGMENTS) {
            flush_page(writer, page, position, 0);
        }
        append_packet(page, packet, size);
        position += FRAME_SAMPLES;
    }
    // Ending the last page short of its packets is how Ogg Opus trims the
    // padding in the final frame (RFC 7845 section 4.5).
    if (ok) flush_page(writer, page, end, PAGE_LAST);
    free(page);
    return ok && !writer->failed;
}

int sftw_opus_encode_mono(
        const int16_t* pcm, size_t sample_count, int bitrate, SftwOpusData* output) {
    if (output == NULL) return 0;
    output->bytes = NULL;
    output->size = 0;
    if (pcm == NULL || sample_count == 0 || bitrate <= 0) return 0;

    int error = OPUS_OK;
    OpusEncoder* encoder =
            opus_encoder_create(SFTW_OPUS_SAMPLE_RATE, 1, OPUS_APPLICATION_AUDIO, &error);
    if (encoder == NULL || error != OPUS_OK) return 0;

    OggWriter writer = {0};
    opus_int32 pre_skip = 0;
    int ok = opus_encoder_ctl(encoder, OPUS_SET_BITRATE(bitrate)) == OPUS_OK &&
            opus_encoder_ctl(encoder, OPUS_GET_LOOKAHEAD(&pre_skip)) == OPUS_OK;
    if (ok) {
        write_headers(&writer, pre_skip);
        ok = write_audio(&writer, encoder, pcm, sample_count, pre_skip);
    }
    opus_encoder_destroy(encoder);

    if (!ok) {
        free(writer.bytes);
        return 0;
    }
    output->bytes = writer.bytes;
    output->size = writer.size;
    return 1;
}

void sftw_opus_data_clear(SftwOpusData* data) {
    if (data == NULL) return;
    free(data->bytes);
    data->bytes = NULL;
    data->size = 0;
}
