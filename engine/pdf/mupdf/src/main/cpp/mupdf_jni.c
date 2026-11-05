// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the PDF writer (M1 plan 1.11-01..03).
//
// Kotlin does the thinking - it decides the page geometry, builds each page's content stream (the invisible text layer
// included) and the glyphless font - and MuPDF does what only it does well: it owns the object graph, compresses the
// streams that are not already compressed, writes the cross-reference table, and keeps the image bytes exactly as given
// (a JPEG goes in as DCTDecode untouched; a bilevel page is encoded as CCITT Group 4 here).
//
// One PdfWriter per export, used from one thread at a time. The functions return 0 on success, and on failure a
// negative number with the message retrievable through lastError().

#include <jni.h>

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#include "jni_text.h"
#include "text_font.h"

typedef struct {
    fz_context *ctx;
    pdf_document *doc;
    pdf_obj *font;  // the indirect reference to the shared text font, or NULL until it is made
    char error[256];
} PdfWriter;

// Keeps the caught error's message and marks the error handled (fz_catch does not, and the next throw would log the old
// error as unhandled).
static void remember(PdfWriter *w, fz_context *ctx) {
    const char *message = fz_convert_error(ctx, NULL);
    strncpy(w->error, message ? message : "unknown error", sizeof(w->error) - 1);
    w->error[sizeof(w->error) - 1] = '\0';
}

// Copies a Java byte[] into a MuPDF buffer; the caller owns the result.
static fz_buffer *buffer_of(fz_context *ctx, JNIEnv *env, jbyteArray bytes) {
    jsize length = (*env)->GetArrayLength(env, bytes);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (data == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory reading an array");
    fz_buffer *buffer = NULL;
    fz_try(ctx) {
        buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)data, (size_t)length);
    }
    fz_always(ctx) {
        (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
    return buffer;
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_version(JNIEnv *env, jclass clazz) {
    (void)clazz;
    return (*env)->NewStringUTF(env, FZ_VERSION);
}

JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_begin(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    PdfWriter *w = (PdfWriter *)calloc(1, sizeof(PdfWriter));
    if (w == NULL) return 0;
    w->ctx = fz_new_context(NULL, NULL, 32 << 20);
    if (w->ctx == NULL) {
        free(w);
        return 0;
    }
    fz_try(w->ctx) {
        w->doc = pdf_create_document(w->ctx);
    }
    fz_catch(w->ctx) {
        fz_drop_context(w->ctx);
        free(w);
        return 0;
    }
    return (jlong)(intptr_t)w;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_close(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfWriter *w = (PdfWriter *)(intptr_t)handle;
    if (w == NULL) return;
    if (w->font != NULL) pdf_drop_obj(w->ctx, w->font);
    if (w->doc != NULL) pdf_drop_document(w->ctx, (pdf_document *)w->doc);
    fz_drop_context(w->ctx);
    free(w);
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_lastError(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfWriter *w = (PdfWriter *)(intptr_t)handle;
    return os_jstring_of(env, w == NULL ? "no writer" : w->error);
}

// The shared text font: made once per document, in text_font.c, and kept for the pages that draw text with it.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_makeTextFont(
    JNIEnv *env, jclass clazz, jlong handle, jbyteArray program, jbyteArray cidToGid, jbyteArray toUnicode,
    jintArray zeroWidth) {
    (void)clazz;
    PdfWriter *w = (PdfWriter *)(intptr_t)handle;
    int result = 0;
    fz_try(w->ctx) {
        pdf_obj *font = os_make_text_font(w->ctx, w->doc, env, program, cidToGid, toUnicode, zeroWidth);
        if (w->font != NULL) pdf_drop_obj(w->ctx, w->font);
        w->font = font;
    }
    fz_catch(w->ctx) {
        remember(w, w->ctx);
        result = -1;
    }
    return result;
}


// Builds the image XObject for one page and returns the indirect reference (owned by the caller).
//
// kind 0: a JPEG, `components` 1 (grey) or 3 (colour); the bytes are the stream, untouched.
// kind 1: a bilevel page: `data` is 1 bit per pixel, 1 = white (the PDF DeviceGray convention), rows padded to a byte;
//         it is encoded as CCITT Group 4 here.
static pdf_obj *add_image(fz_context *ctx, pdf_document *doc, JNIEnv *env, jint kind, jbyteArray bytes, jint width,
                          jint height, jint components) {
    fz_buffer *buffer = NULL;
    fz_buffer *encoded = NULL;
    pdf_obj *image = NULL;
    fz_var(buffer);
    fz_var(encoded);
    fz_var(image);
    fz_try(ctx) {
        image = pdf_add_new_dict(ctx, doc, 10);
        pdf_dict_put(ctx, image, PDF_NAME(Type), PDF_NAME(XObject));
        pdf_dict_put(ctx, image, PDF_NAME(Subtype), PDF_NAME(Image));
        pdf_dict_put_int(ctx, image, PDF_NAME(Width), width);
        pdf_dict_put_int(ctx, image, PDF_NAME(Height), height);
        if (kind == 0) {
            pdf_dict_put(ctx, image, PDF_NAME(ColorSpace), components == 1 ? PDF_NAME(DeviceGray) : PDF_NAME(DeviceRGB));
            pdf_dict_put_int(ctx, image, PDF_NAME(BitsPerComponent), 8);
            pdf_dict_put(ctx, image, PDF_NAME(Filter), PDF_NAME(DCTDecode));
            buffer = buffer_of(ctx, env, bytes);
            pdf_update_stream(ctx, doc, image, buffer, 1);
        } else {
            pdf_dict_put(ctx, image, PDF_NAME(ColorSpace), PDF_NAME(DeviceGray));
            pdf_dict_put_int(ctx, image, PDF_NAME(BitsPerComponent), 1);
            pdf_dict_put(ctx, image, PDF_NAME(Filter), PDF_NAME(CCITTFaxDecode));
            pdf_obj *parms = pdf_dict_put_dict(ctx, image, PDF_NAME(DecodeParms), 3);
            pdf_dict_put_int(ctx, parms, PDF_NAME(K), -1);
            pdf_dict_put_int(ctx, parms, PDF_NAME(Columns), width);
            pdf_dict_put_int(ctx, parms, PDF_NAME(Rows), height);
            // The encoder reads (width + 7) / 8 bytes a row for `height` rows; a shorter array would be read past its end.
            if (width <= 0 || height <= 0) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a bilevel page has a size");
            if ((size_t)(*env)->GetArrayLength(env, bytes) < ((size_t)width + 7) / 8 * (size_t)height) {
                fz_throw(ctx, FZ_ERROR_ARGUMENT, "the bilevel page is shorter than its size");
            }
            jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
            if (data == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory reading the bilevel page");
            fz_try(ctx) {
                encoded = fz_compress_ccitt_fax_g4(ctx, (const unsigned char *)data, width, height, (width + 7) / 8);
            }
            fz_always(ctx) {
                (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
            }
            fz_catch(ctx) {
                fz_rethrow(ctx);
            }
            pdf_update_stream(ctx, doc, image, encoded, 1);
        }
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, buffer);
        fz_drop_buffer(ctx, encoded);
    }
    fz_catch(ctx) {
        pdf_drop_obj(ctx, image);
        fz_rethrow(ctx);
    }
    return image;
}

// Adds one page: the image, the content stream the caller built, and (when the page has text) the shared font.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_addPage(
    JNIEnv *env, jclass clazz, jlong handle, jint kind, jbyteArray image, jint widthPx, jint heightPx, jint components,
    jfloat widthPt, jfloat heightPt, jbyteArray content, jboolean usesFont) {
    (void)clazz;
    PdfWriter *w = (PdfWriter *)(intptr_t)handle;
    fz_context *ctx = w->ctx;
    pdf_document *doc = w->doc;
    pdf_obj *img = NULL, *resources = NULL, *page = NULL;
    fz_buffer *contents = NULL;
    fz_var(img);
    fz_var(resources);
    fz_var(page);
    fz_var(contents);
    int result = 0;
    fz_try(ctx) {
        if (usesFont && w->font == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the page uses text but no font was made");
        img = add_image(ctx, doc, env, kind, image, widthPx, heightPx, components);
        resources = pdf_new_dict(ctx, doc, 2);
        pdf_obj *xobjects = pdf_dict_put_dict(ctx, resources, PDF_NAME(XObject), 1);
        pdf_dict_puts(ctx, xobjects, "Im0", img);
        if (usesFont) {
            pdf_obj *fonts = pdf_dict_put_dict(ctx, resources, PDF_NAME(Font), 1);
            pdf_dict_puts(ctx, fonts, "F1", w->font);
        }
        contents = buffer_of(ctx, env, content);
        fz_rect box = fz_make_rect(0, 0, widthPt, heightPt);
        page = pdf_add_page(ctx, doc, box, 0, resources, contents);
        pdf_insert_page(ctx, doc, -1, page);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, contents);
        pdf_drop_obj(ctx, img);
        pdf_drop_obj(ctx, resources);
        pdf_drop_obj(ctx, page);
    }
    fz_catch(ctx) {
        remember(w, ctx);
        result = -1;
    }
    return result;
}

// Attaches a file to the document (M1 1.23-03): an embedded-file stream, its file specification, and an entry in the
// catalogue's /Names /EmbeddedFiles tree, which is where every reader looks. Names must arrive in order, as a name tree's
// leaves are sorted; the caller sorts them. No dates are written, so the same attachment is the same bytes.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_attach(
    JNIEnv *env, jclass clazz, jlong handle, jstring name, jstring mime, jbyteArray data) {
    (void)clazz;
    PdfWriter *w = (PdfWriter *)(intptr_t)handle;
    fz_context *ctx = w->ctx;
    pdf_document *doc = w->doc;
    // Standard UTF-8, so a file name with an emoji is written whole (see jni_text.h).
    char *file_name = os_utf8_of(env, name);
    char *mime_type = file_name != NULL ? os_utf8_of(env, mime) : NULL;
    fz_buffer *contents = NULL;
    pdf_obj *spec = NULL;
    int result = 0;
    fz_var(contents);
    fz_var(spec);
    fz_try(ctx) {
        if (file_name == NULL || mime_type == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        contents = buffer_of(ctx, env, data);
        spec = pdf_add_embedded_file(ctx, doc, file_name, mime_type, contents, -1, -1, 0);
        pdf_obj *root = pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root));
        pdf_obj *names = pdf_dict_get(ctx, root, PDF_NAME(Names));
        if (names == NULL) names = pdf_dict_put_dict(ctx, root, PDF_NAME(Names), 1);
        pdf_obj *files = pdf_dict_get(ctx, names, PDF_NAME(EmbeddedFiles));
        if (files == NULL) files = pdf_dict_put_dict(ctx, names, PDF_NAME(EmbeddedFiles), 1);
        pdf_obj *list = pdf_dict_get(ctx, files, PDF_NAME(Names));
        if (list == NULL) list = pdf_dict_put_array(ctx, files, PDF_NAME(Names), 2);
        pdf_array_push_text_string(ctx, list, file_name);
        pdf_array_push(ctx, list, spec);
    }
    fz_always(ctx) {
        // The array holds its own reference; the one pdf_add_embedded_file returned is ours to release, on every path.
        pdf_drop_obj(ctx, spec);
        fz_drop_buffer(ctx, contents);
    }
    fz_catch(ctx) {
        remember(w, ctx);
        result = -1;
    }
    free(file_name);
    free(mime_type);
    return result;
}

// Writes the document. The /ID is the caller's (a hash of the content), so the same input is the same bytes; nothing in
// the file is time-dependent.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdf_save(
    JNIEnv *env, jclass clazz, jlong handle, jstring destination, jstring title, jbyteArray id) {
    (void)clazz;
    PdfWriter *w = (PdfWriter *)(intptr_t)handle;
    fz_context *ctx = w->ctx;
    pdf_document *doc = w->doc;
    char *path = os_utf8_of(env, destination);
    char *name = path != NULL ? os_utf8_of(env, title) : NULL;
    // The length is read before the elements, so a failed GetByteArrayElements is not followed by another JNI call; nor is
    // one made after a failed conversion above, which can leave an OutOfMemoryError pending.
    jsize id_length = 0;
    jbyte *id_bytes = NULL;
    if (name != NULL) {
        id_length = (*env)->GetArrayLength(env, id);
        id_bytes = (*env)->GetByteArrayElements(env, id, NULL);
    }
    int result = 0;
    fz_try(ctx) {
        if (path == NULL || name == NULL || id_bytes == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        pdf_obj *trailer = pdf_trailer(ctx, doc);
        // The trailer's /Info must be an indirect object (ISO 32000-1, 7.5.5), and the catalogue must not carry MuPDF's own copy of
        // it, as mupdf_edit_jni.c output_info does (A4b-006).
        pdf_obj *root = pdf_dict_get(ctx, trailer, PDF_NAME(Root));
        if (root != NULL) pdf_dict_del(ctx, root, PDF_NAME(Info));
        pdf_dict_put_drop(ctx, trailer, PDF_NAME(Info), pdf_add_new_dict(ctx, doc, 4));
        pdf_obj *info = pdf_resolve_indirect(ctx, pdf_dict_get(ctx, trailer, PDF_NAME(Info)));
        pdf_dict_put_text_string(ctx, info, PDF_NAME(Title), name);
        pdf_dict_put_text_string(ctx, info, PDF_NAME(Producer), "OpenScanner");
        pdf_obj *ids = pdf_dict_put_array(ctx, trailer, PDF_NAME(ID), 2);
        pdf_array_push_string(ctx, ids, (const char *)id_bytes, (size_t)id_length);
        pdf_array_push_string(ctx, ids, (const char *)id_bytes, (size_t)id_length);

        pdf_write_options opts = pdf_default_write_options;
        opts.do_compress = 1;
        opts.do_compress_images = 1;
        opts.do_compress_fonts = 1;
        opts.dont_regenerate_id = 1;
        opts.reproducible = 1;
        pdf_save_document(ctx, doc, path, &opts);
    }
    fz_catch(ctx) {
        remember(w, ctx);
        result = -1;
    }
    free(path);
    free(name);
    if (id_bytes != NULL) (*env)->ReleaseByteArrayElements(env, id, id_bytes, JNI_ABORT);
    return result;
}
