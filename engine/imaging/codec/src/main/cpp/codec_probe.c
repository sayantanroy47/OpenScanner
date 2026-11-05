/* SPDX-License-Identifier: AGPL-3.0-or-later */
/*
 * The JNI surface of the imaging codec, backed by libjpeg-turbo 3.2.0 (M1 plan 1.1-21).
 *
 * This is a real JPEG codec — `jpeg_stdio_*` is not used, so nothing touches the filesystem: the
 * in-memory managers (`jpeg_mem_src`, `jpeg_mem_dest`) read and write `ByteArray`s, which is why
 * `MEM_SRCDST_SUPPORTED` is on in `platform/jconfig.h`.
 *
 * ## The two things that make this code safe to call from Kotlin
 *
 * **Errors do not longjmp past JNI.** libjpeg's default error handler calls `exit()`; its alternative is
 * `setjmp`/`longjmp`, which would unwind straight through the JNI frame and leave the `JNIEnv` in an
 * undefined state. So `os_error_exit` records the message and does a `longjmp` back to a `setjmp` that is
 * *inside this file*, and the JNI function returns an empty array afterwards. Nothing crosses the boundary
 * except bytes and a status.
 *
 * **The image data are copied, not borrowed.** `jpeg_mem_src` needs a buffer that outlives decompression,
 * and Kotlin's `ByteArray` is not pinned, so the input is copied into a malloc'd buffer first and
 * released in a `free` on every path.
 *
 * ## What "encode" and "decode" mean here
 *
 * `os_encode` takes an interleaved RGB buffer and produces a JPEG; `os_decode` reverses it. Both are the
 * operations Phases 1.6 and 1.11 need. A caller supplies width and height because a JPEG has no way to
 * describe a raw buffer.
 */

#include <jni.h>
#include <setjmp.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <jpeglib.h>

/* --------------------------------------------------------------------------------------------- */
/* Error handling                                                                                 */
/* --------------------------------------------------------------------------------------------- */

/** Deep enough for anything libjpeg reports, and bounded so a long message cannot overflow it. */
#define OS_ERROR_TEXT_MAX 256

/** One error record per thread, so two concurrent decodes cannot read each other's message. */
static _Thread_local struct {
    jmp_buf jump;
    char message[OS_ERROR_TEXT_MAX];
} os_error;

/**
 * libjpeg's error exit, redirected.
 *
 * The `message` it is given already carries libjpeg's own formatting for the fatal error, so it is copied
 * verbatim rather than reformatted — a decoder that says "Corrupt JPEG data" is more useful than one that
 * says "error".
 */
static void os_error_exit(j_common_ptr cinfo) {
    (*cinfo->err->format_message)(cinfo, os_error.message);
    longjmp(os_error.jump, 1);
}

/** Output messages are dropped: they are warnings during normal operation, and nothing reads them. */
static void os_output_message(j_common_ptr cinfo) {
    (void)cinfo;
}

/**
 * Installs the handlers. It does not arm the jump: a `setjmp` only stays valid while its own frame is live, so
 * each JNI function arms one in its own body, immediately before the first libjpeg call that can fail.
 */
static void os_install_error_handlers(struct jpeg_error_mgr *mgr, j_common_ptr cinfo) {
    os_error.message[0] = '\0';
    cinfo->err = jpeg_std_error(mgr);
    mgr->error_exit = os_error_exit;
    mgr->output_message = os_output_message;
}

/* --------------------------------------------------------------------------------------------- */
/* Helpers                                                                                        */
/* --------------------------------------------------------------------------------------------- */

/** Copies a Kotlin `ByteArray` into a malloc'd buffer, or NULL. The caller frees it. */
static unsigned char *os_copy_in(JNIEnv *env, jbyteArray input, jsize *out_length) {
    if (input == NULL) {
        *out_length = 0;
        return NULL;
    }
    const jsize length = (*env)->GetArrayLength(env, input);
    unsigned char *buffer = (unsigned char *)malloc(length > 0 ? (size_t)length : 1u);
    if (buffer == NULL) {
        *out_length = 0;
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, input, 0, length, (jbyte *)buffer);
    *out_length = length;
    return buffer;
}

/** Builds a Kotlin `ByteArray` from `data`, or an empty one when `data` is NULL. */
static jbyteArray os_copy_out(JNIEnv *env, const unsigned char *data, size_t length) {
    if (data == NULL || length == 0) {
        return (*env)->NewByteArray(env, 0);
    }
    jbyteArray out = (*env)->NewByteArray(env, (jsize)length);
    if (out == NULL) {
        return NULL;
    }
    (*env)->SetByteArrayRegion(env, out, 0, (jsize)length, (const jbyte *)data);
    return out;
}

/* --------------------------------------------------------------------------------------------- */
/* JNI                                                                                            */
/* --------------------------------------------------------------------------------------------- */

/**
 * Encodes an interleaved RGB buffer as a JPEG.
 *
 * @param rgb   `width * height * 3` bytes, 8 bits per channel.
 * @param width image width in pixels.
 * @param height image height in pixels.
 * @param quality 1..100; libjpeg clamps anything outside that itself.
 * @return the JPEG, or an empty array when the arguments or the encode were bad.
 */
JNIEXPORT jbyteArray JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeEncode(
    JNIEnv *env, jobject thiz, jbyteArray rgb, jint width, jint height, jint quality) {
    (void)thiz;
    if (rgb == NULL || width <= 0 || height <= 0) {
        return (*env)->NewByteArray(env, 0);
    }
    /*
     * Counted in 64 bits: `width * height * 3` as an int overflows for a large picture (to a negative number, which any array
     * passes), and the encoder would then read the rows past the array's end (M2-013). JPEG's own limit is 65,500 a side.
     */
    if (width > 65500 || height > 65500 ||
        (int64_t)(*env)->GetArrayLength(env, rgb) < (int64_t)width * (int64_t)height * 3) {
        return (*env)->NewByteArray(env, 0);
    }

    struct jpeg_compress_struct cinfo;
    struct jpeg_error_mgr jerr;
    os_install_error_handlers(&jerr, (j_common_ptr)&cinfo);

    jbyte *pixels = (*env)->GetByteArrayElements(env, rgb, NULL);
    if (pixels == NULL) {
        return (*env)->NewByteArray(env, 0);
    }

    unsigned char *out = NULL;
    unsigned long out_size = 0;

    /*
     * The jump is armed here, in the frame that calls libjpeg, so an encoder error (an allocation failure, a
     * bad scanline) lands in a live frame. `pixels` is set before this point, so it is valid after a longjmp too.
     */
    if (setjmp(os_error.jump)) {
        jpeg_destroy_compress(&cinfo);
        free(out);
        (*env)->ReleaseByteArrayElements(env, rgb, pixels, JNI_ABORT);
        return (*env)->NewByteArray(env, 0);
    }

    jpeg_create_compress(&cinfo);
    jpeg_mem_dest(&cinfo, &out, &out_size);
    cinfo.image_width = (JDIMENSION)width;
    cinfo.image_height = (JDIMENSION)height;
    cinfo.input_components = 3;
    cinfo.in_color_space = JCS_RGB;
    jpeg_set_defaults(&cinfo);
    jpeg_set_quality(&cinfo, quality, TRUE);
    jpeg_start_compress(&cinfo, TRUE);

    while (cinfo.next_scanline < cinfo.image_height) {
        /* One scanline at a time, so the whole image is never copied a second time. */
        JSAMPROW row = (JSAMPROW)((const unsigned char *)pixels + (size_t)cinfo.next_scanline * (size_t)width * 3u);
        jpeg_write_scanlines(&cinfo, &row, 1);
    }

    jpeg_finish_compress(&cinfo);
    jbyteArray result = os_copy_out(env, out, (size_t)out_size);

    jpeg_destroy_compress(&cinfo);
    free(out);
    (*env)->ReleaseByteArrayElements(env, rgb, pixels, JNI_ABORT);
    return result;
}

/**
 * Decodes a JPEG into an interleaved RGB buffer, and reports its size through `outInfo`.
 *
 * `outInfo` is a two-element `IntArray` that receives width and height, because a JPEG carries its own
 * dimensions and Kotlin has no other way to learn them. It is filled before the pixels are copied, so a
 * caller that only wanted the size can pass a small array and ignore the result.
 *
 * @return `width * height * 3` bytes, or an empty array when the data is not a JPEG.
 */
JNIEXPORT jbyteArray JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeDecode(
    JNIEnv *env, jobject thiz, jbyteArray jpeg, jintArray outInfo) {
    (void)thiz;
    if (jpeg == NULL) {
        return (*env)->NewByteArray(env, 0);
    }

    jsize in_length = 0;
    unsigned char *in = os_copy_in(env, jpeg, &in_length);
    if (in == NULL || in_length == 0) {
        free(in);
        return (*env)->NewByteArray(env, 0);
    }

    struct jpeg_decompress_struct cinfo;
    struct jpeg_error_mgr jerr;
    /* volatile: assigned after the jump is armed, and read again when a longjmp lands here (a truncated file). */
    unsigned char *volatile out = NULL;
    jbyteArray result = NULL;

    os_install_error_handlers(&jerr, (j_common_ptr)&cinfo);

    /*
     * The one jump for the whole decode, armed in this frame before the first libjpeg call. libjpeg reports a
     * truncated file from inside `jpeg_read_scanlines`, and the `longjmp` lands here, so the cleanup path releases
     * every buffer and stays single.
     */
    if (setjmp(os_error.jump)) {
        jpeg_destroy_decompress(&cinfo);
        free(out);
        free(in);
        return (*env)->NewByteArray(env, 0);
    }

    jpeg_create_decompress(&cinfo);
    jpeg_mem_src(&cinfo, in, (unsigned long)in_length);

    if (jpeg_read_header(&cinfo, TRUE) != JPEG_HEADER_OK) {
        jpeg_destroy_decompress(&cinfo);
        free(in);
        return (*env)->NewByteArray(env, 0);
    }
    /* RGB out regardless of what the file holds, so the caller has one format to reason about. */
    cinfo.out_color_space = JCS_RGB;
    jpeg_start_decompress(&cinfo);

    /*
     * The size is checked in 64 bits before anything is allocated. On armeabi-v7a `size_t` is 32 bits, so a 65,500-pixel-square
     * file's 12.8 GB wrapped round to a small buffer that the scanlines then overran; and a result past the largest Java array
     * could not be handed back anyway (M2-014).
     */
    const uint64_t wanted = (uint64_t)cinfo.output_width * (uint64_t)cinfo.output_components * (uint64_t)cinfo.output_height;
    if (wanted > (uint64_t)INT32_MAX) {
        snprintf(os_error.message, sizeof(os_error.message), "The picture is too large to decode (%u x %u)",
                 (unsigned)cinfo.output_width, (unsigned)cinfo.output_height);
        jpeg_destroy_decompress(&cinfo);
        free(in);
        return (*env)->NewByteArray(env, 0);
    }
    const size_t row_stride = (size_t)cinfo.output_width * (size_t)cinfo.output_components;
    const size_t total = row_stride * (size_t)cinfo.output_height;
    out = (unsigned char *)malloc(total > 0 ? total : 1u);
    if (out == NULL) {
        jpeg_destroy_decompress(&cinfo);
        free(in);
        return (*env)->NewByteArray(env, 0);
    }

    while (cinfo.output_scanline < cinfo.output_height) {
        JSAMPROW row = (JSAMPROW)(out + (size_t)cinfo.output_scanline * row_stride);
        (void)jpeg_read_scanlines(&cinfo, &row, 1);
    }

    if (outInfo != NULL && (*env)->GetArrayLength(env, outInfo) >= 2) {
        jint info[2];
        info[0] = (jint)cinfo.output_width;
        info[1] = (jint)cinfo.output_height;
        (*env)->SetIntArrayRegion(env, outInfo, 0, 2, info);
    }

    /*
     * `output_components` is read *before* `finish_decompress`, because libjpeg resets parts of `cinfo`
     * during teardown and reading it afterwards is how this returns a buffer of the wrong stride.
     */
    const size_t components = (size_t)cinfo.output_components;
    jpeg_finish_decompress(&cinfo);
    jpeg_destroy_decompress(&cinfo);

    result = os_copy_out(env, out, components == 3 ? total : 0);

    free(out);
    free(in);
    return result;
}

/**
 * The message from the last failed operation on this thread, or an empty string.
 *
 * Exists so a decode failure can be reported rather than silently becoming an empty array — the
 * difference between "this file is corrupt" and "the codec is broken" is the message.
 */
JNIEXPORT jstring JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeLastError(
    JNIEnv *env, jobject thiz) {
    (void)thiz;
    return (*env)->NewStringUTF(env, os_error.message);
}

/** Which native build produced this library, so `OS_NATIVE_SOURCE` is observable from a test. */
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

/** The libjpeg-turbo version compiled in, read from the library rather than from a Gradle file. */
JNIEXPORT jstring JNICALL
Java_app_openscanner_engine_imaging_codec_JpegCodec_nativeLibjpegVersion(
    JNIEnv *env, jobject thiz) {
    (void)thiz;
    return (*env)->NewStringUTF(env, LIBJPEG_TURBO_VERSION);
}

/* --------------------------------------------------------------------------------------------- */
/* Streaming encode (M1 1.11-12)                                                                  */
/* --------------------------------------------------------------------------------------------- */

/**
 * A JPEG written to a file a band of rows at a time, so a picture taller than any bitmap a phone can hold can still be made:
 * the long-image export stitches pages one after another into it. Each call sets its own jump point before it touches
 * libjpeg, because the error handler jumps to the calling thread's record and the calls may come from different threads.
 */
typedef struct {
    struct jpeg_compress_struct cinfo;
    struct jpeg_error_mgr jerr;
    FILE *file;
} os_stream;

static void os_stream_free(os_stream *stream) {
    if (stream == NULL) return;
    jpeg_destroy_compress(&stream->cinfo);
    if (stream->file != NULL) fclose(stream->file);
    free(stream);
}

JNIEXPORT jlong JNICALL
Java_app_openscanner_engine_imaging_codec_JpegStreamWriter_nativeBegin(
    JNIEnv *env, jobject thiz, jstring path, jint width, jint height, jint quality) {
    (void)thiz;
    if (path == NULL || width <= 0 || height <= 0 || width > 65500 || height > 65500) return 0;
    os_stream *stream = (os_stream *)calloc(1, sizeof(os_stream));
    if (stream == NULL) return 0;
    const char *file_path = (*env)->GetStringUTFChars(env, path, NULL);
    stream->file = file_path != NULL ? fopen(file_path, "wb") : NULL;
    if (file_path != NULL) (*env)->ReleaseStringUTFChars(env, path, file_path);
    if (stream->file == NULL) {
        free(stream);
        return 0;
    }
    os_error.message[0] = '\0';
    stream->cinfo.err = jpeg_std_error(&stream->jerr);
    stream->jerr.error_exit = os_error_exit;
    stream->jerr.output_message = os_output_message;
    if (setjmp(os_error.jump)) {
        os_stream_free(stream);
        return 0;
    }
    jpeg_create_compress(&stream->cinfo);
    jpeg_stdio_dest(&stream->cinfo, stream->file);
    stream->cinfo.image_width = (JDIMENSION)width;
    stream->cinfo.image_height = (JDIMENSION)height;
    stream->cinfo.input_components = 3;
    stream->cinfo.in_color_space = JCS_RGB;
    jpeg_set_defaults(&stream->cinfo);
    jpeg_set_quality(&stream->cinfo, quality, TRUE);
    jpeg_start_compress(&stream->cinfo, TRUE);
    return (jlong)(intptr_t)stream;
}

JNIEXPORT jboolean JNICALL
Java_app_openscanner_engine_imaging_codec_JpegStreamWriter_nativeWrite(
    JNIEnv *env, jobject thiz, jlong handle, jbyteArray rgb, jint rows) {
    (void)thiz;
    os_stream *stream = (os_stream *)(intptr_t)handle;
    if (stream == NULL || rgb == NULL || rows <= 0) return JNI_FALSE;
    const size_t row_bytes = (size_t)stream->cinfo.image_width * 3u;
    /*
     * Only the rows the picture still has are written, so they are what the array must hold; checked in 64 bits, as a 32-bit
     * `size_t` product of a wide row and a large count wrapped round and let a short array through (M2-015).
     */
    const JDIMENSION left = stream->cinfo.image_height - stream->cinfo.next_scanline;
    if ((uint64_t)rows > (uint64_t)left) rows = (jint)left;
    if (rows <= 0) return JNI_TRUE;
    if ((uint64_t)(*env)->GetArrayLength(env, rgb) < (uint64_t)row_bytes * (uint64_t)rows) return JNI_FALSE;
    jbyte *pixels = (*env)->GetByteArrayElements(env, rgb, NULL);
    if (pixels == NULL) return JNI_FALSE;
    if (setjmp(os_error.jump)) {
        (*env)->ReleaseByteArrayElements(env, rgb, pixels, JNI_ABORT);
        return JNI_FALSE;
    }
    for (jint r = 0; r < rows && stream->cinfo.next_scanline < stream->cinfo.image_height; r++) {
        JSAMPROW row = (JSAMPROW)((unsigned char *)pixels + (size_t)r * row_bytes);
        jpeg_write_scanlines(&stream->cinfo, &row, 1);
    }
    (*env)->ReleaseByteArrayElements(env, rgb, pixels, JNI_ABORT);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_openscanner_engine_imaging_codec_JpegStreamWriter_nativeFinish(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    os_stream *stream = (os_stream *)(intptr_t)handle;
    if (stream == NULL) return JNI_FALSE;
    jboolean ok = JNI_TRUE;
    if (setjmp(os_error.jump)) {
        ok = JNI_FALSE;
    } else if (stream->cinfo.next_scanline < stream->cinfo.image_height) {
        /* Fewer rows than promised: the file would be a broken JPEG, so it is not finished. */
        ok = JNI_FALSE;
    } else {
        jpeg_finish_compress(&stream->cinfo);
    }
    os_stream_free(stream);
    return ok;
}
