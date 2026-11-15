// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the PDF editor (M3 5.2, FR-OCR-015, FR-PDF-022).
//
// An editor opens an existing file and changes it in memory: an invisible text layer on a page, the bookmark tree, the page
// labels. Saving is incremental: the changed objects are appended to the file, so the bytes already there stay as they were.
// The caller edits a copy, so the original is untouched until the copy is ready. One editor per file, used from one thread at
// a time.
//
// Functions that can fail return 0 for success and a negative number otherwise, with the message in lastError(). The open
// and count functions return a handle and a page count, and -1 for a count that could not be read.

#include <jni.h>

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#include "incremental_save.h"
#include "jni_text.h"
#include "text_font.h"

// The resource name the editor gives the shared text font on each page it writes text to.
#define EDIT_FONT_NAME "OSF1"

typedef struct {
    fz_context *ctx;
    pdf_document *doc;
    char *path;     // the file, which the incremental save appends to
    pdf_obj *font;  // the shared text font, once made by makeFont
    char error[256];
} PdfEdit;

// Keeps the caught error's message and marks the error handled (fz_catch does not, and the next throw would log the old
// error as unhandled).
static void remember_edit_error(PdfEdit *e) {
    const char *message = fz_convert_error(e->ctx, NULL);
    strncpy(e->error, message ? message : "unknown error", sizeof(e->error) - 1);
    e->error[sizeof(e->error) - 1] = '\0';
}

static PdfEdit *edit_of(jlong handle) {
    return (PdfEdit *)(intptr_t)handle;
}

// A content stream made from [buffer] (copied in by the stream), appended to [array].
static void push_stream(fz_context *ctx, pdf_document *doc, pdf_obj *array, fz_buffer *buffer) {
    pdf_obj *stream = NULL;
    fz_var(stream);
    fz_try(ctx) {
        stream = pdf_add_new_dict(ctx, doc, 1);
        pdf_update_stream(ctx, doc, stream, buffer, 0);
        pdf_array_push(ctx, array, stream);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, stream);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// Element [index] of a Java byte[][] as a NUL-terminated copy the caller frees, or NULL when it is missing or memory ran out.
// The bytes are copied with GetByteArrayRegion, so nothing is pinned and nothing uninitialised is ever returned.
static char *copy_utf8(JNIEnv *env, jobjectArray array, int index) {
    jbyteArray bytes = (jbyteArray)(*env)->GetObjectArrayElement(env, array, index);
    if (bytes == NULL) return NULL;
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *copy = (char *)malloc((size_t)length + 1);
    if (copy != NULL) {
        (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *)copy);
        copy[length] = '\0';
    }
    (*env)->DeleteLocalRef(env, bytes);
    return copy;
}

JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_open(JNIEnv *env, jclass clazz, jstring file) {
    (void)clazz;
    PdfEdit *e = (PdfEdit *)calloc(1, sizeof(PdfEdit));
    if (e == NULL) return 0;
    e->ctx = fz_new_context(NULL, NULL, 32 << 20);
    if (e->ctx == NULL) {
        free(e);
        return 0;
    }
    e->path = os_utf8_of(env, file);  // standard UTF-8, as MuPDF opens it (see jni_text.h)
    if (e->path == NULL) {
        fz_drop_context(e->ctx);
        free(e);
        return 0;
    }
    fz_try(e->ctx) {
        e->doc = pdf_open_document(e->ctx, e->path);
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
        e->doc = NULL;
    }
    return (jlong)(intptr_t)e;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_close(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL) return;
    if (e->font != NULL) pdf_drop_obj(e->ctx, e->font);
    if (e->doc != NULL) pdf_drop_document(e->ctx, e->doc);
    fz_drop_context(e->ctx);
    free(e->path);
    free(e);
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_lastError(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    return os_jstring_of(env, e == NULL ? "no editor" : e->error);
}

JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_pageCount(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return -1;
    volatile int count = -1;
    fz_try(e->ctx) {
        count = pdf_count_pages(e->ctx, e->doc);
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
    }
    return count;
}

// True when the document cannot be read until a password is given (R10c-011). An editor of such a file is refused until authenticate
// accepts one: its strings and streams would otherwise be read and written with the wrong key.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_needsPassword(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return JNI_FALSE;
    int needs = 0;
    fz_try(e->ctx) {
        needs = pdf_needs_password(e->ctx, e->doc);
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
    }
    return needs ? JNI_TRUE : JNI_FALSE;
}

// Tries [password] on the document; true when it opens it. The password is not kept here.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_authenticate(
    JNIEnv *env, jclass clazz, jlong handle, jstring password) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return JNI_FALSE;
    // Standard UTF-8, as the reader checks it: an AES-256 password is UTF-8.
    char *text = os_utf8_of(env, password);
    if (text == NULL) return JNI_FALSE;
    int accepted = 0;
    fz_try(e->ctx) {
        accepted = pdf_authenticate_password(e->ctx, e->doc, text);
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
        accepted = 0;
    }
    free(text);
    return accepted ? JNI_TRUE : JNI_FALSE;
}

// True when the file is encrypted (it has an /Encrypt dictionary), with or without a password to open it. The incremental save keeps
// the encryption; a caller that writes the file anew must not, so it asks here first.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_encrypted(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return JNI_FALSE;
    int encrypted = 0;
    fz_try(e->ctx) {
        encrypted = pdf_dict_get(e->ctx, pdf_trailer(e->ctx, e->doc), PDF_NAME(Encrypt)) != NULL;
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
    }
    return encrypted ? JNI_TRUE : JNI_FALSE;
}

// Makes the shared text font inside the document, once. Pages added with addTextLayer draw their text with it.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_makeFont(
    JNIEnv *env, jclass clazz, jlong handle, jbyteArray program, jbyteArray cidToGid, jbyteArray toUnicode,
    jintArray zeroWidth) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    // An editor whose file did not open has no document, and MuPDF would be handed a null one (M2-011).
    if (e == NULL || e->doc == NULL) return -1;
    int result = 0;
    fz_try(e->ctx) {
        pdf_obj *font = os_make_text_font(e->ctx, e->doc, env, program, cidToGid, toUnicode, zeroWidth);
        if (e->font != NULL) pdf_drop_obj(e->ctx, e->font);
        e->font = font;
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
        result = -1;
    }
    return result;
}

// Adds the content stream [content] (the invisible text of one page, drawn with /OSF1) to page [pageIndex]. The page's
// resources are copied before they are changed, so a resource dictionary shared with other pages is not altered for them,
// and the page's own content is kept: `q` before it and `Q` after, so the text starts from a clean graphics state.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_addTextLayer(
    JNIEnv *env, jclass clazz, jlong handle, jint pageIndex, jbyteArray content) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return -1;  // no document to write to (M2-011)
    fz_context *ctx = e->ctx;
    pdf_document *doc = e->doc;
    pdf_obj *resources = NULL, *fonts = NULL, *array = NULL;
    fz_buffer *text = NULL, *words = NULL, *open = NULL, *close = NULL;
    fz_var(resources);
    fz_var(fonts);
    fz_var(array);
    fz_var(text);
    fz_var(words);
    fz_var(open);
    fz_var(close);
    int result = 0;
    fz_try(ctx) {
        if (e->font == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the text font was not made");
        if (pageIndex < 0 || pageIndex >= pdf_count_pages(ctx, doc)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", pageIndex);
        // Borrowed from the page tree, as the page tree keeps it.
        pdf_obj *page = pdf_lookup_page_obj(ctx, doc, pageIndex);

        pdf_obj *inherited = pdf_dict_gets_inheritable(ctx, page, "Resources");
        resources = inherited != NULL ? pdf_copy_dict(ctx, inherited) : pdf_new_dict(ctx, doc, 4);
        pdf_dict_put(ctx, page, PDF_NAME(Resources), resources);
        pdf_obj *existing = pdf_dict_get(ctx, resources, PDF_NAME(Font));
        fonts = existing != NULL ? pdf_copy_dict(ctx, existing) : pdf_new_dict(ctx, doc, 4);
        pdf_dict_put(ctx, resources, PDF_NAME(Font), fonts);
        pdf_dict_puts(ctx, fonts, EDIT_FONT_NAME, e->font);

        pdf_obj *contents = pdf_dict_get(ctx, page, PDF_NAME(Contents));
        array = pdf_new_array(ctx, doc, 4);
        open = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)"q\n", 2);
        push_stream(ctx, doc, array, open);
        if (contents != NULL) {
            if (pdf_is_array(ctx, contents)) {
                int n = pdf_array_len(ctx, contents);
                for (int i = 0; i < n; i++) pdf_array_push(ctx, array, pdf_array_get(ctx, contents, i));
            } else {
                pdf_array_push(ctx, array, contents);
            }
        }
        close = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)"Q\n", 2);
        push_stream(ctx, doc, array, close);
        // The words are laid out in display space (the rendered page: /Rotate and the CropBox origin applied, y up from the
        // bottom of what is shown), which is where the OCR read them. The appended stream is drawn in the page's default user
        // space, so it starts with the inverse of the display transform; without it a rotated page, or one whose box does not
        // start at 0,0, gets its text turned against the picture or shifted off it.
        fz_rect box;
        fz_matrix ctm;
        pdf_page_obj_transform(ctx, page, &box, &ctm);
        fz_rect shown = fz_transform_rect(box, ctm);
        fz_matrix flip = fz_make_matrix(1, 0, 0, -1, shown.x0, shown.y1);
        fz_matrix toUser = fz_concat(flip, fz_invert_matrix(ctm));
        text = fz_new_buffer(ctx, 128);
        fz_append_printf(ctx, text, "q\n%g %g %g %g %g %g cm\n", toUser.a, toUser.b, toUser.c, toUser.d, toUser.e, toUser.f);
        words = os_buffer_of(ctx, env, content);
        fz_append_buffer(ctx, text, words);
        fz_append_string(ctx, text, "Q\n");
        push_stream(ctx, doc, array, text);
        pdf_dict_put(ctx, page, PDF_NAME(Contents), array);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, resources);
        pdf_drop_obj(ctx, fonts);
        pdf_drop_obj(ctx, array);
        fz_drop_buffer(ctx, text);
        fz_drop_buffer(ctx, words);
        fz_drop_buffer(ctx, open);
        fz_drop_buffer(ctx, close);
    }
    fz_catch(ctx) {
        remember_edit_error(e);
        result = -1;
    }
    return result;
}

// Replaces the bookmark tree. [titles] are the UTF-8 titles, [pages] each entry's page (or -1 for none), and [links] the
// tree as six runs of count (parent, previous, next, first, last, descendants) followed by the top level's first, last and
// count: the layout OutlineLinks produces. An empty list removes the outline.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_setOutline(
    JNIEnv *env, jclass clazz, jlong handle, jobjectArray titles, jintArray pages, jintArray links) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return -1;  // no document to write to (M2-011)
    fz_context *ctx = e->ctx;
    pdf_document *doc = e->doc;
    int result = 0;
    jsize count = (*env)->GetArrayLength(env, titles);
    int n = (int)count;

    // Everything the JNI owns is copied out before the protected region, so an error there leaves nothing to release.
    char **names = (char **)calloc(n > 0 ? n : 1, sizeof(char *));
    pdf_obj **items = (pdf_obj **)calloc(n > 0 ? n : 1, sizeof(pdf_obj *));
    jint *pageArray = (*env)->GetIntArrayElements(env, pages, NULL);
    jint *linkArray = (*env)->GetIntArrayElements(env, links, NULL);
    if (names == NULL || items == NULL || pageArray == NULL || linkArray == NULL) {
        if (names) free(names);
        if (items) free(items);
        if (pageArray) (*env)->ReleaseIntArrayElements(env, pages, pageArray, JNI_ABORT);
        if (linkArray) (*env)->ReleaseIntArrayElements(env, links, linkArray, JNI_ABORT);
        strncpy(e->error, "out of memory writing the outline", sizeof(e->error) - 1);
        return -1;
    }
    for (int i = 0; i < n; i++) names[i] = copy_utf8(env, titles, i);

    pdf_obj *outlines = NULL;
    fz_var(outlines);
    fz_try(ctx) {
        // The tree comes from Kotlin's OutlineLinks. An index outside the list would read past `items`, so a tree whose arrays are
        // too short, or that names an entry it does not have, is refused before anything is changed.
        if ((*env)->GetArrayLength(env, pages) < count || (*env)->GetArrayLength(env, links) < 6 * count + 3) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "the outline's links do not match its titles");
        }
        for (int i = 0; i < 5 * n; i++) {
            if (linkArray[i] < -1 || linkArray[i] >= n) fz_throw(ctx, FZ_ERROR_ARGUMENT, "an outline link is outside the list");
        }
        if (n > 0 && (linkArray[6 * n] < -1 || linkArray[6 * n] >= n || linkArray[6 * n + 1] < -1 || linkArray[6 * n + 1] >= n)) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "the outline's top level is outside the list");
        }
        pdf_obj *catalog = pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root));
        pdf_dict_dels(ctx, catalog, "Outlines");
        if (n > 0) {
            outlines = pdf_add_new_dict(ctx, doc, 6);
            pdf_dict_puts(ctx, outlines, "Type", pdf_new_name(ctx, "Outlines"));
            for (int i = 0; i < n; i++) items[i] = pdf_add_new_dict(ctx, doc, 6);
            for (int i = 0; i < n; i++) {
                pdf_obj *item = items[i];
                if (names[i] == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory writing a title");
                // The _drop forms: pdf_dict_puts keeps its own reference, so a new string or number given to it was never released.
                pdf_dict_puts_drop(ctx, item, "Title", pdf_new_text_string(ctx, names[i]));
                int parent = linkArray[0 * n + i];
                int previous = linkArray[1 * n + i];
                int next = linkArray[2 * n + i];
                int first = linkArray[3 * n + i];
                int last = linkArray[4 * n + i];
                int descendants = linkArray[5 * n + i];
                pdf_dict_puts(ctx, item, "Parent", parent >= 0 ? items[parent] : outlines);
                if (previous >= 0) pdf_dict_puts(ctx, item, "Prev", items[previous]);
                if (next >= 0) pdf_dict_puts(ctx, item, "Next", items[next]);
                if (first >= 0) pdf_dict_puts(ctx, item, "First", items[first]);
                if (last >= 0) pdf_dict_puts(ctx, item, "Last", items[last]);
                if (descendants > 0) pdf_dict_puts_drop(ctx, item, "Count", pdf_new_int(ctx, descendants));
                int target = pageArray[i];
                if (target >= 0 && target < pdf_count_pages(ctx, doc)) {
                    pdf_obj *dest = pdf_new_array(ctx, doc, 2);
                    pdf_array_push(ctx, dest, pdf_lookup_page_obj(ctx, doc, target));
                    pdf_array_push_name(ctx, dest, "Fit");
                    pdf_dict_puts(ctx, item, "Dest", dest);
                    pdf_drop_obj(ctx, dest);
                }
            }
            int topFirst = linkArray[6 * n + 0];
            int topLast = linkArray[6 * n + 1];
            int topCount = linkArray[6 * n + 2];
            if (topFirst >= 0) pdf_dict_puts(ctx, outlines, "First", items[topFirst]);
            if (topLast >= 0) pdf_dict_puts(ctx, outlines, "Last", items[topLast]);
            pdf_dict_puts_drop(ctx, outlines, "Count", pdf_new_int(ctx, topCount));
            pdf_dict_puts(ctx, catalog, "Outlines", outlines);
        }
    }
    fz_always(ctx) {
        for (int i = 0; i < n; i++) pdf_drop_obj(ctx, items[i]);
        pdf_drop_obj(ctx, outlines);
    }
    fz_catch(ctx) {
        remember_edit_error(e);
        result = -1;
    }
    for (int i = 0; i < n; i++) free(names[i]);
    free(names);
    free(items);
    (*env)->ReleaseIntArrayElements(env, pages, pageArray, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, links, linkArray, JNI_ABORT);
    return result;
}

// Replaces the page labels. Each range is a page it starts on (the list is ascending), a style code (0 for none, otherwise the
// letter the PDF specification uses: D, R, r, A, a), a UTF-8 prefix, and the number its first page takes.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_setPageLabels(
    JNIEnv *env, jclass clazz, jlong handle, jintArray pages, jintArray styles, jobjectArray prefixes, jintArray starts) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return -1;  // no document to write to (M2-011)
    fz_context *ctx = e->ctx;
    pdf_document *doc = e->doc;
    jsize count = (*env)->GetArrayLength(env, pages);
    int n = (int)count;
    jint *pageArray = (*env)->GetIntArrayElements(env, pages, NULL);
    jint *styleArray = (*env)->GetIntArrayElements(env, styles, NULL);
    jint *startArray = (*env)->GetIntArrayElements(env, starts, NULL);
    char **names = (char **)calloc(n > 0 ? n : 1, sizeof(char *));
    if (pageArray == NULL || styleArray == NULL || startArray == NULL || names == NULL) {
        if (pageArray) (*env)->ReleaseIntArrayElements(env, pages, pageArray, JNI_ABORT);
        if (styleArray) (*env)->ReleaseIntArrayElements(env, styles, styleArray, JNI_ABORT);
        if (startArray) (*env)->ReleaseIntArrayElements(env, starts, startArray, JNI_ABORT);
        if (names) free(names);
        strncpy(e->error, "out of memory writing the page labels", sizeof(e->error) - 1);
        return -1;
    }
    jsize prefix_count = (*env)->GetArrayLength(env, prefixes);
    for (int i = 0; i < n && i < prefix_count; i++) names[i] = copy_utf8(env, prefixes, i);
    int result = 0;
    fz_try(ctx) {
        // Every range has a style, a prefix and a first number; shorter arrays would be read past their end.
        if ((*env)->GetArrayLength(env, styles) < count || (*env)->GetArrayLength(env, starts) < count || prefix_count < count) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "every page label range has a style, a prefix and a start");
        }
        pdf_obj *catalog = pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root));
        pdf_dict_dels(ctx, catalog, "PageLabels");
        for (int i = 0; i < n; i++) {
            if (names[i] == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory writing a prefix");
            pdf_set_page_labels(ctx, doc, pageArray[i], (pdf_page_label_style)styleArray[i], names[i], startArray[i]);
        }
    }
    fz_catch(ctx) {
        remember_edit_error(e);
        result = -1;
    }
    for (int i = 0; i < n; i++) free(names[i]);
    free(names);
    (*env)->ReleaseIntArrayElements(env, pages, pageArray, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, styles, styleArray, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, starts, startArray, JNI_ABORT);
    return result;
}

// Appends the changes to the file. The document was opened from this same file, which is what an incremental save requires;
// the /ID is kept, so the file's identity does not change with an edit.
// The page label ranges the document holds, read from /PageLabels: the number tree's leaves (`Nums`, pairs of a page index and
// a label dictionary), walked through the intermediate nodes (`Kids`). Each range is the page it starts on, its style code (the
// letter of /S, or 0 when there is none), its prefix (/P) and the number its first page takes (/St, 1 when absent).
typedef struct {
    int *starts;
    int *styles;
    int *firsts;
    char **prefixes;
    int count;
    int capacity;
} LabelList;

#define OS_MAX_LABEL_DEPTH 32

static int label_list_add(LabelList *list, int start, int style, const char *prefix, int first) {
    if (list->count == list->capacity) {
        int next = list->capacity == 0 ? 8 : list->capacity * 2;
        // Each block is kept as soon as it is grown. A realloc that succeeds may have moved the block and freed the old one, so
        // keeping the old pointer when a later realloc failed left free_label_list freeing a freed block, which Android's
        // allocator aborts on (M2-010). The capacity moves only once all four have grown.
        int *starts = (int *)realloc(list->starts, sizeof(int) * (size_t)next);
        if (starts == NULL) return 0;
        list->starts = starts;
        int *styles = (int *)realloc(list->styles, sizeof(int) * (size_t)next);
        if (styles == NULL) return 0;
        list->styles = styles;
        int *firsts = (int *)realloc(list->firsts, sizeof(int) * (size_t)next);
        if (firsts == NULL) return 0;
        list->firsts = firsts;
        char **prefixes = (char **)realloc(list->prefixes, sizeof(char *) * (size_t)next);
        if (prefixes == NULL) return 0;
        list->prefixes = prefixes;
        list->capacity = next;
    }
    char *copy = strdup(prefix != NULL ? prefix : "");
    if (copy == NULL) return 0;
    list->starts[list->count] = start;
    list->styles[list->count] = style;
    list->firsts[list->count] = first;
    list->prefixes[list->count] = copy;
    list->count++;
    return 1;
}

// The most nodes one walk visits. With the cycle check below this bounds the walk: a damaged tree whose Kids name the same node
// twice at each of its levels would otherwise double the work per level, 2^32 visits at the depth cap.
#define OS_MAX_LABEL_NODES 4096

static int collect_label_tree(fz_context *ctx, pdf_obj *node, LabelList *list, int depth, pdf_cycle_list *up, int *budget) {
    pdf_cycle_list here;
    if (node == NULL || depth > OS_MAX_LABEL_DEPTH || *budget <= 0) return 1;
    // A node that is its own ancestor is a loop in a damaged file: its labels are already listed, so the walk goes no further.
    if (pdf_cycle(ctx, &here, up, node)) return 1;
    *budget -= 1;
    pdf_obj *nums = pdf_dict_gets(ctx, node, "Nums");
    if (nums != NULL) {
        int n = pdf_array_len(ctx, nums);
        for (int i = 0; i + 1 < n; i += 2) {
            int start = pdf_to_int(ctx, pdf_array_get(ctx, nums, i));
            pdf_obj *label = pdf_array_get(ctx, nums, i + 1);
            if (label == NULL) continue;
            int style = 0;
            pdf_obj *s = pdf_dict_gets(ctx, label, "S");
            if (s != NULL) {
                const char *name = pdf_to_name(ctx, s);
                if (name != NULL && name[0] != '\0') style = name[0];
            }
            pdf_obj *p = pdf_dict_gets(ctx, label, "P");
            const char *prefix = p != NULL ? pdf_to_text_string(ctx, p) : "";
            int first = pdf_to_int_default(ctx, pdf_dict_gets(ctx, label, "St"), 1);
            if (!label_list_add(list, start, style, prefix, first)) return 0;
        }
    }
    pdf_obj *kids = pdf_dict_gets(ctx, node, "Kids");
    if (kids != NULL) {
        int n = pdf_array_len(ctx, kids);
        for (int i = 0; i < n; i++) {
            if (!collect_label_tree(ctx, pdf_array_get(ctx, kids, i), list, depth + 1, &here, budget)) return 0;
        }
    }
    return 1;
}

static void free_label_list(LabelList *list) {
    for (int i = 0; i < list->count; i++) free(list->prefixes[i]);
    free(list->prefixes);
    free(list->starts);
    free(list->styles);
    free(list->firsts);
    free(list);
}

// Returns [int[] starts, int[] styles, String[] prefixes, int[] firsts]: the ranges in document order. Empty (length 0) when
// the document has no page labels or cannot be read.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_readPageLabels(JNIEnv *env, jclass clazz,
                                                                                                     jlong handle) {
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    if (e == NULL || e->doc == NULL) return (*env)->NewObjectArray(env, 0, object_class, NULL);
    LabelList *list = (LabelList *)calloc(1, sizeof(LabelList));
    if (list == NULL) return (*env)->NewObjectArray(env, 0, object_class, NULL);
    int failed = 0;
    int budget = OS_MAX_LABEL_NODES;
    fz_try(e->ctx) {
        pdf_obj *catalog = pdf_dict_get(e->ctx, pdf_trailer(e->ctx, e->doc), PDF_NAME(Root));
        pdf_obj *labels = pdf_dict_gets(e->ctx, catalog, "PageLabels");
        if (!collect_label_tree(e->ctx, labels, list, 0, NULL, &budget)) {
            fz_throw(e->ctx, FZ_ERROR_SYSTEM, "out of memory reading the labels");
        }
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
        failed = 1;
    }
    if (failed || list->count == 0) {
        free_label_list(list);
        return (*env)->NewObjectArray(env, 0, object_class, NULL);
    }
    int count = list->count;
    jclass string_class = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = (*env)->NewObjectArray(env, 4, object_class, NULL);
    jintArray starts = (*env)->NewIntArray(env, count);
    jintArray styles = (*env)->NewIntArray(env, count);
    jintArray firsts = (*env)->NewIntArray(env, count);
    jobjectArray prefixes = (*env)->NewObjectArray(env, count, string_class, NULL);
    if (result == NULL || starts == NULL || styles == NULL || firsts == NULL || prefixes == NULL) {
        // Out of Java memory: the exception is pending for the caller, and the native copies are still released.
        free_label_list(list);
        return NULL;
    }
    (*env)->SetIntArrayRegion(env, starts, 0, count, list->starts);
    (*env)->SetIntArrayRegion(env, styles, 0, count, list->styles);
    (*env)->SetIntArrayRegion(env, firsts, 0, count, list->firsts);
    for (int i = 0; i < count; i++) {
        // A prefix is UTF-8 (an emoji is four bytes), so it crosses as UTF-16 (see jni_text.h).
        jstring text = os_jstring_of(env, list->prefixes[i]);
        if (text == NULL) {
            free_label_list(list);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, prefixes, i, text);
        (*env)->DeleteLocalRef(env, text);
    }
    (*env)->SetObjectArrayElement(env, result, 0, starts);
    (*env)->SetObjectArrayElement(env, result, 1, styles);
    (*env)->SetObjectArrayElement(env, result, 2, prefixes);
    (*env)->SetObjectArrayElement(env, result, 3, firsts);
    free_label_list(list);
    return result;
}

JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfStructure_saveIncremental(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfEdit *e = edit_of(handle);
    if (e == NULL || e->doc == NULL) return -1;  // no document to save (M2-011)
    int result = 0;
    pdf_write_options opts = pdf_default_write_options;
    opts.do_incremental = 1;
    opts.dont_regenerate_id = 1;
    fz_try(e->ctx) {
        pdf_save_document(e->ctx, e->doc, e->path, &opts);
        os_after_incremental_save(e->ctx, e->doc);
    }
    fz_catch(e->ctx) {
        remember_edit_error(e);
        result = -1;
    }
    return result;
}
