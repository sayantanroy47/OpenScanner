// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the PDF reader (M1 plan 1.11-04, 1.12).
//
// Reading is what proves writing: a file the writer produced is opened again with MuPDF's own parser, and the text on each
// page is read back with its boxes. (The platform's PdfRenderer is the second, independent reader in the device tests.)
// The same handle serves the import path of 1.12 - page count, page size, rendering a page to a bitmap.

#include <jni.h>

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

typedef struct {
    fz_context *ctx;
    fz_document *doc;
    char error[256];
} PdfReader;

static void remember_error(PdfReader *r) {
    const char *message = fz_caught_message(r->ctx);
    strncpy(r->error, message ? message : "unknown error", sizeof(r->error) - 1);
    r->error[sizeof(r->error) - 1] = '\0';
}

JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_open(
    JNIEnv *env, jclass clazz, jstring path) {
    (void)clazz;
    PdfReader *r = (PdfReader *)calloc(1, sizeof(PdfReader));
    if (r == NULL) return 0;
    r->ctx = fz_new_context(NULL, NULL, 64 << 20);
    if (r->ctx == NULL) {
        free(r);
        return 0;
    }
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    fz_try(r->ctx) {
        fz_register_document_handlers(r->ctx);
        r->doc = fz_open_document(r->ctx, file);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        // The error stays with the handle so the caller can say why; a handle with no document is still returned.
    }
    (*env)->ReleaseStringUTFChars(env, path, file);
    return (jlong)(intptr_t)r;
}

JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_isOpen(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    return r != NULL && r->doc != NULL ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_lastError(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    return (*env)->NewStringUTF(env, r == NULL ? "no reader" : r->error);
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_close(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL) return;
    if (r->doc != NULL) fz_drop_document(r->ctx, r->doc);
    fz_drop_context(r->ctx);
    free(r);
}

JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_pageCount(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    int count = -1;
    fz_try(r->ctx) {
        count = fz_count_pages(r->ctx, r->doc);
    }
    fz_catch(r->ctx) {
        remember_error(r);
    }
    return count;
}

// The page's width and height in points, as a float[2]; empty when the page cannot be loaded.
JNIEXPORT jfloatArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_pageSize(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_page *page = NULL;
    float size[2] = {0, 0};
    fz_var(page);
    fz_try(r->ctx) {
        page = fz_load_page(r->ctx, r->doc, index);
        fz_rect box = fz_bound_page(r->ctx, page);
        size[0] = box.x1 - box.x0;
        size[1] = box.y1 - box.y0;
    }
    fz_always(r->ctx) {
        fz_drop_page(r->ctx, page);
    }
    fz_catch(r->ctx) {
        remember_error(r);
    }
    jfloatArray result = (*env)->NewFloatArray(env, 2);
    (*env)->SetFloatArrayRegion(env, result, 0, 2, size);
    return result;
}

static int is_space(int c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == 0xA0 || c == 0x3000;
}

// Every word on a page, as Object[]: String, float[4] (x0, y0, x1, y1 in points from the top-left), String, float[4], ...
// A word is a run of non-space characters on one line.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_words(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_page *page = NULL;
    fz_stext_page *text = NULL;
    fz_var(page);
    fz_var(text);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result = NULL;
    int capacity = 256, count = 0;
    char **words = (char **)malloc(sizeof(char *) * capacity);
    float *boxes = (float *)malloc(sizeof(float) * 4 * capacity);
    fz_var(words);
    fz_var(boxes);
    fz_var(count);
    fz_var(capacity);
    if (words == NULL || boxes == NULL) {
        free(words);
        free(boxes);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    fz_try(ctx) {
        page = fz_load_page(ctx, r->doc, index);
        fz_stext_options options;
        memset(&options, 0, sizeof(options));
        text = fz_new_stext_page_from_page(ctx, page, &options);
        for (fz_stext_block *block = text->first_block; block; block = block->next) {
            if (block->type != FZ_STEXT_BLOCK_TEXT) continue;
            for (fz_stext_line *line = block->u.t.first_line; line; line = line->next) {
                char buffer[512];
                int length = 0;
                float x0 = 0, y0 = 0, x1 = 0, y1 = 0;
                int open = 0;
                for (fz_stext_char *ch = line->first_char;; ch = ch->next) {
                    int boundary = ch == NULL || is_space(ch->c);
                    if (boundary) {
                        if (open && length > 0) {
                            if (count == capacity) {
                                capacity *= 2;
                                words = (char **)realloc(words, sizeof(char *) * capacity);
                                boxes = (float *)realloc(boxes, sizeof(float) * 4 * capacity);
                                if (words == NULL || boxes == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                            }
                            buffer[length] = '\0';
                            words[count] = strdup(buffer);
                            boxes[4 * count + 0] = x0;
                            boxes[4 * count + 1] = y0;
                            boxes[4 * count + 2] = x1;
                            boxes[4 * count + 3] = y1;
                            count++;
                        }
                        length = 0;
                        open = 0;
                        if (ch == NULL) break;
                        continue;
                    }
                    fz_rect q = fz_rect_from_quad(ch->quad);
                    if (!open) {
                        x0 = q.x0;
                        y0 = q.y0;
                        x1 = q.x1;
                        y1 = q.y1;
                        open = 1;
                    } else {
                        if (q.x0 < x0) x0 = q.x0;
                        if (q.y0 < y0) y0 = q.y0;
                        if (q.x1 > x1) x1 = q.x1;
                        if (q.y1 > y1) y1 = q.y1;
                    }
                    if (length + 4 < (int)sizeof(buffer)) length += fz_runetochar(buffer + length, ch->c);
                }
            }
        }
    }
    fz_always(ctx) {
        fz_drop_stext_page(ctx, text);
        fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        remember_error(r);
    }
    result = (*env)->NewObjectArray(env, 2 * count, object_class, NULL);
    for (int i = 0; i < count; i++) {
        jstring word = (*env)->NewStringUTF(env, words[i]);
        jfloatArray box = (*env)->NewFloatArray(env, 4);
        (*env)->SetFloatArrayRegion(env, box, 0, 4, boxes + 4 * i);
        (*env)->SetObjectArrayElement(env, result, 2 * i, word);
        (*env)->SetObjectArrayElement(env, result, 2 * i + 1, box);
        (*env)->DeleteLocalRef(env, word);
        (*env)->DeleteLocalRef(env, box);
        free(words[i]);
    }
    free(words);
    free(boxes);
    return result;
}

// Page `index` drawn at `dpi` (capped so the long side is no more than `maxEdge` pixels) and encoded as a JPEG. Returns
// Object[]{byte[], int width, int height}, or an empty array when the page cannot be drawn.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_renderJpeg(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint dpi, jint maxEdge, jint quality) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_page *page = NULL;
    fz_pixmap *pixmap = NULL;
    fz_buffer *encoded = NULL;
    fz_var(page);
    fz_var(pixmap);
    fz_var(encoded);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    unsigned char *jpeg = NULL;
    size_t length = 0;
    int width = 0, height = 0;
    fz_try(ctx) {
        page = fz_load_page(ctx, r->doc, index);
        fz_rect bounds = fz_bound_page(ctx, page);
        float pageWidth = bounds.x1 - bounds.x0;
        float pageHeight = bounds.y1 - bounds.y0;
        float scale = (float)dpi / 72.0f;
        float longest = (pageWidth > pageHeight ? pageWidth : pageHeight) * scale;
        if (maxEdge > 0 && longest > (float)maxEdge) scale *= (float)maxEdge / longest;
        pixmap = fz_new_pixmap_from_page(ctx, page, fz_scale(scale, scale), fz_device_rgb(ctx), 0);
        width = fz_pixmap_width(ctx, pixmap);
        height = fz_pixmap_height(ctx, pixmap);
        encoded = fz_new_buffer_from_pixmap_as_jpeg(ctx, pixmap, fz_default_color_params, quality, 0);
        unsigned char *data = NULL;
        length = fz_buffer_storage(ctx, encoded, &data);
        jpeg = (unsigned char *)malloc(length);
        if (jpeg == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        memcpy(jpeg, data, length);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, encoded);
        fz_drop_pixmap(ctx, pixmap);
        fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        remember_error(r);
        free(jpeg);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)jpeg);
    free(jpeg);
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jmethodID box = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jobjectArray result = (*env)->NewObjectArray(env, 3, object_class, NULL);
    (*env)->SetObjectArrayElement(env, result, 0, bytes);
    (*env)->SetObjectArrayElement(env, result, 1, (*env)->CallStaticObjectMethod(env, integer_class, box, width));
    (*env)->SetObjectArrayElement(env, result, 2, (*env)->CallStaticObjectMethod(env, integer_class, box, height));
    return result;
}

// The bytes of one embedded file, and its name and media type, read from the EmbeddedFiles tree (M2 6.2-02, FR-CNV-015).
// MuPDF decodes the stream (its filters are applied), so the bytes are the file as the producer attached it. Returns NULL when the
// entry has no stream or cannot be read; *name is set to the tree's key and *media to the stream's /Subtype, or to "".
static fz_buffer *load_embedded(PdfReader *r, pdf_obj *tree, int index, const char **name, const char **media) {
    fz_buffer *buffer = NULL;
    fz_var(buffer);
    fz_try(r->ctx) {
        pdf_obj *key = pdf_dict_get_key(r->ctx, tree, index);
        pdf_obj *spec = pdf_dict_get_val(r->ctx, tree, index);
        *name = pdf_to_text_string(r->ctx, key);
        if (spec != NULL) {
            pdf_obj *embedded = pdf_dict_get(r->ctx, spec, PDF_NAME(EF));
            pdf_obj *stream = embedded != NULL ? pdf_dict_get(r->ctx, embedded, PDF_NAME(F)) : NULL;
            if (stream != NULL) {
                buffer = pdf_load_stream(r->ctx, stream);
                pdf_obj *subtype = pdf_dict_get(r->ctx, stream, PDF_NAME(Subtype));
                *media = subtype != NULL ? pdf_to_name(r->ctx, subtype) : "";
            }
        }
    }
    fz_catch(r->ctx) {
        remember_error(r);
        fz_drop_buffer(r->ctx, buffer);
        buffer = NULL;
    }
    return buffer;
}

// Every file in the PDF's EmbeddedFiles tree, flattened as Object[]: for each file its name (String), its media type (String, empty
// when the stream has none) and its bytes (byte[]). A PDF with no tree, or one that cannot be read, gives an empty array.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_embeddedFiles(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || r->doc == NULL) return (*env)->NewObjectArray(env, 0, object_class, NULL);

    pdf_document *pdoc = NULL;
    pdf_obj *tree = NULL;
    int count = 0;
    fz_var(pdoc);
    fz_var(tree);
    fz_try(r->ctx) {
        pdoc = pdf_specifics(r->ctx, r->doc);
        if (pdoc != NULL) tree = pdf_load_name_tree(r->ctx, pdoc, PDF_NAME(EmbeddedFiles));
        if (tree != NULL) count = pdf_dict_len(r->ctx, tree);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        count = 0;
    }

    jobjectArray out = (*env)->NewObjectArray(env, count * 3, object_class, NULL);
    for (int i = 0; i < count; i++) {
        const char *name = NULL;
        const char *media = "";
        fz_buffer *buffer = load_embedded(r, tree, i, &name, &media);
        if (buffer == NULL || name == NULL) {
            fz_drop_buffer(r->ctx, buffer);
            continue;
        }
        unsigned char *data = NULL;
        size_t size = fz_buffer_storage(r->ctx, buffer, &data);
        jbyteArray bytes = (*env)->NewByteArray(env, (jsize)size);
        (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)size, (const jbyte *)data);
        jstring jname = (*env)->NewStringUTF(env, name);
        jstring jmedia = (*env)->NewStringUTF(env, media);
        (*env)->SetObjectArrayElement(env, out, i * 3, jname);
        (*env)->SetObjectArrayElement(env, out, i * 3 + 1, jmedia);
        (*env)->SetObjectArrayElement(env, out, i * 3 + 2, bytes);
        (*env)->DeleteLocalRef(env, jname);
        (*env)->DeleteLocalRef(env, jmedia);
        (*env)->DeleteLocalRef(env, bytes);
        fz_drop_buffer(r->ctx, buffer);
    }
    if (tree != NULL) pdf_drop_obj(r->ctx, tree);
    return out;
}
