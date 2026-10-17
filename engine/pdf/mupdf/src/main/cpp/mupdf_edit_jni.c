// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the PDF editor (M3 phase 3.5: page tools, merge, split, compress, protect; ADR-0002, ARD 10).
//
// An edit is a session. Its source documents, and the one output document it builds, share a single MuPDF context,
// because a page can only be copied between documents of the same context. Kotlin decides what the edit is (which pages,
// in which order, with which rotation, which bookmarks, which passwords); this file does what only MuPDF does well: it
// grafts pages between documents, rewrites the page tree, rewrites images and writes the bytes.
//
// Two ways to write:
//  - assemble: a new document is built from pages of any number of sources, then written in full (merge, split, reorder
//    into a new file, compress, protect, unlock). Encryption and permissions are set here, and only here.
//  - edit in place: a source opened from a writable copy has pages removed, reordered or rotated in its page tree, and
//    only the changed objects are appended to the file (an incremental save, FR-PDF-008). A page tree that is not flat
//    (pages nested under intermediate nodes) is refused with -4, and Kotlin then assembles a new file instead.
//
// Every function returns 0 or a positive value on success, and on failure a negative number with the message available
// through lastError(). The status codes below are shared with NativePdfEdit.kt.

#include <jni.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#define OS_MAX_DOCUMENTS 256
#define OS_FAILED (-1)
#define OS_PASSWORD_REQUIRED (-2)
#define OS_WRONG_PASSWORD (-3)
#define OS_NOT_FLAT (-4)

// The growable list of bookmarks read from a document (titles copied so they outlive MuPDF's outline tree).
typedef struct {
    char **titles;
    int *pages;
    int *depths;
    int count;
    int capacity;
} Bookmarks;

typedef struct {
    fz_context *ctx;
    pdf_document *documents[OS_MAX_DOCUMENTS];
    char *paths[OS_MAX_DOCUMENTS];  // the file each document was opened from; NULL for the output
    pdf_graft_map *maps[OS_MAX_DOCUMENTS];  // one graft map per source, into the output
    int count;
    int output;  // the index of the output document, or -1 until createOutput
    char error[256];
} EditSession;

static EditSession *session_of(jlong handle) {
    return (EditSession *)(intptr_t)handle;
}

static void set_error(EditSession *s, const char *message) {
    strncpy(s->error, message, sizeof(s->error) - 1);
    s->error[sizeof(s->error) - 1] = '\0';
}

static void remember(EditSession *s) {
    const char *message = fz_caught_message(s->ctx);
    set_error(s, message ? message : "unknown error");
}

static pdf_document *document_at(EditSession *s, jint index) {
    return (index >= 0 && index < s->count) ? s->documents[index] : NULL;
}

static char *copy_string(const char *text) {
    size_t length = strlen(text);
    char *copy = (char *)malloc(length + 1);
    if (copy != NULL) memcpy(copy, text, length + 1);
    return copy;
}

// ---------------------------------------------------------------- bookmarks read

static void bookmarks_free(Bookmarks *b) {
    for (int i = 0; i < b->count; i++) free(b->titles[i]);
    free(b->titles);
    free(b->pages);
    free(b->depths);
    memset(b, 0, sizeof(*b));
}

static void bookmarks_add(fz_context *ctx, Bookmarks *b, const char *title, int page, int depth) {
    if (b->count == b->capacity) {
        int capacity = b->capacity == 0 ? 32 : b->capacity * 2;
        char **titles = (char **)realloc(b->titles, sizeof(char *) * (size_t)capacity);
        int *pages = (int *)realloc(b->pages, sizeof(int) * (size_t)capacity);
        int *depths = (int *)realloc(b->depths, sizeof(int) * (size_t)capacity);
        if (titles == NULL || pages == NULL || depths == NULL) {
            if (titles != NULL) b->titles = titles;
            if (pages != NULL) b->pages = pages;
            if (depths != NULL) b->depths = depths;
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory reading the bookmarks");
        }
        b->titles = titles;
        b->pages = pages;
        b->depths = depths;
        b->capacity = capacity;
    }
    char *copy = copy_string(title);
    if (copy == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory reading the bookmarks");
    b->titles[b->count] = copy;
    b->pages[b->count] = page;
    b->depths[b->count] = depth;
    b->count++;
}

// Pre-order walk of MuPDF's outline tree. A page the outline names but the document does not have comes back as -1, and
// the caller decides what that means.
static void walk_outline(fz_context *ctx, fz_document *doc, fz_outline *node, int depth, Bookmarks *b) {
    for (; node != NULL; node = node->next) {
        int page = fz_page_number_from_location(ctx, doc, node->page);
        bookmarks_add(ctx, b, node->title ? node->title : "", page, depth);
        if (node->down != NULL) walk_outline(ctx, doc, node->down, depth + 1, b);
    }
}

static void collect_bookmarks(fz_context *ctx, pdf_document *doc, Bookmarks *b) {
    fz_outline *outline = NULL;
    fz_var(outline);
    fz_try(ctx) {
        outline = fz_load_outline(ctx, &doc->super);
        walk_outline(ctx, &doc->super, outline, 0, b);
    }
    fz_always(ctx) {
        if (outline != NULL) fz_drop_outline(ctx, outline);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// ---------------------------------------------------------------- bookmarks write

// The reference to page `index` as the page tree holds it: the entry of its parent's /Kids, which is what a /Dest names.
static pdf_obj *page_reference(fz_context *ctx, pdf_document *doc, int index) {
    pdf_obj *parent = NULL;
    int position = 0;
    pdf_lookup_page_loc(ctx, doc, index, &parent, &position);
    pdf_obj *kids = pdf_dict_get(ctx, parent, PDF_NAME(Kids));
    pdf_obj *reference = kids != NULL ? pdf_array_get(ctx, kids, position) : NULL;
    if (reference == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "cannot reference page %d", index + 1);
    return reference;
}

// Writes the outline tree for a flat, pre-order list of bookmarks. A level that jumps by more than one is clamped to the
// level above, so the tree always has a parent for every item. Every item opens (its /Count is its visible descendants).
static void write_bookmarks(fz_context *ctx, pdf_document *doc, int n, const char **titles, const int *pages,
                            const int *depths) {
    pdf_obj *outlines = NULL;
    pdf_obj **items = NULL;
    int *parents = NULL;
    int *levels = NULL;
    int *descendants = NULL;
    int *last_at_level = NULL;
    int *last_sibling = NULL;
    fz_var(outlines);
    fz_var(items);
    fz_var(parents);
    fz_var(levels);
    fz_var(descendants);
    fz_var(last_at_level);
    fz_var(last_sibling);
    fz_try(ctx) {
        items = (pdf_obj **)calloc((size_t)n, sizeof(pdf_obj *));
        parents = (int *)malloc(sizeof(int) * (size_t)n);
        levels = (int *)malloc(sizeof(int) * (size_t)n);
        descendants = (int *)calloc((size_t)n, sizeof(int));
        last_at_level = (int *)calloc((size_t)n, sizeof(int));
        last_sibling = (int *)malloc(sizeof(int) * (size_t)(n + 1));
        if (!items || !parents || !levels || !descendants || !last_at_level || !last_sibling)
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory writing the bookmarks");
        for (int i = 0; i <= n; i++) last_sibling[i] = -1;

        int previous = -1;
        for (int i = 0; i < n; i++) {
            int level = depths[i] < 0 ? 0 : depths[i];
            if (level > previous + 1) level = previous + 1;
            levels[i] = level;
            parents[i] = level == 0 ? -1 : last_at_level[level - 1];
            last_at_level[level] = i;
            previous = level;
        }
        for (int i = n - 1; i >= 0; i--) {
            if (parents[i] >= 0) descendants[parents[i]] += 1 + descendants[i];
        }

        outlines = pdf_add_new_dict(ctx, doc, 4);
        pdf_dict_put(ctx, outlines, PDF_NAME(Type), PDF_NAME(Outlines));
        for (int i = 0; i < n; i++) {
            items[i] = pdf_add_new_dict(ctx, doc, 8);
            pdf_dict_put_text_string(ctx, items[i], PDF_NAME(Title), titles[i]);
            pdf_obj *dest = pdf_new_array(ctx, doc, 5);
            pdf_array_push(ctx, dest, page_reference(ctx, doc, pages[i]));
            pdf_array_push_name(ctx, dest, "XYZ");
            pdf_array_push(ctx, dest, PDF_NULL);
            pdf_array_push(ctx, dest, PDF_NULL);
            pdf_array_push(ctx, dest, PDF_NULL);
            pdf_dict_put_drop(ctx, items[i], PDF_NAME(Dest), dest);
            if (descendants[i] > 0) pdf_dict_put_int(ctx, items[i], PDF_NAME(Count), descendants[i]);
        }
        for (int i = 0; i < n; i++) {
            pdf_obj *owner = parents[i] < 0 ? outlines : items[parents[i]];
            int key = parents[i] + 1;
            pdf_dict_put(ctx, items[i], PDF_NAME(Parent), owner);
            if (last_sibling[key] < 0) {
                pdf_dict_put(ctx, owner, PDF_NAME(First), items[i]);
            } else {
                pdf_dict_put(ctx, items[i], PDF_NAME(Prev), items[last_sibling[key]]);
                pdf_dict_put(ctx, items[last_sibling[key]], PDF_NAME(Next), items[i]);
            }
            pdf_dict_put(ctx, owner, PDF_NAME(Last), items[i]);
            last_sibling[key] = i;
        }
        int visible = 0;
        for (int i = 0; i < n; i++) {
            if (parents[i] < 0) visible += 1 + descendants[i];
        }
        pdf_dict_put_int(ctx, outlines, PDF_NAME(Count), visible);
        pdf_obj *root = pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root));
        pdf_dict_put(ctx, root, PDF_NAME(Outlines), outlines);
        pdf_dict_put(ctx, root, PDF_NAME(PageMode), PDF_NAME(UseOutlines));
    }
    fz_always(ctx) {
        if (items != NULL) {
            for (int i = 0; i < n; i++) pdf_drop_obj(ctx, items[i]);
        }
        pdf_drop_obj(ctx, outlines);
        free(items);
        free(parents);
        free(levels);
        free(descendants);
        free(last_at_level);
        free(last_sibling);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// ---------------------------------------------------------------- session

JNIEXPORT jlong JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_begin(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    EditSession *s = (EditSession *)calloc(1, sizeof(EditSession));
    if (s == NULL) return 0;
    s->ctx = fz_new_context(NULL, NULL, 64 << 20);
    if (s->ctx == NULL) {
        free(s);
        return 0;
    }
    s->output = -1;
    return (jlong)(intptr_t)s;
}

JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_end(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    if (s == NULL) return;
    fz_context *ctx = s->ctx;
    // The graft maps point at the output, so they go before the documents they refer to.
    for (int i = 0; i < s->count; i++) {
        if (s->maps[i] != NULL) pdf_drop_graft_map(ctx, s->maps[i]);
    }
    for (int i = 0; i < s->count; i++) {
        if (s->documents[i] != NULL) pdf_drop_document(ctx, s->documents[i]);
        free(s->paths[i]);
    }
    fz_drop_context(ctx);
    free(s);
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_lastError(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    EditSession *s = session_of(handle);
    return (*env)->NewStringUTF(env, s == NULL ? "no edit session" : s->error);
}

// Opens a source file. An empty password is tried first, so a file that needs none opens with none.
// Returns the document's index, or OS_PASSWORD_REQUIRED, OS_WRONG_PASSWORD or OS_FAILED.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_open(
    JNIEnv *env, jclass clazz, jlong handle, jstring path, jstring password) {
    (void)clazz;
    EditSession *s = session_of(handle);
    if (s->count >= OS_MAX_DOCUMENTS) {
        set_error(s, "too many documents in one edit");
        return OS_FAILED;
    }
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    const char *secret = (*env)->GetStringUTFChars(env, password, NULL);
    if (file == NULL || secret == NULL) {
        if (file != NULL) (*env)->ReleaseStringUTFChars(env, path, file);
        if (secret != NULL) (*env)->ReleaseStringUTFChars(env, password, secret);
        set_error(s, "out of memory");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    pdf_document *doc = NULL;
    int status = 0;
    fz_var(doc);
    fz_var(status);
    fz_try(ctx) {
        doc = pdf_open_document(ctx, file);
        if (pdf_needs_password(ctx, doc) && !pdf_authenticate_password(ctx, doc, secret)) {
            status = secret[0] != '\0' ? OS_WRONG_PASSWORD : OS_PASSWORD_REQUIRED;
        }
    }
    fz_catch(ctx) {
        remember(s);
        status = OS_FAILED;
    }
    jint result = status;
    if (status == 0 && doc != NULL) {
        char *copy = copy_string(file);
        if (copy == NULL) {
            set_error(s, "out of memory");
            pdf_drop_document(ctx, doc);
            result = OS_FAILED;
        } else {
            s->documents[s->count] = doc;
            s->paths[s->count] = copy;
            result = s->count;
            s->count++;
        }
    } else if (doc != NULL) {
        pdf_drop_document(ctx, doc);
    }
    (*env)->ReleaseStringUTFChars(env, path, file);
    (*env)->ReleaseStringUTFChars(env, password, secret);
    return result;
}

JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageCount(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    int count = OS_FAILED;
    fz_var(count);
    fz_try(s->ctx) {
        count = pdf_count_pages(s->ctx, doc);
    }
    fz_catch(s->ctx) {
        remember(s);
    }
    return count;
}

// A page's crop-box width and height in points, and its effective rotation in degrees: float[3]. An empty array when the
// page cannot be read.
JNIEXPORT jfloatArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageBox(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    fz_context *ctx = s->ctx;
    pdf_document *doc = document_at(s, document);
    float box[3] = {0.0f, 0.0f, 0.0f};
    int ok = 0;
    pdf_page *page = NULL;
    fz_var(box);
    fz_var(ok);
    fz_var(page);
    if (doc != NULL) {
        fz_try(ctx) {
            if (index < 0 || index >= pdf_count_pages(ctx, doc)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", index + 1);
            page = pdf_load_page(ctx, doc, index);
            fz_rect bounds = pdf_bound_page(ctx, page, FZ_CROP_BOX);
            box[0] = bounds.x1 - bounds.x0;
            box[1] = bounds.y1 - bounds.y0;
            int rotation = pdf_dict_get_inheritable_int(ctx, pdf_lookup_page_obj(ctx, doc, index), PDF_NAME(Rotate)) % 360;
            if (rotation < 0) rotation += 360;
            box[2] = (float)rotation;
            ok = 1;
        }
        fz_always(ctx) {
            if (page != NULL) fz_drop_page(ctx, &page->super);
        }
        fz_catch(ctx) {
            remember(s);
        }
    } else {
        set_error(s, "no such document");
    }
    jfloatArray result = (*env)->NewFloatArray(env, ok ? 3 : 0);
    if (ok) (*env)->SetFloatArrayRegion(env, result, 0, 3, box);
    return result;
}

// The document's permissions as the PDF bits (print 4, modify 8, copy 16, annotate 32, form 256, accessibility 512,
// assemble 1024, print high quality 2048), read after the password was given. An unencrypted document has all of them.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_permissions(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    fz_context *ctx = s->ctx;
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return 0;
    }
    int bits = 0;
    fz_var(bits);
    fz_try(ctx) {
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_PRINT)) bits |= 1 << 2;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_EDIT)) bits |= 1 << 3;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_COPY)) bits |= 1 << 4;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_ANNOTATE)) bits |= 1 << 5;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_FORM)) bits |= 1 << 8;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_ACCESSIBILITY)) bits |= 1 << 9;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_ASSEMBLE)) bits |= 1 << 10;
        if (pdf_has_permission(ctx, doc, FZ_PERMISSION_PRINT_HQ)) bits |= 1 << 11;
    }
    fz_catch(ctx) {
        remember(s);
        bits = 0;
    }
    return bits;
}

JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_encrypted(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) return JNI_FALSE;
    jboolean encrypted = JNI_FALSE;
    fz_var(encrypted);
    fz_try(s->ctx) {
        encrypted = pdf_dict_get(s->ctx, pdf_trailer(s->ctx, doc), PDF_NAME(Encrypt)) != NULL ? JNI_TRUE : JNI_FALSE;
    }
    fz_catch(s->ctx) {
        remember(s);
    }
    return encrypted;
}

// The bookmark titles of a document, in outline order. Null when the outline cannot be read.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_bookmarkTitles(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return NULL;
    }
    Bookmarks b;
    memset(&b, 0, sizeof(b));
    jobjectArray result = NULL;
    int ok = 0;
    fz_var(result);
    fz_var(ok);
    fz_try(s->ctx) {
        collect_bookmarks(s->ctx, doc, &b);
        jclass string_class = (*env)->FindClass(env, "java/lang/String");
        result = (*env)->NewObjectArray(env, b.count, string_class, NULL);
        for (int i = 0; i < b.count; i++) {
            jstring title = (*env)->NewStringUTF(env, b.titles[i]);
            (*env)->SetObjectArrayElement(env, result, i, title);
            (*env)->DeleteLocalRef(env, title);
        }
        ok = 1;
    }
    fz_always(s->ctx) {
        bookmarks_free(&b);
    }
    fz_catch(s->ctx) {
        remember(s);
    }
    return ok ? result : NULL;
}

// The bookmark layout of a document: pairs of (page index, depth), in the same order as bookmarkTitles. A page the outline
// names but the document does not have is -1. Null when the outline cannot be read.
JNIEXPORT jintArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_bookmarkLayout(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return NULL;
    }
    Bookmarks b;
    memset(&b, 0, sizeof(b));
    jintArray result = NULL;
    int ok = 0;
    fz_var(result);
    fz_var(ok);
    fz_try(s->ctx) {
        collect_bookmarks(s->ctx, doc, &b);
        jint *pairs = (jint *)malloc(sizeof(jint) * 2 * (size_t)(b.count > 0 ? b.count : 1));
        if (pairs == NULL) fz_throw(s->ctx, FZ_ERROR_SYSTEM, "out of memory reading the bookmarks");
        for (int i = 0; i < b.count; i++) {
            pairs[2 * i] = b.pages[i];
            pairs[2 * i + 1] = b.depths[i];
        }
        result = (*env)->NewIntArray(env, b.count * 2);
        (*env)->SetIntArrayRegion(env, result, 0, b.count * 2, pairs);
        free(pairs);
        ok = 1;
    }
    fz_always(s->ctx) {
        bookmarks_free(&b);
    }
    fz_catch(s->ctx) {
        remember(s);
    }
    return ok ? result : NULL;
}

// ---------------------------------------------------------------- assemble

// Creates the output document. One output per session.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_createOutput(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    if (s->output >= 0) {
        set_error(s, "an edit writes one output");
        return OS_FAILED;
    }
    if (s->count >= OS_MAX_DOCUMENTS) {
        set_error(s, "too many documents in one edit");
        return OS_FAILED;
    }
    pdf_document *doc = NULL;
    fz_var(doc);
    fz_try(s->ctx) {
        doc = pdf_create_document(s->ctx);
    }
    fz_catch(s->ctx) {
        remember(s);
        return OS_FAILED;
    }
    s->documents[s->count] = doc;
    s->paths[s->count] = NULL;
    s->output = s->count;
    s->count++;
    return s->output;
}

// Appends page [page] of source [document] to the output, turned to [rotation] degrees. The page's resources are copied
// once per source (the graft map), so a font or an image shared by many pages is written once.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_appendPage(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint document, jint page, jint rotation) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *dst = document_at(s, output);
    pdf_document *src = document_at(s, document);
    if (dst == NULL || src == NULL || output == document || output != s->output) {
        set_error(s, "a page must come from a source document");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    int result = 0;
    fz_try(ctx) {
        if (s->maps[document] == NULL) s->maps[document] = pdf_new_graft_map(ctx, dst);
        pdf_graft_mapped_page(ctx, s->maps[document], -1, src, page);
        pdf_obj *added = pdf_lookup_page_obj(ctx, dst, pdf_count_pages(ctx, dst) - 1);
        pdf_dict_put_int(ctx, added, PDF_NAME(Rotate), rotation);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// Appends a blank page of the given size to the output (phase 3.5, insert blank page): an empty page with its own resources
// dictionary and no content, so it draws nothing.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_appendBlank(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jfloat widthPt, jfloat heightPt) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *dst = document_at(s, output);
    if (dst == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    pdf_obj *resources = NULL;
    pdf_obj *page = NULL;
    fz_var(resources);
    fz_var(page);
    int result = 0;
    fz_try(ctx) {
        resources = pdf_new_dict(ctx, dst, 1);
        page = pdf_add_page(ctx, dst, fz_make_rect(0, 0, widthPt, heightPt), 0, resources, NULL);
        pdf_insert_page(ctx, dst, -1, page);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, resources);
        pdf_drop_obj(ctx, page);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// Writes the bookmarks of the output. [layout] is pairs of (output page index, depth), one pair per title.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_setBookmarks(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jobjectArray titles, jintArray layout) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    jsize n = (*env)->GetArrayLength(env, titles);
    if ((*env)->GetArrayLength(env, layout) != 2 * n) {
        set_error(s, "the bookmark layout does not match its titles");
        return OS_FAILED;
    }
    if (n == 0) return 0;
    const char **texts = (const char **)calloc((size_t)n, sizeof(const char *));
    jstring *handles = (jstring *)calloc((size_t)n, sizeof(jstring));
    int *pages = (int *)malloc(sizeof(int) * (size_t)n);
    int *depths = (int *)malloc(sizeof(int) * (size_t)n);
    jint *values = (*env)->GetIntArrayElements(env, layout, NULL);
    int result = 0;
    if (texts == NULL || handles == NULL || pages == NULL || depths == NULL || values == NULL) {
        set_error(s, "out of memory writing the bookmarks");
        result = OS_FAILED;
    } else {
        for (jsize i = 0; i < n; i++) {
            pages[i] = (int)values[2 * i];
            depths[i] = (int)values[2 * i + 1];
            handles[i] = (jstring)(*env)->GetObjectArrayElement(env, titles, i);
            texts[i] = handles[i] != NULL ? (*env)->GetStringUTFChars(env, handles[i], NULL) : NULL;
            if (texts[i] == NULL) {
                set_error(s, "out of memory writing the bookmarks");
                result = OS_FAILED;
                break;
            }
        }
    }
    if (result == 0) {
        fz_try(s->ctx) {
            write_bookmarks(s->ctx, doc, (int)n, texts, pages, depths);
        }
        fz_catch(s->ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    for (jsize i = 0; i < n; i++) {
        if (texts != NULL && texts[i] != NULL) (*env)->ReleaseStringUTFChars(env, handles[i], texts[i]);
        if (handles != NULL && handles[i] != NULL) (*env)->DeleteLocalRef(env, handles[i]);
    }
    if (values != NULL) (*env)->ReleaseIntArrayElements(env, layout, values, JNI_ABORT);
    free((void *)texts);
    free(handles);
    free(pages);
    free(depths);
    return result;
}

// ---------------------------------------------------------------- grayscale and black-and-white (phase 3.5, FR-PDF-004)

// The colour modes, as Kotlin's PdfColorMode codes them.
#define OS_COLOR_KEEP 0
#define OS_COLOR_GRAYSCALE 1
#define OS_COLOR_BLACK_AND_WHITE 2

// Converts one image of the output in place (a pixel pass, not a re-encode of its bytes). A colour image is decoded at its own
// size and converted to grey. Grayscale writes it back as a grey JPEG at [quality]; black-and-white thresholds it at mid grey and
// writes one bit per pixel as CCITT Group 4. An image with a mask or transparency, one already grey for grayscale, and one already
// one bit deep are left as they are. A conversion that fails leaves its image as it was, so it never fails the whole write.
static void convert_image(fz_context *ctx, pdf_document *doc, pdf_obj *reference, int mode, int quality) {
    pdf_obj *image = pdf_resolve_indirect(ctx, reference);
    if (image == NULL || !pdf_is_dict(ctx, image)) return;
    const char *subtype = pdf_dict_get_name(ctx, image, PDF_NAME(Subtype));
    if (subtype == NULL || strcmp(subtype, "Image") != 0) return;
    if (pdf_dict_get(ctx, image, PDF_NAME(SMask)) != NULL || pdf_dict_get(ctx, image, PDF_NAME(Mask)) != NULL ||
        pdf_dict_get_bool(ctx, image, PDF_NAME(ImageMask))) {
        return;
    }
    if (pdf_dict_get_int(ctx, image, PDF_NAME(BitsPerComponent)) == 1) return;

    fz_image *loaded = NULL;
    fz_pixmap *pixmap = NULL;
    fz_pixmap *grey = NULL;
    fz_buffer *encoded = NULL;
    unsigned char *bits = NULL;
    fz_var(loaded);
    fz_var(pixmap);
    fz_var(grey);
    fz_var(encoded);
    fz_var(bits);
    fz_try(ctx) {
        loaded = pdf_load_image(ctx, doc, image);
        pixmap = fz_get_pixmap_from_image(ctx, loaded, NULL, NULL, NULL, NULL);
        if (fz_pixmap_alpha(ctx, pixmap) != 0) fz_throw(ctx, FZ_ERROR_ARGUMENT, "an image with transparency is kept");
        if (mode == OS_COLOR_GRAYSCALE && fz_pixmap_components(ctx, pixmap) == 1) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "an image already in grey is kept");
        }
        grey = fz_convert_pixmap(ctx, pixmap, fz_device_gray(ctx), NULL, NULL, fz_default_color_params, 0);
        if (mode == OS_COLOR_GRAYSCALE) {
            encoded = fz_new_buffer_from_pixmap_as_jpeg(ctx, grey, fz_default_color_params, quality, 0);
            pdf_dict_put(ctx, image, PDF_NAME(ColorSpace), PDF_NAME(DeviceGray));
            pdf_dict_put_int(ctx, image, PDF_NAME(BitsPerComponent), 8);
            pdf_dict_put(ctx, image, PDF_NAME(Filter), PDF_NAME(DCTDecode));
            pdf_dict_del(ctx, image, PDF_NAME(DecodeParms));
            pdf_dict_del(ctx, image, PDF_NAME(Decode));
        } else {
            int width = fz_pixmap_width(ctx, grey);
            int height = fz_pixmap_height(ctx, grey);
            int row = (width + 7) / 8;
            unsigned char *samples = fz_pixmap_samples(ctx, grey);
            int stride = fz_pixmap_stride(ctx, grey);
            bits = (unsigned char *)calloc((size_t)row * (size_t)height, 1);
            if (bits == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory converting an image");
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    // One is white, as the page writer's bilevel pages use it.
                    if (samples[(size_t)y * (size_t)stride + (size_t)x] >= 128) {
                        bits[(size_t)y * (size_t)row + (size_t)(x / 8)] |= (unsigned char)(0x80 >> (x % 8));
                    }
                }
            }
            encoded = fz_compress_ccitt_fax_g4(ctx, bits, width, height, row);
            pdf_dict_put(ctx, image, PDF_NAME(ColorSpace), PDF_NAME(DeviceGray));
            pdf_dict_put_int(ctx, image, PDF_NAME(BitsPerComponent), 1);
            pdf_dict_put(ctx, image, PDF_NAME(Filter), PDF_NAME(CCITTFaxDecode));
            pdf_dict_del(ctx, image, PDF_NAME(Decode));
            pdf_obj *parms = pdf_dict_put_dict(ctx, image, PDF_NAME(DecodeParms), 3);
            pdf_dict_put_int(ctx, parms, PDF_NAME(K), -1);
            pdf_dict_put_int(ctx, parms, PDF_NAME(Columns), width);
            pdf_dict_put_int(ctx, parms, PDF_NAME(Rows), height);
        }
        pdf_update_stream(ctx, doc, image, encoded, 1);
    }
    fz_always(ctx) {
        free(bits);
        fz_drop_buffer(ctx, encoded);
        fz_drop_pixmap(ctx, grey);
        fz_drop_pixmap(ctx, pixmap);
        fz_drop_image(ctx, loaded);
    }
    fz_catch(ctx) {
        // The image stays as it was.
    }
}

// Converts every image the output's pages draw. A shared image is listed by each page that uses it; once converted it is no
// longer colour or 8-bit, so the second visit leaves it alone.
static void convert_images(fz_context *ctx, pdf_document *doc, int mode, int quality) {
    int count = pdf_count_pages(ctx, doc);
    for (int index = 0; index < count; index++) {
        pdf_obj *page = pdf_lookup_page_obj(ctx, doc, index);
        pdf_obj *resources = pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources));
        if (resources == NULL) continue;
        resources = pdf_resolve_indirect(ctx, resources);
        pdf_obj *xobjects = pdf_dict_get(ctx, resources, PDF_NAME(XObject));
        if (xobjects == NULL) continue;
        xobjects = pdf_resolve_indirect(ctx, xobjects);
        int entries = pdf_dict_len(ctx, xobjects);
        for (int entry = 0; entry < entries; entry++) {
            convert_image(ctx, doc, pdf_dict_get_val(ctx, xobjects, entry), mode, quality);
        }
    }
}

// Recompresses the output's images: colour and grey images are downsampled to [maxDpi] when they are above it, and
// re-encoded as JPEG at [quality]; a bilevel image is left as it is. The writer keeps a recompressed image only when it is
// smaller (MuPDF's "when smaller" rule), so this never grows a file.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_rewriteImages(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint maxDpi, jint quality, jint colorMode) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL || maxDpi <= 0 || quality <= 0 || colorMode < OS_COLOR_KEEP || colorMode > OS_COLOR_BLACK_AND_WHITE) {
        set_error(s, "the image settings are out of range");
        return OS_FAILED;
    }
    char qualityText[16];
    snprintf(qualityText, sizeof(qualityText), "%d", (int)quality);
    pdf_image_rewriter_options options;
    memset(&options, 0, sizeof(options));
    options.color_lossless_image_subsample_threshold = maxDpi;
    options.color_lossless_image_subsample_to = maxDpi;
    options.color_lossy_image_subsample_threshold = maxDpi;
    options.color_lossy_image_subsample_to = maxDpi;
    options.gray_lossless_image_subsample_threshold = maxDpi;
    options.gray_lossless_image_subsample_to = maxDpi;
    options.gray_lossy_image_subsample_threshold = maxDpi;
    options.gray_lossy_image_subsample_to = maxDpi;
    options.color_lossless_image_recompress_method = FZ_RECOMPRESS_JPEG;
    options.color_lossy_image_recompress_method = FZ_RECOMPRESS_JPEG;
    options.gray_lossless_image_recompress_method = FZ_RECOMPRESS_JPEG;
    options.gray_lossy_image_recompress_method = FZ_RECOMPRESS_JPEG;
    options.color_lossless_image_recompress_quality = qualityText;
    options.color_lossy_image_recompress_quality = qualityText;
    options.gray_lossless_image_recompress_quality = qualityText;
    options.gray_lossy_image_recompress_quality = qualityText;
    options.bitonal_image_recompress_method = FZ_RECOMPRESS_NEVER;
    options.recompress_when = FZ_RECOMPRESS_WHEN_SMALLER;
    int result = 0;
    fz_try(s->ctx) {
        if (colorMode != OS_COLOR_KEEP) convert_images(s->ctx, doc, (int)colorMode, (int)quality);
        pdf_rewrite_images(s->ctx, doc, &options);
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// Writes the output in full. [encryption] is MuPDF's PDF_ENCRYPT_* value (1 none, 5 AES-256), [permissions] the PDF bits,
// and the passwords are used only when encrypting. The /ID is the caller's, so the same input gives the same bytes.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_save(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jstring destination, jstring title, jbyteArray id,
    jint encryption, jint permissions, jstring userPassword, jstring ownerPassword) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    const char *path = (*env)->GetStringUTFChars(env, destination, NULL);
    const char *name = (*env)->GetStringUTFChars(env, title, NULL);
    const char *user = (*env)->GetStringUTFChars(env, userPassword, NULL);
    const char *owner = (*env)->GetStringUTFChars(env, ownerPassword, NULL);
    jbyte *id_bytes = (*env)->GetByteArrayElements(env, id, NULL);
    jsize id_length = (*env)->GetArrayLength(env, id);
    int result = 0;
    fz_context *ctx = s->ctx;
    if (path == NULL || name == NULL || user == NULL || owner == NULL || id_bytes == NULL) {
        set_error(s, "out of memory");
        result = OS_FAILED;
    } else {
        fz_try(ctx) {
            pdf_write_options opts = pdf_default_write_options;
            opts.do_incremental = 0;
            opts.do_compress = 1;
            opts.do_compress_images = 1;
            opts.do_compress_fonts = 1;
            opts.do_garbage = 3;
            opts.dont_regenerate_id = 1;
            opts.reproducible = 1;
            opts.do_encrypt = encryption;
            opts.permissions = permissions;
            strncpy(opts.upwd_utf8, user, sizeof(opts.upwd_utf8) - 1);
            opts.upwd_utf8[sizeof(opts.upwd_utf8) - 1] = '\0';
            strncpy(opts.opwd_utf8, owner, sizeof(opts.opwd_utf8) - 1);
            opts.opwd_utf8[sizeof(opts.opwd_utf8) - 1] = '\0';

            pdf_obj *trailer = pdf_trailer(ctx, doc);
            pdf_obj *info = pdf_dict_put_dict(ctx, trailer, PDF_NAME(Info), 2);
            pdf_dict_put_text_string(ctx, info, PDF_NAME(Title), name);
            pdf_dict_put_text_string(ctx, info, PDF_NAME(Producer), "OpenScanner");
            pdf_obj *ids = pdf_dict_put_array(ctx, trailer, PDF_NAME(ID), 2);
            pdf_array_push_string(ctx, ids, (const char *)id_bytes, (size_t)id_length);
            pdf_array_push_string(ctx, ids, (const char *)id_bytes, (size_t)id_length);

            pdf_save_document(ctx, doc, path, &opts);
        }
        fz_catch(ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    if (id_bytes != NULL) (*env)->ReleaseByteArrayElements(env, id, id_bytes, JNI_ABORT);
    if (path != NULL) (*env)->ReleaseStringUTFChars(env, destination, path);
    if (name != NULL) (*env)->ReleaseStringUTFChars(env, title, name);
    if (user != NULL) (*env)->ReleaseStringUTFChars(env, userPassword, user);
    if (owner != NULL) (*env)->ReleaseStringUTFChars(env, ownerPassword, owner);
    return result;
}

// ---------------------------------------------------------------- edit in place

// Keeps the pages [kept] of source [document], in that order, each turned to the matching absolute rotation in
// [turned]. Pages not listed leave the page tree. Only the page tree and the rotated pages change, so the file can be
// saved incrementally. Returns OS_NOT_FLAT when the page tree is not one flat list of pages.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_editInPlace(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jintArray kept, jintArray turned) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    jsize n = (*env)->GetArrayLength(env, kept);
    if ((*env)->GetArrayLength(env, turned) != n) {
        set_error(s, "the page list and its rotations differ in length");
        return OS_FAILED;
    }
    jint *keep = (*env)->GetIntArrayElements(env, kept, NULL);
    jint *rotate = (*env)->GetIntArrayElements(env, turned, NULL);
    int result = 0;
    fz_context *ctx = s->ctx;
    pdf_obj *fresh = NULL;
    fz_var(fresh);
    fz_var(result);
    if (keep == NULL || rotate == NULL) {
        set_error(s, "out of memory");
        result = OS_FAILED;
    } else {
        fz_try(ctx) {
            int count = pdf_count_pages(ctx, doc);
            pdf_obj *root = pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root));
            pdf_obj *pages = pdf_dict_get(ctx, root, PDF_NAME(Pages));
            pdf_obj *kids = pdf_dict_get(ctx, pages, PDF_NAME(Kids));
            if (pages == NULL || kids == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "cannot find the page tree");
            int flat = pdf_array_len(ctx, kids) == count;
            for (int i = 0; flat && i < count; i++) {
                if (pdf_dict_get(ctx, pdf_lookup_page_obj(ctx, doc, i), PDF_NAME(Kids)) != NULL) flat = 0;
            }
            if (!flat) {
                result = OS_NOT_FLAT;
            } else {
                for (jsize i = 0; i < n; i++) {
                    if (keep[i] < 0 || keep[i] >= count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "page %d is not in the document", keep[i] + 1);
                }
                pdf_begin_operation(ctx, doc, "Edit pages");
                fz_try(ctx) {
                    // Rotations first: the page lookups use the tree as it is before the Kids array is replaced.
                    for (jsize i = 0; i < n; i++) {
                        pdf_obj *page = pdf_lookup_page_obj(ctx, doc, keep[i]);
                        pdf_dict_put_int(ctx, page, PDF_NAME(Rotate), rotate[i]);
                        pdf_dirty_obj(ctx, page);
                    }
                    fresh = pdf_new_array(ctx, doc, n);
                    for (jsize i = 0; i < n; i++) {
                        pdf_array_push(ctx, fresh, pdf_array_get(ctx, kids, keep[i]));
                    }
                    pdf_dict_put(ctx, pages, PDF_NAME(Kids), fresh);
                    pdf_dict_put_int(ctx, pages, PDF_NAME(Count), n);
                    pdf_dirty_obj(ctx, pages);
                }
                fz_always(ctx) {
                    pdf_drop_obj(ctx, fresh);
                    fresh = NULL;
                    pdf_end_operation(ctx, doc);
                }
                fz_catch(ctx) {
                    fz_rethrow(ctx);
                }
                pdf_drop_page_tree(ctx, doc);
            }
        }
        fz_catch(ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    if (keep != NULL) (*env)->ReleaseIntArrayElements(env, kept, keep, JNI_ABORT);
    if (rotate != NULL) (*env)->ReleaseIntArrayElements(env, turned, rotate, JNI_ABORT);
    return result;
}

// Appends the changes made by editInPlace to the file the document was opened from. Nothing already in the file is
// rewritten.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_saveIncremental(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || s->paths[document] == NULL) {
        set_error(s, "only a document opened from a file can be saved incrementally");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        pdf_write_options opts = pdf_default_write_options;
        opts.do_incremental = 1;
        opts.do_encrypt = 0; // PDF_ENCRYPT_KEEP: an incremental save cannot change encryption
        opts.do_garbage = 0;
        opts.do_compress = 0;
        opts.do_compress_images = 0;
        opts.do_compress_fonts = 0;
        opts.do_clean = 0;
        opts.do_sanitize = 0;
        opts.do_appearance = 0;
        opts.do_linear = 0;
        opts.do_snapshot = 0;
        pdf_save_document(s->ctx, doc, s->paths[document], &opts);
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}
