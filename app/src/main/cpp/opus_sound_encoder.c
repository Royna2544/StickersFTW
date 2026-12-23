// Android JNI adapter for the platform-neutral stickeropus_core API.

#include <jni.h>
#include <stdint.h>

#include "stickeropus_core.h"

JNIEXPORT jbyteArray JNICALL
Java_com_royna_stickersftw_conversion_NativeOpusEncoder_nativeEncodeMono(
        JNIEnv* env, jclass clazz, jshortArray pcm, jint sample_count, jint bitrate) {
    (void) clazz;
    if (pcm == NULL || sample_count <= 0 || sample_count > (*env)->GetArrayLength(env, pcm)) {
        return NULL;
    }
    jshort* samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (samples == NULL) return NULL;

    SftwOpusData data = {0};
    const int ok = sftw_opus_encode_mono(
            (const int16_t*) samples, (size_t) sample_count, bitrate, &data);
    // Read only, so there is nothing to copy back.
    (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
    if (!ok) return NULL;

    jbyteArray output = NULL;
    if (data.size > 0 && data.size <= INT32_MAX) {
        output = (*env)->NewByteArray(env, (jsize) data.size);
        if (output != NULL) {
            (*env)->SetByteArrayRegion(
                    env, output, 0, (jsize) data.size, (const jbyte*) data.bytes);
        }
    }
    sftw_opus_data_clear(&data);
    return output;
}
