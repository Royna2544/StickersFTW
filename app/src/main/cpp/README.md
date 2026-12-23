# ART-free WebP conversion core

`stickerwebp_core` is a platform-neutral C library over the repository's
pinned libwebp submodule. Its public API is `stickerwebp_core.h`: callers pass
raw RGBA8888 buffers with explicit dimensions, stride, and premultiplication,
and receive explicitly owned WebP bytes. It has no JNI or Android headers.

`webp_anim_encoder.c` is the thin Android adapter. It only locks a `Bitmap`,
calls the core, and returns the resulting bytes to Kotlin. The 16 KB ELF page
alignment rule applies to that Android shared-library wrapper, not to the core
API.

The host regression test for it verifies that a still image can be stored as two
pixel-identical `ANMF` frames without `WebPAnimEncoder` coalescing them:

```sh
git submodule update --init app/src/main/cpp/libwebp app/src/main/cpp/opus
cmake -S app/src/main/cpp -B build/stickerwebp-host \
  -DSTICKERSFTW_BUILD_NATIVE_TESTS=ON
cmake --build build/stickerwebp-host
ctest --test-dir build/stickerwebp-host --output-on-failure
```

When this directory is configured by the Android Gradle plugin, CMake also
builds `stickerwebp`, the JNI shared library consumed by the app.

# Sticker sound encoder

`stickeropus_core` does the same job for sticker sounds: mono 48 kHz PCM in, a
complete Ogg Opus file out, over the pinned opus submodule. It writes the Ogg
pages itself, so there is no libogg. `opus_sound_encoder.c` is its Android
adapter, built into `stickeropus`, a separate library from `stickerwebp`.

Its host test, `stickeropus_core_test`, is built and run by the commands above.
It checks the page checksums, that the timestamps have no gaps, that the
duration is exact at every frame alignment, and that the audio decodes back to
what went in.
