// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the PDF reader (M1 plan 1.11-04, 1.12).
//
// Reading is what proves writing: a file the writer produced is opened again with MuPDF's own parser, and the text on each
// page is read back with its boxes. (The platform's PdfRenderer is the second, independent reader in the device tests.)
// The same handle serves the import path of 1.12 - page count, page size, rendering a page to a bitmap.

#include <jni.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "mupdf/fitz.h"
#include "mupdf_reader.h"
#include "mupdf/pdf.h"

#include "jni_text.h"


// Keeps the caught error's message and marks the error handled (fz_catch does not, and the next throw would log the old
// error as unhandled).
static void remember_error(PdfReader *r) {
    const char *message = fz_convert_error(r->ctx, NULL);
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
    char *file = os_utf8_of(env, path);  // standard UTF-8, as MuPDF opens it (see jni_text.h)
    if (file == NULL) {
        // Out of memory with the exception pending: a handle with no document and the reason, as a file that cannot be read gives.
        strncpy(r->error, "out of memory reading the path", sizeof(r->error) - 1);
        return (jlong)(intptr_t)r;
    }
    fz_try(r->ctx) {
        fz_register_document_handlers(r->ctx);
        r->doc = fz_open_document(r->ctx, file);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        // The error stays with the handle so the caller can say why; a handle with no document is still returned.
    }
    free(file);
    return (jlong)(intptr_t)r;
}

// Opens a PDF through a descriptor the caller holds (a content URI another app grants). The descriptor is duplicated, so the
// caller may close its own copy at once; the duplicate is read through a FILE for as long as the document is open. A
// descriptor that cannot be duplicated gives a handle with no document and the reason, as a path that cannot be read does.
JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_openDescriptor(
    JNIEnv *env, jclass clazz, jint fd) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)calloc(1, sizeof(PdfReader));
    if (r == NULL) return 0;
    r->ctx = fz_new_context(NULL, NULL, 64 << 20);
    if (r->ctx == NULL) {
        free(r);
        return 0;
    }
    int copy = dup(fd);
    if (copy < 0) {
        strncpy(r->error, "The file could not be read through its descriptor", sizeof(r->error) - 1);
        return (jlong)(intptr_t)r;
    }
    r->file = fdopen(copy, "rb");
    if (r->file == NULL) {
        close(copy);
        strncpy(r->error, "The file could not be read through its descriptor", sizeof(r->error) - 1);
        return (jlong)(intptr_t)r;
    }
    fz_stream *stream = NULL;
    fz_var(stream);
    fz_try(r->ctx) {
        fz_register_document_handlers(r->ctx);
        stream = fz_open_file_ptr_no_close(r->ctx, r->file);
        r->doc = fz_open_document_with_stream(r->ctx, ".pdf", stream);
    }
    fz_always(r->ctx) {
        // The document keeps its own reference to the stream, so this one is released here either way.
        if (stream != NULL) fz_drop_stream(r->ctx, stream);
    }
    fz_catch(r->ctx) {
        remember_error(r);
    }
    return (jlong)(intptr_t)r;
}

// Tries [password] on an encrypted document. True when the document opens with it (or needs none); false when it refuses it.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_authenticate(
    JNIEnv *env, jclass clazz, jlong handle, jstring password) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || r->doc == NULL) return JNI_FALSE;
    // Standard UTF-8: an AES-256 password is checked as UTF-8, so modified UTF-8 would refuse the right emoji password.
    char *text = os_utf8_of(env, password);
    if (text == NULL) return JNI_FALSE;
    int accepted = 0;
    fz_try(r->ctx) {
        accepted = fz_authenticate_password(r->ctx, r->doc, text);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        accepted = 0;
    }
    free(text);
    return accepted ? JNI_TRUE : JNI_FALSE;
}

// Writes the open PDF to [path], encrypted with AES-256 under an owner password and a user password. A file written this way
// needs [user] to open, and [owner] (or [user]) to open with full rights. Used by the device tests, which make their protected
// fixture at run time; false when the document is not a PDF or the write fails.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_saveEncrypted(
    JNIEnv *env, jclass clazz, jlong handle, jstring path, jstring owner, jstring user) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || r->doc == NULL) return JNI_FALSE;
    pdf_document *pdf = pdf_specifics(r->ctx, r->doc);
    if (pdf == NULL) return JNI_FALSE;
    // Standard UTF-8, so a password with an emoji is the one other readers expect (see jni_text.h). No JNI call follows a
    // failed conversion, which can leave an OutOfMemoryError pending.
    char *destination = os_utf8_of(env, path);
    char *owner_text = destination != NULL ? os_utf8_of(env, owner) : NULL;
    char *user_text = owner_text != NULL ? os_utf8_of(env, user) : NULL;
    if (destination == NULL || owner_text == NULL || user_text == NULL) {
        free(destination);
        free(owner_text);
        free(user_text);
        return JNI_FALSE;
    }
    pdf_write_options opts = pdf_default_write_options;
    opts.do_encrypt = PDF_ENCRYPT_AES_256;
    // The option buffers are 128 bytes and zeroed in the defaults, so a copy that stops one byte short stays terminated.
    strncpy(opts.opwd_utf8, owner_text, sizeof(opts.opwd_utf8) - 1);
    opts.opwd_utf8[sizeof(opts.opwd_utf8) - 1] = '\0';
    strncpy(opts.upwd_utf8, user_text, sizeof(opts.upwd_utf8) - 1);
    opts.upwd_utf8[sizeof(opts.upwd_utf8) - 1] = '\0';
    int written = 0;
    fz_var(written);
    fz_try(r->ctx) {
        pdf_save_document(r->ctx, pdf, destination, &opts);
        written = 1;
    }
    fz_catch(r->ctx) {
        remember_error(r);
        written = 0;
    }
    free(destination);
    free(owner_text);
    free(user_text);
    return written ? JNI_TRUE : JNI_FALSE;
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
    return os_jstring_of(env, r == NULL ? "no reader" : r->error);
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_close(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL) return;
    if (r->doc != NULL) fz_drop_document(r->ctx, r->doc);
    // The document's stream read through this FILE, so the FILE is closed only once the document has let go of it.
    if (r->file != NULL) fclose(r->file);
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
    if (result != NULL) (*env)->SetFloatArrayRegion(env, result, 0, 2, size);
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
        // MuPDF's defaults (mutool's too): text clipped away or outside the page box is not read, as it is not seen.
        fz_init_stext_options(ctx, &options);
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
                                // Grown through temporaries: a failed realloc keeps the old block, which the words found so
                                // far still live in, rather than losing it and leaving a NULL the loop below would read.
                                int grown = capacity * 2;
                                char **moreWords = (char **)realloc(words, sizeof(char *) * grown);
                                if (moreWords == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                                words = moreWords;
                                float *moreBoxes = (float *)realloc(boxes, sizeof(float) * 4 * grown);
                                if (moreBoxes == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                                boxes = moreBoxes;
                                capacity = grown;
                            }
                            buffer[length] = '\0';
                            char *copy = strdup(buffer);
                            if (copy == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                            words[count] = copy;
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
    if (result == NULL) {
        // Out of Java memory: the exception is pending, and the native copies are still released.
        for (int i = 0; i < count; i++) free(words[i]);
        free(words);
        free(boxes);
        return NULL;
    }
    for (int i = 0; i < count; i++) {
        // A word is standard UTF-8 (an emoji is four bytes), so it crosses as UTF-16 (see jni_text.h).
        jstring word = os_jstring_of(env, words[i]);
        jfloatArray box = word != NULL ? (*env)->NewFloatArray(env, 4) : NULL;
        if (box == NULL) {
            // Out of Java memory: the exception is pending, so no further JNI call is made; the native copies are released.
            if (word != NULL) (*env)->DeleteLocalRef(env, word);
            for (int j = i; j < count; j++) free(words[j]);
            free(words);
            free(boxes);
            return NULL;
        }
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

// fz_new_pixmap_from_page drawn under [cookie] (NULL for none), so another thread's abortCookie stops a long draw part way (R06b-013).
// An aborted draw throws FZ_ERROR_ABORT: a part-drawn page is never handed out as if it were the page.
static fz_pixmap *page_pixmap(fz_context *ctx, fz_page *page, fz_matrix ctm, fz_cookie *cookie) {
    fz_irect bbox = fz_round_rect(fz_transform_rect(fz_bound_page(ctx, page), ctm));
    fz_pixmap *pix = fz_new_pixmap_with_bbox(ctx, fz_device_rgb(ctx), bbox, NULL, 0);
    fz_device *dev = NULL;
    fz_var(dev);
    fz_try(ctx) {
        fz_clear_pixmap_with_value(ctx, pix, 0xFF);
        dev = fz_new_draw_device(ctx, ctm, pix);
        fz_run_page(ctx, page, dev, fz_identity, cookie);
        fz_close_device(ctx, dev);
        if (cookie != NULL && cookie->abort) fz_throw(ctx, FZ_ERROR_ABORT, "the drawing was cancelled");
    }
    fz_always(ctx) {
        fz_drop_device(ctx, dev);
    }
    fz_catch(ctx) {
        fz_drop_pixmap(ctx, pix);
        fz_rethrow(ctx);
    }
    return pix;
}

// Page `index` drawn at `dpi` (capped so the long side is no more than `maxEdge` pixels) and encoded as a JPEG. Returns
// Object[]{byte[], int width, int height}, or an empty array when the page cannot be drawn.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_renderJpeg(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint dpi, jint maxEdge, jint quality, jlong cookie) {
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
    // Set inside the try and read in the catch (jpeg) or after it, so kept out of registers across the longjmp.
    fz_var(jpeg);
    fz_var(length);
    fz_var(width);
    fz_var(height);
    fz_try(ctx) {
        page = fz_load_page(ctx, r->doc, index);
        fz_rect bounds = fz_bound_page(ctx, page);
        float pageWidth = bounds.x1 - bounds.x0;
        float pageHeight = bounds.y1 - bounds.y0;
        float scale = (float)dpi / 72.0f;
        float longest = (pageWidth > pageHeight ? pageWidth : pageHeight) * scale;
        if (maxEdge > 0 && longest > (float)maxEdge) scale *= (float)maxEdge / longest;
        pixmap = page_pixmap(ctx, page, fz_scale(scale, scale), (fz_cookie *)(intptr_t)cookie);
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
    if (length > (size_t)INT32_MAX) {
        free(jpeg);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    if (bytes == NULL) {
        // Out of Java memory: the exception is pending for the caller.
        free(jpeg);
        return NULL;
    }
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)jpeg);
    free(jpeg);
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jmethodID box = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jobjectArray result = (*env)->NewObjectArray(env, 3, object_class, NULL);
    if (result == NULL) return NULL;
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
        // pdf_load_name_tree turns each key into a name, and pdf_to_text_string reads only strings, so a name is read as one.
        *name = pdf_is_name(r->ctx, key) ? pdf_to_name(r->ctx, key) : pdf_to_text_string(r->ctx, key);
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
    if (out == NULL) {
        // Out of Java memory: the exception is pending for the caller.
        if (tree != NULL) pdf_drop_obj(r->ctx, tree);
        return NULL;
    }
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
        // A file too large for one Java array is left out, and so is one the JVM has no memory for (which ends the walk).
        jbyteArray bytes = size > (size_t)INT32_MAX ? NULL : (*env)->NewByteArray(env, (jsize)size);
        if (bytes == NULL) {
            fz_drop_buffer(r->ctx, buffer);
            if ((*env)->ExceptionCheck(env)) break;
            continue;
        }
        (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)size, (const jbyte *)data);
        // The name is a text string (UTF-8) or a name (bytes); either way it crosses as UTF-16 (see jni_text.h).
        jstring jname = os_jstring_of(env, name);
        jstring jmedia = jname != NULL ? os_jstring_of(env, media) : NULL;
        if (jmedia == NULL) {
            // Out of Java memory: the exception is pending, which ends the walk.
            if (jname != NULL) (*env)->DeleteLocalRef(env, jname);
            (*env)->DeleteLocalRef(env, bytes);
            fz_drop_buffer(r->ctx, buffer);
            break;
        }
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

static void set_element(JNIEnv *env, jobjectArray out, int index, jobject value);
static jobject box_int(JNIEnv *env, int value);

// The files of the EmbeddedFiles tree without their bytes (R05-014): four objects a file, its name (String, the tree's key, as
// embeddedFiles names it), its media type (String, empty when the stream has none), its size in bytes (Long: /Params /Size, or
// -1 when the file does not say) and its index (Integer), which NativePdfReader.attachmentBytes takes to read that one file. An
// entry with no file stream is left out; the indexes of the others stay their places in the tree. Empty when there is no tree.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_embeddedFileInfo(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || r->doc == NULL) return (*env)->NewObjectArray(env, 0, object_class, NULL);
    fz_context *ctx = r->ctx;
    pdf_obj *tree = NULL;
    int count = 0;
    fz_var(tree);
    fz_var(count);
    fz_try(ctx) {
        pdf_document *pdoc = pdf_specifics(ctx, r->doc);
        if (pdoc != NULL) tree = pdf_load_name_tree(ctx, pdoc, PDF_NAME(EmbeddedFiles));
        if (tree != NULL) count = pdf_dict_len(ctx, tree);
    }
    fz_catch(ctx) {
        remember_error(r);
        count = 0;
    }
    // The entries kept, in tree order, with their values read inside one try each; a damaged entry is left out.
    int listed = 0;
    fz_var(listed);
    int *kept = (int *)calloc((size_t)(count > 0 ? count : 1), sizeof(int));
    int64_t *sizes = (int64_t *)calloc((size_t)(count > 0 ? count : 1), sizeof(int64_t));
    char **names = (char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
    char **media = (char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
    if (kept == NULL || sizes == NULL || names == NULL || media == NULL) count = 0;
    for (int i = 0; i < count; i++) {
        fz_try(ctx) {
            pdf_obj *key = pdf_dict_get_key(ctx, tree, i);
            pdf_obj *spec = pdf_dict_get_val(ctx, tree, i);
            pdf_obj *stream = pdf_dict_get(ctx, pdf_dict_get(ctx, spec, PDF_NAME(EF)), PDF_NAME(F));
            if (stream != NULL) {
                const char *name = pdf_is_name(ctx, key) ? pdf_to_name(ctx, key) : pdf_to_text_string(ctx, key);
                const char *type = pdf_dict_get_name(ctx, stream, PDF_NAME(Subtype));
                pdf_obj *size = pdf_dict_getp(ctx, stream, "Params/Size");
                names[listed] = strdup(name != NULL ? name : "");
                media[listed] = strdup(type != NULL ? type : "");
                if (names[listed] == NULL || media[listed] == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                sizes[listed] = pdf_is_int(ctx, size) ? pdf_to_int64(ctx, size) : -1;
                kept[listed] = i;
                listed++;
            }
        }
        fz_catch(ctx) {
            fz_report_error(ctx);
            if (names != NULL) {
                free(names[listed]);
                names[listed] = NULL;
            }
            if (media != NULL) {
                free(media[listed]);
                media[listed] = NULL;
            }
        }
    }
    if (tree != NULL) pdf_drop_obj(ctx, tree);
    jobjectArray out = (*env)->NewObjectArray(env, 4 * listed, object_class, NULL);
    jclass long_class = out != NULL ? (*env)->FindClass(env, "java/lang/Long") : NULL;
    jmethodID long_of = long_class != NULL ? (*env)->GetStaticMethodID(env, long_class, "valueOf", "(J)Ljava/lang/Long;") : NULL;
    for (int i = 0; i < listed && long_of != NULL; i++) {
        if ((*env)->ExceptionCheck(env)) break;  // out of Java memory: no further JNI call is made
        jstring jname = os_jstring_of(env, names[i]);
        jstring jmedia = jname != NULL ? os_jstring_of(env, media[i]) : NULL;
        if (jmedia == NULL) {
            if (jname != NULL) (*env)->DeleteLocalRef(env, jname);
            break;
        }
        set_element(env, out, 4 * i, jname);
        set_element(env, out, 4 * i + 1, jmedia);
        set_element(env, out, 4 * i + 2, (*env)->CallStaticObjectMethod(env, long_class, long_of, (jlong)sizes[i]));
        set_element(env, out, 4 * i + 3, box_int(env, kept[i]));
    }
    if (long_class != NULL) (*env)->DeleteLocalRef(env, long_class);
    for (int i = 0; i < listed; i++) {
        free(names[i]);
        free(media[i]);
    }
    free(kept);
    free(sizes);
    free(names);
    free(media);
    return out;
}

// Page `index` drawn at `dpi` as raw 8-bit RGB, three bytes a pixel, rows from the top, with no encoding in between. The
// archival path (lossless PNG, TIFF) reads these pixels: a JPEG of the page would already have lost what it keeps. The long
// side is capped at `maxEdge` pixels, or not at all when `maxEdge` is 0. Returns Object[]{byte[], int width, int height},
// or an empty array when the page cannot be drawn.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_renderRgb(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint dpi, jint maxEdge, jlong cookie) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_page *page = NULL;
    fz_pixmap *pixmap = NULL;
    fz_var(page);
    fz_var(pixmap);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    unsigned char *rgb = NULL;
    size_t length = 0;
    int width = 0, height = 0;
    fz_var(rgb);
    fz_var(length);
    fz_var(width);
    fz_var(height);
    fz_try(ctx) {
        page = fz_load_page(ctx, r->doc, index);
        fz_rect bounds = fz_bound_page(ctx, page);
        float pageWidth = bounds.x1 - bounds.x0;
        float pageHeight = bounds.y1 - bounds.y0;
        float scale = (float)dpi / 72.0f;
        float longest = (pageWidth > pageHeight ? pageWidth : pageHeight) * scale;
        if (maxEdge > 0 && longest > (float)maxEdge) scale *= (float)maxEdge / longest;
        // alpha 0: the page is drawn over white and comes back as three components a pixel, with no alpha channel.
        pixmap = page_pixmap(ctx, page, fz_scale(scale, scale), (fz_cookie *)(intptr_t)cookie);
        if (fz_pixmap_components(ctx, pixmap) != 3) fz_throw(ctx, FZ_ERROR_GENERIC, "unexpected pixel layout");
        width = fz_pixmap_width(ctx, pixmap);
        height = fz_pixmap_height(ctx, pixmap);
        int stride = fz_pixmap_stride(ctx, pixmap);
        unsigned char *samples = fz_pixmap_samples(ctx, pixmap);
        size_t row = (size_t)width * 3;
        length = row * (size_t)height;
        rgb = (unsigned char *)malloc(length);
        if (rgb == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (int y = 0; y < height; y++) memcpy(rgb + (size_t)y * row, samples + (size_t)y * stride, row);
    }
    fz_always(ctx) {
        fz_drop_pixmap(ctx, pixmap);
        fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        remember_error(r);
        free(rgb);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    if (length > (size_t)INT32_MAX) {
        // A picture too large for one Java array is refused, rather than cast to a negative size.
        free(rgb);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    if (bytes == NULL) {
        // Out of Java memory: the exception is pending for the caller.
        free(rgb);
        return NULL;
    }
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)rgb);
    free(rgb);
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jmethodID box = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jobjectArray result = (*env)->NewObjectArray(env, 3, object_class, NULL);
    if (result == NULL) return NULL;
    (*env)->SetObjectArrayElement(env, result, 0, bytes);
    (*env)->SetObjectArrayElement(env, result, 1, (*env)->CallStaticObjectMethod(env, integer_class, box, width));
    (*env)->SetObjectArrayElement(env, result, 2, (*env)->CallStaticObjectMethod(env, integer_class, box, height));
    return result;
}

// ---------------------------------------------------------------------------------------------------------------------
// The viewer (M3 3.1): password state, labels, outline, links, display lists, tiles and the text of a page.
//
// Every geometry that crosses this boundary is in points from the page's top-left corner, so Kotlin never needs MuPDF's
// own origin. The functions are called from one thread at a time: the document actor in Kotlin owns the handle.

// Stores `value` in `out` at `index` and releases the local reference to it. A page with hundreds of links or outline
// entries would otherwise hold several local references per entry until the native call returns, and the JVM's table is small.
static void set_element(JNIEnv *env, jobjectArray out, int index, jobject value) {
    (*env)->SetObjectArrayElement(env, out, index, value);
    if (value != NULL) (*env)->DeleteLocalRef(env, value);
}

static jobject box_int(JNIEnv *env, int value) {
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jmethodID valueOf = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jobject boxed = (*env)->CallStaticObjectMethod(env, integer_class, valueOf, (jint)value);
    (*env)->DeleteLocalRef(env, integer_class);
    return boxed;
}

// The page index a URI leads to, or -1 when it is not a page of this document (an external address, or nothing).
static int page_of_uri(PdfReader *r, const char *uri) {
    if (uri == NULL || uri[0] == '\0') return -1;
    int page = -1;
    fz_try(r->ctx) {
        float x = 0, y = 0;
        fz_location location = fz_resolve_link(r->ctx, r->doc, uri, &x, &y);
        page = fz_page_number_from_location(r->ctx, r->doc, location);
    }
    fz_catch(r->ctx) {
        fz_report_error(r->ctx);  // marks the error handled; the link is kept, as one that leads outside
        page = -1;
    }
    return page < 0 ? -1 : page;
}

JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_needsPassword(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || r->doc == NULL) return JNI_FALSE;
    int needs = 0;
    fz_try(r->ctx) {
        needs = fz_needs_password(r->ctx, r->doc);
    }
    fz_catch(r->ctx) {
        remember_error(r);
    }
    return needs ? JNI_TRUE : JNI_FALSE;
}

// The label the page shows (`iv`, `A-3`), or the page's number when the document gives it none.
JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_pageLabel(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    char buffer[128];
    buffer[0] = '\0';
    fz_page *page = NULL;
    fz_var(page);
    fz_try(r->ctx) {
        page = fz_load_page(r->ctx, r->doc, index);
        const char *label = fz_page_label(r->ctx, page, buffer, sizeof(buffer));
        if (label != NULL && label != buffer) {
            strncpy(buffer, label, sizeof(buffer) - 1);
            buffer[sizeof(buffer) - 1] = '\0';
        }
    }
    fz_always(r->ctx) {
        fz_drop_page(r->ctx, page);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        buffer[0] = '\0';
    }
    return os_jstring_of(env, buffer);  // a label is UTF-8 (see jni_text.h)
}

static int count_outline(fz_outline *node) {
    int n = 0;
    for (; node != NULL; node = node->next) n += 1 + count_outline(node->down);
    return n;
}

// Each outline entry as four objects: title (String), depth (Integer), page (Integer, -1 when none) and the external
// address (String, or null when the entry leads to a page).
static void fill_outline(JNIEnv *env, PdfReader *r, fz_outline *node, int depth, jobjectArray out, int *at) {
    for (; node != NULL; node = node->next) {
        // Out of Java memory further down: the exception is pending, so no further JNI call is made.
        if ((*env)->ExceptionCheck(env)) return;
        int page = -1;
        if (node->page.page >= 0) {
            fz_try(r->ctx) {
                page = fz_page_number_from_location(r->ctx, r->doc, node->page);
            }
            fz_catch(r->ctx) {
                fz_report_error(r->ctx);
                page = -1;
            }
        }
        if (page < 0) page = page_of_uri(r, node->uri);
        // Titles and addresses are UTF-8 (an emoji is four bytes), so they cross as UTF-16 (see jni_text.h).
        jstring title = os_jstring_of(env, node->title != NULL ? node->title : "");
        if (title == NULL) return;
        jstring uri = NULL;
        if (page < 0 && node->uri != NULL) {
            uri = os_jstring_of(env, node->uri);
            if (uri == NULL) {
                (*env)->DeleteLocalRef(env, title);
                return;
            }
        }
        set_element(env, out, *at, title);
        set_element(env, out, *at + 1, box_int(env, depth));
        set_element(env, out, *at + 2, box_int(env, page < 0 ? -1 : page));
        set_element(env, out, *at + 3, uri);
        *at += 4;
        fill_outline(env, r, node->down, depth + 1, out, at);
    }
}

JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_outline(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_outline *root = NULL;
    fz_try(r->ctx) {
        root = fz_load_outline(r->ctx, r->doc);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        root = NULL;
    }
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    int count = count_outline(root);
    jobjectArray result = (*env)->NewObjectArray(env, 4 * count, object_class, NULL);
    int at = 0;
    if (result != NULL) fill_outline(env, r, root, 0, result, &at);
    fz_drop_outline(r->ctx, root);
    return result;
}

// The links on a page as three objects each: the box (float[4], points from the top-left), the URI (String) and the page
// it leads to (Integer, -1 when it leads outside the document).
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_links(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_page *page = NULL;
    fz_link *links = NULL;
    fz_rect origin = {0, 0, 0, 0};
    fz_var(page);
    fz_var(links);
    fz_try(r->ctx) {
        page = fz_load_page(r->ctx, r->doc, index);
        origin = fz_bound_page(r->ctx, page);
        links = fz_load_links(r->ctx, page);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        links = NULL;
    }
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    int count = 0;
    for (fz_link *link = links; link != NULL; link = link->next) count++;
    jobjectArray result = (*env)->NewObjectArray(env, 3 * count, object_class, NULL);
    int at = 0;
    for (fz_link *link = result != NULL ? links : NULL; link != NULL; link = link->next) {
        if ((*env)->ExceptionCheck(env)) break;  // out of Java memory: no further JNI call is made
        float box[4] = {
            link->rect.x0 - origin.x0, link->rect.y0 - origin.y0,
            link->rect.x1 - origin.x0, link->rect.y1 - origin.y0,
        };
        jfloatArray rect = (*env)->NewFloatArray(env, 4);
        if (rect == NULL) break;  // out of Java memory: the exception is pending for the caller
        (*env)->SetFloatArrayRegion(env, rect, 0, 4, box);
        int target = page_of_uri(r, link->uri);
        jstring uri = os_jstring_of(env, link->uri != NULL ? link->uri : "");  // a URI is UTF-8 (see jni_text.h)
        if (uri == NULL) {
            (*env)->DeleteLocalRef(env, rect);
            break;
        }
        set_element(env, result, at, rect);
        set_element(env, result, at + 1, uri);
        set_element(env, result, at + 2, box_int(env, target));
        at += 3;
    }
    fz_drop_link(r->ctx, links);
    fz_drop_page(r->ctx, page);
    return result;
}

// A page recorded once as a display list, which tiles are then drawn from at any scale. 0 when the page cannot be read.
JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_displayList(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_page *page = NULL;
    fz_display_list *list = NULL;
    fz_var(page);
    fz_var(list);
    fz_try(r->ctx) {
        page = fz_load_page(r->ctx, r->doc, index);
        list = fz_new_display_list_from_page(r->ctx, page);
    }
    fz_always(r->ctx) {
        fz_drop_page(r->ctx, page);
    }
    fz_catch(r->ctx) {
        remember_error(r);
        fz_drop_display_list(r->ctx, list);
        list = NULL;
    }
    return (jlong)(intptr_t)list;
}

// displayList with a cookie (newCookie): the same recording, which abortCookie stops part-way, so a heavy page (a map, a drawing)
// scrolled past no longer holds the document's actor for its whole recording (R05-013). 0 when the page cannot be read or the
// recording was stopped: a stopped list is incomplete and is never handed out. A 0 cookie records without one, as displayList does.
JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_displayListCancellable(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jlong cookie) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_cookie *ck = (fz_cookie *)(intptr_t)cookie;
    fz_page *page = NULL;
    fz_display_list *list = NULL;
    fz_device *dev = NULL;
    fz_var(page);
    fz_var(list);
    fz_var(dev);
    fz_try(ctx) {
        page = fz_load_page(ctx, r->doc, index);
        list = fz_new_display_list(ctx, fz_bound_page(ctx, page));
        dev = fz_new_list_device(ctx, list);
        fz_run_page(ctx, page, dev, fz_identity, ck);
        fz_close_device(ctx, dev);
        if (ck != NULL && ck->abort) fz_throw(ctx, FZ_ERROR_ABORT, "the recording was cancelled");
    }
    fz_always(ctx) {
        fz_drop_device(ctx, dev);
        fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        remember_error(r);
        fz_drop_display_list(ctx, list);
        list = NULL;
    }
    return (jlong)(intptr_t)list;
}

// ---------------------------------------------------------------- display-list size (R06b-012)

// A device that only adds up what a display list holds: its paths, the glyphs of its text, and each distinct image it draws, so the
// viewer can budget its cache of lists by memory rather than by count. A display list has no public size.
#define OS_SEEN_IMAGES 64
#define OS_NODE_BYTES 32
typedef struct {
    fz_device super;
    size_t bytes;
    fz_image *seen[OS_SEEN_IMAGES];
    int seen_count;
} SizeDevice;

static void size_path(SizeDevice *d, const fz_path *path) {
    d->bytes += OS_NODE_BYTES + (size_t)fz_packed_path_size(path);
}

static void size_text(SizeDevice *d, const fz_text *text) {
    d->bytes += OS_NODE_BYTES;
    for (const fz_text_span *span = text->head; span != NULL; span = span->next) {
        d->bytes += sizeof(fz_text_span) + (size_t)span->len * sizeof(fz_text_item);
    }
}

// An image drawn many times (a tiled pattern) is kept once by the list, so each distinct one is counted once.
static void size_image(fz_context *ctx, SizeDevice *d, fz_image *image) {
    d->bytes += OS_NODE_BYTES;
    for (int i = 0; i < d->seen_count; i++) {
        if (d->seen[i] == image) return;
    }
    if (d->seen_count < OS_SEEN_IMAGES) d->seen[d->seen_count++] = image;
    d->bytes += fz_image_size(ctx, image);
}

static void size_fill_path(fz_context *ctx, fz_device *dev, const fz_path *path, int even_odd, fz_matrix ctm, fz_colorspace *cs,
    const float *color, float alpha, fz_color_params cp) {
    (void)ctx; (void)even_odd; (void)ctm; (void)cs; (void)color; (void)alpha; (void)cp;
    size_path((SizeDevice *)dev, path);
}

static void size_stroke_path(fz_context *ctx, fz_device *dev, const fz_path *path, const fz_stroke_state *stroke, fz_matrix ctm,
    fz_colorspace *cs, const float *color, float alpha, fz_color_params cp) {
    (void)ctx; (void)stroke; (void)ctm; (void)cs; (void)color; (void)alpha; (void)cp;
    size_path((SizeDevice *)dev, path);
}

static void size_clip_path(fz_context *ctx, fz_device *dev, const fz_path *path, int even_odd, fz_matrix ctm, fz_rect scissor) {
    (void)ctx; (void)even_odd; (void)ctm; (void)scissor;
    size_path((SizeDevice *)dev, path);
}

static void size_clip_stroke_path(fz_context *ctx, fz_device *dev, const fz_path *path, const fz_stroke_state *stroke, fz_matrix ctm,
    fz_rect scissor) {
    (void)ctx; (void)stroke; (void)ctm; (void)scissor;
    size_path((SizeDevice *)dev, path);
}

static void size_fill_text(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm, fz_colorspace *cs, const float *color,
    float alpha, fz_color_params cp) {
    (void)ctx; (void)ctm; (void)cs; (void)color; (void)alpha; (void)cp;
    size_text((SizeDevice *)dev, text);
}

static void size_stroke_text(fz_context *ctx, fz_device *dev, const fz_text *text, const fz_stroke_state *stroke, fz_matrix ctm,
    fz_colorspace *cs, const float *color, float alpha, fz_color_params cp) {
    (void)ctx; (void)stroke; (void)ctm; (void)cs; (void)color; (void)alpha; (void)cp;
    size_text((SizeDevice *)dev, text);
}

static void size_clip_text(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm, fz_rect scissor) {
    (void)ctx; (void)ctm; (void)scissor;
    size_text((SizeDevice *)dev, text);
}

static void size_clip_stroke_text(fz_context *ctx, fz_device *dev, const fz_text *text, const fz_stroke_state *stroke, fz_matrix ctm,
    fz_rect scissor) {
    (void)ctx; (void)stroke; (void)ctm; (void)scissor;
    size_text((SizeDevice *)dev, text);
}

static void size_ignore_text(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm) {
    (void)ctx; (void)ctm;
    size_text((SizeDevice *)dev, text);
}

static void size_fill_shade(fz_context *ctx, fz_device *dev, fz_shade *shade, fz_matrix ctm, float alpha, fz_color_params cp) {
    (void)ctx; (void)shade; (void)ctm; (void)alpha; (void)cp;
    ((SizeDevice *)dev)->bytes += 1024;
}

static void size_fill_image(fz_context *ctx, fz_device *dev, fz_image *image, fz_matrix ctm, float alpha, fz_color_params cp) {
    (void)ctm; (void)alpha; (void)cp;
    size_image(ctx, (SizeDevice *)dev, image);
}

static void size_fill_image_mask(fz_context *ctx, fz_device *dev, fz_image *image, fz_matrix ctm, fz_colorspace *cs, const float *color,
    float alpha, fz_color_params cp) {
    (void)ctm; (void)cs; (void)color; (void)alpha; (void)cp;
    size_image(ctx, (SizeDevice *)dev, image);
}

static void size_clip_image_mask(fz_context *ctx, fz_device *dev, fz_image *image, fz_matrix ctm, fz_rect scissor) {
    (void)ctm; (void)scissor;
    size_image(ctx, (SizeDevice *)dev, image);
}

// About how many bytes display list `list` holds: its paths and text, and the images it keeps alive. 0 when it cannot be measured.
JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_displayListBytes(
    JNIEnv *env, jclass clazz, jlong handle, jlong list) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || list == 0) return 0;
    fz_context *ctx = r->ctx;
    SizeDevice *dev = NULL;
    jlong bytes = 0;
    fz_var(dev);
    fz_var(bytes);
    fz_try(ctx) {
        dev = fz_new_derived_device(ctx, SizeDevice);
        dev->super.fill_path = size_fill_path;
        dev->super.stroke_path = size_stroke_path;
        dev->super.clip_path = size_clip_path;
        dev->super.clip_stroke_path = size_clip_stroke_path;
        dev->super.fill_text = size_fill_text;
        dev->super.stroke_text = size_stroke_text;
        dev->super.clip_text = size_clip_text;
        dev->super.clip_stroke_text = size_clip_stroke_text;
        dev->super.ignore_text = size_ignore_text;
        dev->super.fill_shade = size_fill_shade;
        dev->super.fill_image = size_fill_image;
        dev->super.fill_image_mask = size_fill_image_mask;
        dev->super.clip_image_mask = size_clip_image_mask;
        fz_run_display_list(ctx, (fz_display_list *)(intptr_t)list, &dev->super, fz_identity, fz_infinite_rect, NULL);
        fz_close_device(ctx, &dev->super);
        bytes = (jlong)dev->bytes;
    }
    fz_always(ctx) {
        if (dev != NULL) fz_drop_device(ctx, &dev->super);
    }
    fz_catch(ctx) {
        remember_error(r);
        bytes = 0;
    }
    return bytes;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_dropDisplayList(
    JNIEnv *env, jclass clazz, jlong handle, jlong list) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    if (r == NULL || list == 0) return;
    fz_drop_display_list(r->ctx, (fz_display_list *)(intptr_t)list);
}

// A cookie lets another thread stop a render: abortCookie sets it and the render returns early. It is allocated apart from
// the document, so it can be aborted while the document's thread is busy drawing.
JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_newCookie(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    fz_cookie *cookie = (fz_cookie *)calloc(1, sizeof(fz_cookie));
    return (jlong)(intptr_t)cookie;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_abortCookie(
    JNIEnv *env, jclass clazz, jlong cookie) {
    (void)env;
    (void)clazz;
    fz_cookie *c = (fz_cookie *)(intptr_t)cookie;
    if (c != NULL) c->abort = 1;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_freeCookie(
    JNIEnv *env, jclass clazz, jlong cookie) {
    (void)env;
    (void)clazz;
    free((void *)(intptr_t)cookie);
}

// Draws the tile of a display list whose top-left pixel is (tileX, tileY) at `scale` pixels per point, `width` by `height`
// pixels, over white. The result is RGBA, four bytes a pixel, rows from the top. Null when the render was aborted or failed.
JNIEXPORT jbyteArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_renderTile(
    JNIEnv *env, jclass clazz, jlong handle, jlong list, jlong cookie, jfloat scale, jint tileX, jint tileY,
    jint width, jint height) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_display_list *dl = (fz_display_list *)(intptr_t)list;
    fz_cookie *ck = (fz_cookie *)(intptr_t)cookie;
    fz_pixmap *pixmap = NULL;
    fz_device *dev = NULL;
    jbyteArray result = NULL;
    fz_var(pixmap);
    fz_var(dev);
    fz_var(result);
    fz_try(ctx) {
        fz_rect bounds = fz_bound_display_list(ctx, dl);
        fz_matrix ctm = fz_make_matrix(scale, 0, 0, scale, -bounds.x0 * scale - tileX, -bounds.y0 * scale - tileY);
        fz_irect box = {0, 0, width, height};
        pixmap = fz_new_pixmap_with_bbox(ctx, fz_device_rgb(ctx), box, NULL, 1);
        fz_clear_pixmap_with_value(ctx, pixmap, 0xff);
        dev = fz_new_draw_device(ctx, fz_identity, pixmap);
        fz_run_display_list(ctx, dl, dev, ctm, fz_infinite_rect, ck);
        fz_close_device(ctx, dev);
        if (ck == NULL || !ck->abort) {
            int stride = fz_pixmap_stride(ctx, pixmap);
            unsigned char *samples = fz_pixmap_samples(ctx, pixmap);
            // The sizes are computed in size_t and checked against the largest Java array, so a tile too big to hold fails here
            // rather than wrapping an int and leaving a negative-size exception pending in the JVM.
            size_t row = (size_t)width * 4;
            size_t total = row * (size_t)height;
            if (total > 0x7fffffffu) fz_throw(ctx, FZ_ERROR_GENERIC, "tile too large");
            result = (*env)->NewByteArray(env, (jsize)total);
            if (result == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
            for (int y = 0; y < height; y++) {
                (*env)->SetByteArrayRegion(env, result, (jsize)((size_t)y * row), (jsize)row,
                                           (const jbyte *)(samples + (size_t)y * stride));
            }
        }
    }
    fz_always(ctx) {
        fz_drop_device(ctx, dev);
        fz_drop_pixmap(ctx, pixmap);
    }
    fz_catch(ctx) {
        remember_error(r);
        result = NULL;
    }
    return result;
}

// One picture's box, in points from the top-left, grown as needed. Returns 0 when memory runs out.
static int push_box(float **boxes, int *count, int *capacity, fz_rect box, fz_rect origin) {
    if (*count == *capacity) {
        int next = *capacity * 2;
        float *grown = (float *)realloc(*boxes, sizeof(float) * 4 * next);
        if (grown == NULL) return 0;
        *boxes = grown;
        *capacity = next;
    }
    (*boxes)[4 * (*count) + 0] = box.x0 - origin.x0;
    (*boxes)[4 * (*count) + 1] = box.y0 - origin.y0;
    (*boxes)[4 * (*count) + 2] = box.x1 - origin.x0;
    (*boxes)[4 * (*count) + 3] = box.y1 - origin.y0;
    (*count)++;
    return 1;
}

// Appends one character. [bold] is 1 when the character's font is bold, 0 otherwise (the fourth array of pageText).
static int push_char(int **codes, float **boxes, unsigned char **bold, int *count, int *capacity, int code, fz_rect box,
                     fz_rect origin, int is_bold) {
    if (*count == *capacity) {
        int next = *capacity * 2;
        int *grown_codes = (int *)realloc(*codes, sizeof(int) * next);
        if (grown_codes == NULL) return 0;
        *codes = grown_codes;
        float *grown_boxes = (float *)realloc(*boxes, sizeof(float) * 4 * next);
        if (grown_boxes == NULL) return 0;
        *boxes = grown_boxes;
        unsigned char *grown_bold = (unsigned char *)realloc(*bold, (size_t)next);
        if (grown_bold == NULL) return 0;
        *bold = grown_bold;
        *capacity = next;
    }
    (*bold)[*count] = (unsigned char)(is_bold ? 1 : 0);
    (*codes)[*count] = code;
    (*boxes)[4 * (*count) + 0] = box.x0 - origin.x0;
    (*boxes)[4 * (*count) + 1] = box.y0 - origin.y0;
    (*boxes)[4 * (*count) + 2] = box.x1 - origin.x0;
    (*boxes)[4 * (*count) + 3] = box.y1 - origin.y0;
    (*count)++;
    return 1;
}

// The characters of a page in reading order, as two objects: the code points (int[]) and their boxes (float[4] each, in
// points from the top-left). A line ends with the code point 10 and an empty box. Empty when the page cannot be read.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_pageText(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_page *page = NULL;
    fz_stext_page *text = NULL;
    fz_var(page);
    fz_var(text);
    int capacity = 1024, count = 0;
    fz_var(capacity);
    fz_var(count);
    int *codes = (int *)malloc(sizeof(int) * capacity);
    float *boxes = (float *)malloc(sizeof(float) * 4 * capacity);
    // One byte a character: 1 when its font is bold (the fourth array of the result).
    unsigned char *bold = (unsigned char *)malloc(sizeof(unsigned char) * capacity);
    fz_var(codes);
    fz_var(boxes);
    fz_var(bold);
    // The pictures on the page, four floats each, in the same points as the characters.
    int image_capacity = 16, image_count = 0;
    fz_var(image_capacity);
    fz_var(image_count);
    float *images = (float *)malloc(sizeof(float) * 4 * image_capacity);
    fz_var(images);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    if (codes == NULL || boxes == NULL || bold == NULL || images == NULL) {
        free(codes);
        free(boxes);
        free(bold);
        free(images);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    fz_rect origin = {0, 0, 0, 0};
    fz_rect empty = {0, 0, 0, 0};
    fz_try(ctx) {
        page = fz_load_page(ctx, r->doc, index);
        origin = fz_bound_page(ctx, page);
        fz_stext_options options;
        // MuPDF's defaults, which leave out text clipped away or outside the page box (FZ_STEXT_CLIP): a cropped page's hidden words
        // are not found by a search or copied with a selection. Asks for the picture blocks too; they carry no characters, so the
        // text read is the same without them.
        fz_init_stext_options(ctx, &options);
        options.flags |= FZ_STEXT_PRESERVE_IMAGES;
        text = fz_new_stext_page_from_page(ctx, page, &options);
        for (fz_stext_block *block = text->first_block; block; block = block->next) {
            if (block->type == FZ_STEXT_BLOCK_IMAGE) {
                if (!push_box(&images, &image_count, &image_capacity, block->bbox, origin))
                    fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                continue;
            }
            if (block->type != FZ_STEXT_BLOCK_TEXT) continue;
            for (fz_stext_line *line = block->u.t.first_line; line; line = line->next) {
                for (fz_stext_char *ch = line->first_char; ch; ch = ch->next) {
                    fz_rect q = fz_rect_from_quad(ch->quad);
                    int is_bold = ch->font != NULL && fz_font_is_bold(ctx, ch->font);
                    if (!push_char(&codes, &boxes, &bold, &count, &capacity, ch->c, q, origin, is_bold))
                        fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                }
                if (!push_char(&codes, &boxes, &bold, &count, &capacity, 10, empty, origin, 0))
                    fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
            }
        }
    }
    fz_always(ctx) {
        fz_drop_stext_page(ctx, text);
        fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        remember_error(r);
        count = 0;
        image_count = 0;
    }
    jobjectArray result = (*env)->NewObjectArray(env, 4, object_class, NULL);
    jintArray code_array = result != NULL ? (*env)->NewIntArray(env, count) : NULL;
    jfloatArray box_array = code_array != NULL ? (*env)->NewFloatArray(env, 4 * count) : NULL;
    jfloatArray image_array = box_array != NULL ? (*env)->NewFloatArray(env, 4 * image_count) : NULL;
    jbyteArray bold_array = image_array != NULL ? (*env)->NewByteArray(env, count) : NULL;
    if (bold_array == NULL) {
        // Out of Java memory: the exception is pending for the caller, and the native copies are still released.
        free(codes);
        free(boxes);
        free(bold);
        free(images);
        return NULL;
    }
    if (count > 0) {
        (*env)->SetIntArrayRegion(env, code_array, 0, count, codes);
        (*env)->SetFloatArrayRegion(env, box_array, 0, 4 * count, boxes);
        (*env)->SetByteArrayRegion(env, bold_array, 0, count, (const jbyte *)bold);
    }
    if (image_count > 0) {
        (*env)->SetFloatArrayRegion(env, image_array, 0, 4 * image_count, images);
    }
    (*env)->SetObjectArrayElement(env, result, 0, code_array);
    (*env)->SetObjectArrayElement(env, result, 1, box_array);
    (*env)->SetObjectArrayElement(env, result, 2, image_array);
    (*env)->SetObjectArrayElement(env, result, 3, bold_array);
    free(codes);
    free(boxes);
    free(bold);
    free(images);
    return result;
}
