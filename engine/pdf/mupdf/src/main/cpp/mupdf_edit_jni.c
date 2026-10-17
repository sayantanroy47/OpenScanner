// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the PDF editor (M3 3.4, FR-SIG-004): places signature images on the pages of an existing PDF.
//
// Kotlin decides what goes where: a page index, a rectangle in points from the page's top-left corner, and a rotation in
// degrees clockwise as the screen shows it. The image comes as PNG bytes, so its alpha is kept. MuPDF does what only it does
// well: it adds the picture as an image XObject (the alpha becomes its SMask), appends a content stream that draws it, and
// writes the change as an incremental update. The caller edits a copy of the document and replaces the original only when
// the save succeeded, so a failure leaves the person's file as it was.
//
// One editor per document, used from one thread at a time. Functions that can fail return 0 for success and a negative
// number otherwise, with the message in lastError().

#include <jni.h>

#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

typedef struct {
    fz_context *ctx;
    pdf_document *doc;
    char *path;
    char error[256];
} PdfEditor;

static void editor_remember(PdfEditor *e) {
    const char *message = fz_caught_message(e->ctx);
    strncpy(e->error, message ? message : "unknown error", sizeof(e->error) - 1);
    e->error[sizeof(e->error) - 1] = '\0';
}

static void editor_fail(PdfEditor *e, const char *message) {
    strncpy(e->error, message, sizeof(e->error) - 1);
    e->error[sizeof(e->error) - 1] = '\0';
}

JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_open(
    JNIEnv *env, jclass clazz, jstring path) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)calloc(1, sizeof(PdfEditor));
    if (e == NULL) return 0;
    e->ctx = fz_new_context(NULL, NULL, 64 << 20);
    if (e->ctx == NULL) {
        free(e);
        return 0;
    }
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (file == NULL) {
        fz_drop_context(e->ctx);
        free(e);
        return 0;
    }
    e->path = strdup(file);
    fz_try(e->ctx) {
        e->doc = pdf_open_document(e->ctx, file);
    }
    fz_catch(e->ctx) {
        editor_remember(e);
    }
    (*env)->ReleaseStringUTFChars(env, path, file);
    return (jlong)(intptr_t)e;
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_lastError(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    return (*env)->NewStringUTF(env, e == NULL ? "no editor" : e->error);
}

JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_pageCount(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL || e->doc == NULL) return -1;
    int count = -1;
    fz_try(e->ctx) {
        count = pdf_count_pages(e->ctx, e->doc);
    }
    fz_catch(e->ctx) {
        editor_remember(e);
    }
    return count;
}

// The matrix that maps the unit square of an image onto the rectangle on the page, in display space (points from the page's
// top-left corner, y down). The image's top row is at v = 1, as PDF draws it. The rectangle turns about its centre by
// `degrees`, clockwise on the screen.
static fz_matrix display_matrix(float x0, float y0, float width, float height, float degrees) {
    float radians = degrees * (float)M_PI / 180.0f;
    float cosine = cosf(radians);
    float sine = sinf(radians);
    float cx = x0 + width / 2.0f;
    float cy = y0 + height / 2.0f;
    fz_matrix m;
    m.a = width * cosine;
    m.b = width * sine;
    m.c = height * sine;
    m.d = -height * cosine;
    m.e = cx - width / 2.0f * cosine - height / 2.0f * sine;
    m.f = cy - width / 2.0f * sine + height / 2.0f * cosine;
    return m;
}

// Draws the PNG `png` over page `pageIndex`. Returns 0, or a negative number with the message in lastError().
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_addImage(
    JNIEnv *env, jclass clazz, jlong handle, jint pageIndex, jbyteArray png, jfloat x0, jfloat y0, jfloat width,
    jfloat height, jfloat degrees) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL || e->doc == NULL) return -1;
    fz_context *ctx = e->ctx;
    pdf_document *doc = e->doc;
    jsize length = (*env)->GetArrayLength(env, png);
    if (length <= 0) {
        editor_fail(e, "the image is empty");
        return -1;
    }
    jbyte *bytes = (*env)->GetByteArrayElements(env, png, NULL);
    if (bytes == NULL) {
        editor_fail(e, "the image could not be read");
        return -1;
    }
    int result = 0;
    fz_buffer *picture_buffer = NULL;
    fz_buffer *content_buffer = NULL;
    fz_image *image = NULL;
    pdf_obj *page = NULL;
    pdf_obj *picture = NULL;
    pdf_obj *stream = NULL;
    fz_var(picture_buffer);
    fz_var(content_buffer);
    fz_var(image);
    fz_var(page);
    fz_var(picture);
    fz_var(stream);
    fz_try(ctx) {
        int count = pdf_count_pages(ctx, doc);
        if (pageIndex < 0 || pageIndex >= count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no such page %d", (int)pageIndex);
        if (!(width > 0.0f) || !(height > 0.0f)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the image has no size");

        page = pdf_resolve_indirect(ctx, pdf_lookup_page_obj(ctx, doc, pageIndex));
        if (page == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the page cannot be read");

        fz_rect box;
        fz_matrix page_ctm;
        pdf_page_obj_transform(ctx, page, &box, &page_ctm);

        // The picture as an image XObject. The PNG's alpha becomes the image's SMask inside pdf_add_image.
        picture_buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)bytes, (size_t)length);
        image = fz_new_image_from_buffer(ctx, picture_buffer);
        picture = pdf_add_image(ctx, doc, image);

        // The page's own resources: when the page inherits them, they are copied so that only this page gains the picture.
        pdf_obj *resources = pdf_dict_get(ctx, page, PDF_NAME(Resources));
        if (resources == NULL) {
            pdf_obj *inherited = pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources));
            if (inherited != NULL) {
                pdf_dict_put_drop(ctx, page, PDF_NAME(Resources), pdf_copy_dict(ctx, inherited));
            } else {
                pdf_dict_put_dict(ctx, page, PDF_NAME(Resources), 4);
            }
            resources = pdf_dict_get(ctx, page, PDF_NAME(Resources));
        }
        if (resources == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the page has no resources");
        pdf_obj *xobjects = pdf_dict_get(ctx, resources, PDF_NAME(XObject));
        if (xobjects == NULL) xobjects = pdf_dict_put_dict(ctx, resources, PDF_NAME(XObject), 4);

        char name[32];
        int n = 0;
        do {
            snprintf(name, sizeof(name), "OsSig%d", n);
            n++;
        } while (pdf_dict_gets(ctx, xobjects, name) != NULL);
        pdf_dict_puts(ctx, xobjects, name, picture);

        // The unit square goes to the rectangle on the page: the display matrix first, then the page's user space. The page
        // matrix maps user space to display space, so its inverse takes display points back to user space.
        fz_matrix display = display_matrix(x0, y0, width, height, degrees);
        fz_matrix user = fz_concat(display, fz_invert_matrix(page_ctm));
        char content[512];
        snprintf(content, sizeof(content), "q %.6f %.6f %.6f %.6f %.6f %.6f cm /%s Do Q\n",
                 user.a, user.b, user.c, user.d, user.e, user.f, name);
        content_buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)content, strlen(content));
        stream = pdf_add_stream(ctx, doc, content_buffer, NULL, 0);

        // The page's content is appended, so what the page already draws is untouched.
        pdf_obj *contents = pdf_dict_get(ctx, page, PDF_NAME(Contents));
        if (contents == NULL) {
            pdf_dict_put(ctx, page, PDF_NAME(Contents), stream);
        } else if (pdf_is_array(ctx, contents)) {
            pdf_array_push(ctx, contents, stream);
        } else {
            pdf_obj *array = pdf_new_array(ctx, doc, 2);
            pdf_array_push(ctx, array, contents);
            pdf_array_push(ctx, array, stream);
            pdf_dict_put_drop(ctx, page, PDF_NAME(Contents), array);
        }
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, stream);
        pdf_drop_obj(ctx, picture);
        fz_drop_image(ctx, image);
        fz_drop_buffer(ctx, content_buffer);
        fz_drop_buffer(ctx, picture_buffer);
    }
    fz_catch(ctx) {
        editor_remember(e);
        result = -1;
    }
    (*env)->ReleaseByteArrayElements(env, png, bytes, JNI_ABORT);
    return result;
}

// Draws the ASCII text `text` on page `pageIndex` in Helvetica (a standard font, so nothing is embedded). The rectangle
// (x0, y0, width, height) in points from the page's top-left corner is the text's box: the text starts at its left edge, its
// size is 70 % of the box's height, and its baseline sits 20 % of the height above the bottom. `degrees` turns the box about its
// centre, as addImage does. `rgb` is 0xRRGGBB. Returns 0, or a negative number with the message in lastError().
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_addText(
    JNIEnv *env, jclass clazz, jlong handle, jint pageIndex, jstring text, jfloat x0, jfloat y0, jfloat width,
    jfloat height, jfloat degrees, jint rgb) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL || e->doc == NULL) return -1;
    fz_context *ctx = e->ctx;
    pdf_document *doc = e->doc;
    const char *chars = (*env)->GetStringUTFChars(env, text, NULL);
    if (chars == NULL) {
        editor_fail(e, "the text cannot be read");
        return -1;
    }
    int result = 0;
    pdf_obj *page = NULL;
    pdf_obj *font = NULL;
    pdf_obj *stream = NULL;
    fz_buffer *content_buffer = NULL;
    fz_var(page);
    fz_var(font);
    fz_var(stream);
    fz_var(content_buffer);
    fz_try(ctx) {
        int count = pdf_count_pages(ctx, doc);
        if (pageIndex < 0 || pageIndex >= count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no such page %d", (int)pageIndex);
        if (!(width > 0.0f) || !(height > 0.0f)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the text box has no size");

        page = pdf_resolve_indirect(ctx, pdf_lookup_page_obj(ctx, doc, pageIndex));
        if (page == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the page cannot be read");

        fz_rect box;
        fz_matrix page_ctm;
        pdf_page_obj_transform(ctx, page, &box, &page_ctm);

        // Helvetica with WinAnsi encoding: a standard font the PDF readers all have.
        font = pdf_add_new_dict(ctx, doc, 4);
        pdf_dict_put(ctx, font, PDF_NAME(Type), PDF_NAME(Font));
        pdf_dict_put(ctx, font, PDF_NAME(Subtype), PDF_NAME(Type1));
        pdf_dict_puts_drop(ctx, font, "BaseFont", pdf_new_name(ctx, "Helvetica"));
        pdf_dict_puts_drop(ctx, font, "Encoding", pdf_new_name(ctx, "WinAnsiEncoding"));
        pdf_obj *font_ref = pdf_add_object_drop(ctx, doc, font);
        font = NULL;

        pdf_obj *resources = pdf_dict_get(ctx, page, PDF_NAME(Resources));
        if (resources == NULL) {
            pdf_obj *inherited = pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources));
            if (inherited != NULL) {
                pdf_dict_put_drop(ctx, page, PDF_NAME(Resources), pdf_copy_dict(ctx, inherited));
            } else {
                pdf_dict_put_dict(ctx, page, PDF_NAME(Resources), 4);
            }
            resources = pdf_dict_get(ctx, page, PDF_NAME(Resources));
        }
        if (resources == NULL) {
            pdf_drop_obj(ctx, font_ref);
            fz_throw(ctx, FZ_ERROR_FORMAT, "the page has no resources");
        }
        pdf_obj *fonts = pdf_dict_get(ctx, resources, PDF_NAME(Font));
        if (fonts == NULL) fonts = pdf_dict_put_dict(ctx, resources, PDF_NAME(Font), 4);

        char name[32];
        int n = 0;
        do {
            snprintf(name, sizeof(name), "OsFont%d", n);
            n++;
        } while (pdf_dict_gets(ctx, fonts, name) != NULL);
        pdf_dict_puts(ctx, fonts, name, font_ref);
        pdf_drop_obj(ctx, font_ref);

        // Text space: points, origin at the box's bottom-left, y up. Dividing by the box size gives the unit square that
        // display_matrix maps onto the box, so the text is laid out in the box and turned with it.
        fz_matrix to_unit = fz_scale(1.0f / width, 1.0f / height);
        fz_matrix display = display_matrix(x0, y0, width, height, degrees);
        fz_matrix user = fz_concat(to_unit, fz_concat(display, fz_invert_matrix(page_ctm)));

        float size = height * 0.7f;
        float baseline = height * 0.2f;
        char escaped[1024];
        size_t out = 0;
        for (const char *p = chars; *p != '\0' && out + 3 < sizeof(escaped); p++) {
            if (*p == '\\' || *p == '(' || *p == ')') escaped[out++] = '\\';
            escaped[out++] = *p;
        }
        escaped[out] = '\0';
        int red = (rgb >> 16) & 0xFF;
        int green = (rgb >> 8) & 0xFF;
        int blue = rgb & 0xFF;
        char content[2048];
        snprintf(content, sizeof(content),
                 "q %.6f %.6f %.6f %.6f %.6f %.6f cm %.4f %.4f %.4f rg BT /%s %.4f Tf 0 %.4f Td (%s) Tj ET Q\n",
                 user.a, user.b, user.c, user.d, user.e, user.f,
                 red / 255.0, green / 255.0, blue / 255.0, name, size, baseline, escaped);
        content_buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)content, strlen(content));
        stream = pdf_add_stream(ctx, doc, content_buffer, NULL, 0);

        pdf_obj *contents = pdf_dict_get(ctx, page, PDF_NAME(Contents));
        if (contents == NULL) {
            pdf_dict_put(ctx, page, PDF_NAME(Contents), stream);
        } else if (pdf_is_array(ctx, contents)) {
            pdf_array_push(ctx, contents, stream);
        } else {
            pdf_obj *array = pdf_new_array(ctx, doc, 2);
            pdf_array_push(ctx, array, contents);
            pdf_array_push(ctx, array, stream);
            pdf_dict_put_drop(ctx, page, PDF_NAME(Contents), array);
        }
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, stream);
        pdf_drop_obj(ctx, font);
        fz_drop_buffer(ctx, content_buffer);
    }
    fz_catch(ctx) {
        editor_remember(e);
        result = -1;
    }
    (*env)->ReleaseStringUTFChars(env, text, chars);
    return result;
}

// Writes the document to `destination`. An incremental save appends the changes to the file the editor was opened from, so
// `destination` must be that same path. A full save writes a new file. Returns 0, or a negative number.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_save(
    JNIEnv *env, jclass clazz, jlong handle, jstring destination, jboolean incremental) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL || e->doc == NULL) return -1;
    const char *target = (*env)->GetStringUTFChars(env, destination, NULL);
    if (target == NULL) {
        editor_fail(e, "the destination cannot be read");
        return -1;
    }
    int result = 0;
    if (incremental && strcmp(target, e->path) != 0) {
        editor_fail(e, "an incremental save must go to the file the document was opened from");
        result = -1;
    } else {
        pdf_write_options options = pdf_default_write_options;
        options.do_incremental = incremental ? 1 : 0;
        fz_try(e->ctx) {
            pdf_save_document(e->ctx, e->doc, target, &options);
        }
        fz_catch(e->ctx) {
            editor_remember(e);
            result = -1;
        }
    }
    (*env)->ReleaseStringUTFChars(env, destination, target);
    return result;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_close(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL) return;
    if (e->doc != NULL) pdf_drop_document(e->ctx, e->doc);
    fz_drop_context(e->ctx);
    free(e->path);
    free(e);
}
