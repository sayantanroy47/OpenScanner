/* SPDX-License-Identifier: AGPL-3.0-or-later */
/*
 * The JNI surface of the native imaging codec (M1 plan 1.1-21).
 *
 * **This is not a JPEG codec, and the comment says so rather than leaving a reader to find out.** What it
 * does is prove the chain that a real codec will run on: the pinned NDK compiles it, CMake links it for
 * three ABIs, JNI binds it, and the emulator can call it and get its bytes back.
 *
 * The round trip is deliberately *lossless and total* — every byte in comes out, plus a checksum the Kotlin
 * side can verify — because a proof that returned a constant would pass whether or not the buffer handling
 * worked, and buffer handling is exactly what a codec gets wrong.
 *
 * When libjpeg-turbo is vendored, `os_encode` and `os_decode` are reimplemented against it and every name in
 * this file stays as it is.
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

/* FNV-1a, so the Kotlin side can check that the bytes it got back are the bytes that went in. */
static uint32_t os_checksum(const uint8_t *data, size_t length) {
    uint32_t hash = 2166136261u;
    for (size_t index = 0; index < length; ++index) {
        hash ^= data[index];
        hash *= 16777619u;
    }
    return hash;
}

/*
 * Returns the input unchanged, so the JNI boundary is exercised in both directions: the Kotlin array reaches
 * C, is copied into a new buffer, and a new Kotlin array is built from it. A bug in `GetByteArrayElements`
 * or `SetByteArrayRegion` shows up here as a length or content mismatch.
 */
JNIEXPORT jbyteArray JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeRoundTrip(
    JNIEnv *env, jobject thiz, jbyteArray input) {
    (void)thiz;
    if (input == NULL) {
        return NULL;
    }

    const jsize inputLength = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (bytes == NULL) {
        return NULL;
    }

    jbyteArray output = (*env)->NewByteArray(env, inputLength);
    if (output != NULL) {
        (*env)->SetByteArrayRegion(env, output, 0, inputLength, bytes);
    }

    /* JNI_ABORT: the array was only read, so there is nothing to copy back. */
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    return output;
}

/* The checksum of a buffer, so a test can assert the bytes it received are the bytes it sent. */
JNIEXPORT jint JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeChecksum(
    JNIEnv *env, jobject thiz, jbyteArray input) {
    (void)thiz;
    if (input == NULL) {
        return 0;
    }
    const jsize length = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (bytes == NULL) {
        return 0;
    }
    const uint32_t hash = os_checksum((const uint8_t *)bytes, (size_t)length);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    /* Truncated to jint: the Kotlin side uses it for equality, not for cryptography. */
    return (jint)hash;
}

/* Which native build produced this library, so `OS_NATIVE_SOURCE` is observable from a test. */
JNIEXPORT jstring JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeBuildKind(
    JNIEnv *env, jobject thiz) {
    (void)thiz;
#ifdef OS_NATIVE_SOURCE
    return (*env)->NewStringUTF(env, OS_NATIVE_SOURCE);
#else
    return (*env)->NewStringUTF(env, "unknown");
#endif
}
