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

#include <math.h>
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
    // Where each page of the output came from: the source document and its page, or -1 and -1 for a blank page. The annotations
    // of a source page are carried over once the output is complete (carryAnnotations).
    int *page_doc;
    int *page_index;
    int page_count;
    int page_capacity;
    // The composition pieces (form XObjects of source pages and JPEG images) that drawPage names on a page, by handle. Each is a
    // reference the session owns until it ends, which must happen before its documents are dropped.
    pdf_obj **handles;
    int handle_count;
    int handle_capacity;
    // The image XObjects of the page last listed by listImages, owned by the session in the same way.
    pdf_obj **images;
    int image_count;
    int image_capacity;
    // The resource name each listed image has on its page (an empty string for an image inside a form, which is listed but not removed).
    char **image_names;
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
    // The objects the session holds refer into its documents, so they go before the documents do.
    for (int i = 0; i < s->handle_count; i++) pdf_drop_obj(ctx, s->handles[i]);
    free(s->handles);
    for (int i = 0; i < s->image_count; i++) {
        pdf_drop_obj(ctx, s->images[i]);
        free(s->image_names[i]);
    }
    free(s->images);
    free(s->image_names);
    for (int i = 0; i < s->count; i++) {
        if (s->documents[i] != NULL) pdf_drop_document(ctx, s->documents[i]);
        free(s->paths[i]);
    }
    free(s->page_doc);
    free(s->page_index);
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

// Remembers where the output's next page came from: a page of [document], or a blank page for document -1.
static void record_page(EditSession *s, int document, int index) {
    if (s->page_count == s->page_capacity) {
        int capacity = s->page_capacity == 0 ? 64 : s->page_capacity * 2;
        int *documents = (int *)realloc(s->page_doc, sizeof(int) * (size_t)capacity);
        if (documents == NULL) fz_throw(s->ctx, FZ_ERROR_SYSTEM, "out of memory recording the pages");
        s->page_doc = documents;
        int *indexes = (int *)realloc(s->page_index, sizeof(int) * (size_t)capacity);
        if (indexes == NULL) fz_throw(s->ctx, FZ_ERROR_SYSTEM, "out of memory recording the pages");
        s->page_index = indexes;
        s->page_capacity = capacity;
    }
    s->page_doc[s->page_count] = document;
    s->page_index[s->page_count] = index;
    s->page_count++;
}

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
        record_page(s, document, page);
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
        record_page(s, -1, -1);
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

// ---------------------------------------------------------------- conversion to PDF (phase 5.4b, FR-CNV-011)

// Appends page [index] of [src] to [dst] as a PDF page of the same bounds. The source page is run into a PDF device, so what
// the page draws (paths, text, pictures) is written as PDF content. The page's objects are released here either way.
static void convert_page(fz_context *ctx, fz_document *src, pdf_document *dst, int index) {
    fz_page *page = NULL;
    fz_device *dev = NULL;
    pdf_obj *resources = NULL;
    fz_buffer *contents = NULL;
    pdf_obj *added = NULL;
    fz_var(page);
    fz_var(dev);
    fz_var(resources);
    fz_var(contents);
    fz_var(added);
    fz_try(ctx) {
        page = fz_load_page(ctx, src, index);
        fz_rect box = fz_bound_page(ctx, page);
        dev = pdf_page_write(ctx, dst, box, &resources, &contents);
        fz_run_page(ctx, page, dev, fz_identity, NULL);
        fz_close_device(ctx, dev);
        added = pdf_add_page(ctx, dst, box, 0, resources, contents);
        pdf_insert_page(ctx, dst, -1, added);
    }
    fz_always(ctx) {
        if (dev != NULL) fz_drop_device(ctx, dev);
        if (added != NULL) pdf_drop_obj(ctx, added);
        if (contents != NULL) fz_drop_buffer(ctx, contents);
        if (resources != NULL) pdf_drop_obj(ctx, resources);
        if (page != NULL) fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// The outline of the source document, as bookmarks. A page the outline names but the document does not have comes back as -1.
static void collect_source_outline(fz_context *ctx, fz_document *src, Bookmarks *b) {
    fz_outline *outline = NULL;
    fz_var(outline);
    fz_try(ctx) {
        outline = fz_load_outline(ctx, src);
        walk_outline(ctx, src, outline, 0, b);
    }
    fz_always(ctx) {
        if (outline != NULL) fz_drop_outline(ctx, outline);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// Drops the bookmarks that name no page of the output, so every entry left has a page to point at. Their titles are freed.
static void keep_resolved_bookmarks(Bookmarks *b) {
    int kept = 0;
    for (int i = 0; i < b->count; i++) {
        if (b->pages[i] < 0) {
            free(b->titles[i]);
            continue;
        }
        b->titles[kept] = b->titles[i];
        b->pages[kept] = b->pages[i];
        b->depths[kept] = b->depths[i];
        kept++;
    }
    b->count = kept;
}

// Converts every page of the document at [source] to a PDF written to [destination], titled [title]. [format] is the magic MuPDF
// picks the document handler by (".xps" or ".oxps"). The pages keep their size and their drawing; the outline, when it can be
// read, becomes the PDF's bookmarks, and an outline that cannot be read is left out rather than failing the conversion.
// Returns the number of pages written, or OS_FAILED with the reason in lastError(). A document with no pages fails.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_convertToPdf(
    JNIEnv *env, jclass clazz, jlong handle, jstring source, jstring format, jstring destination, jstring title) {
    (void)clazz;
    EditSession *s = session_of(handle);
    const char *path = (*env)->GetStringUTFChars(env, source, NULL);
    const char *magic = (*env)->GetStringUTFChars(env, format, NULL);
    const char *out = (*env)->GetStringUTFChars(env, destination, NULL);
    const char *name = (*env)->GetStringUTFChars(env, title, NULL);
    if (path == NULL || magic == NULL || out == NULL || name == NULL) {
        set_error(s, "out of memory");
        if (path != NULL) (*env)->ReleaseStringUTFChars(env, source, path);
        if (magic != NULL) (*env)->ReleaseStringUTFChars(env, format, magic);
        if (out != NULL) (*env)->ReleaseStringUTFChars(env, destination, out);
        if (name != NULL) (*env)->ReleaseStringUTFChars(env, title, name);
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    fz_stream *stream = NULL;
    fz_document *document = NULL;
    pdf_document *dst = NULL;
    Bookmarks marks;
    memset(&marks, 0, sizeof(marks));
    int pages = 0;
    fz_var(stream);
    fz_var(document);
    fz_var(dst);
    fz_var(pages);
    fz_try(ctx) {
        fz_register_document_handlers(ctx);
        stream = fz_open_file(ctx, path);
        document = fz_open_document_with_stream(ctx, magic, stream);
        pages = fz_count_pages(ctx, document);
        if (pages < 1) fz_throw(ctx, FZ_ERROR_FORMAT, "the document has no pages");
        dst = pdf_create_document(ctx);
        for (int i = 0; i < pages; i++) convert_page(ctx, document, dst, i);
        // The outline is optional: one that cannot be read leaves the PDF without bookmarks.
        fz_try(ctx) {
            collect_source_outline(ctx, document, &marks);
        }
        fz_catch(ctx) {
            bookmarks_free(&marks);
        }
        keep_resolved_bookmarks(&marks);
        if (marks.count > 0) {
            write_bookmarks(ctx, dst, marks.count, (const char **)marks.titles, marks.pages, marks.depths);
        }
        pdf_obj *trailer = pdf_trailer(ctx, dst);
        pdf_obj *info = pdf_dict_put_dict(ctx, trailer, PDF_NAME(Info), 2);
        pdf_dict_put_text_string(ctx, info, PDF_NAME(Title), name);
        pdf_dict_put_text_string(ctx, info, PDF_NAME(Producer), "OpenScanner");
        pdf_write_options opts = pdf_default_write_options;
        opts.do_incremental = 0;
        opts.do_compress = 1;
        opts.do_compress_images = 1;
        opts.do_compress_fonts = 1;
        opts.do_garbage = 3;
        opts.reproducible = 1;
        pdf_save_document(ctx, dst, out, &opts);
    }
    fz_always(ctx) {
        bookmarks_free(&marks);
        if (dst != NULL) pdf_drop_document(ctx, dst);
        // The document keeps its own reference to the stream, so this one is released here either way.
        if (document != NULL) fz_drop_document(ctx, document);
        if (stream != NULL) fz_drop_stream(ctx, stream);
    }
    fz_catch(ctx) {
        remember(s);
        pages = OS_FAILED;
    }
    (*env)->ReleaseStringUTFChars(env, source, path);
    (*env)->ReleaseStringUTFChars(env, format, magic);
    (*env)->ReleaseStringUTFChars(env, destination, out);
    (*env)->ReleaseStringUTFChars(env, title, name);
    return pages;
}

// ---------------------------------------------------------------- grayscale and black-and-white (phase 3.5, FR-PDF-004)

// The colour modes, as Kotlin's PdfColorMode codes them.
#define OS_COLOR_KEEP 0
#define OS_COLOR_GRAYSCALE 1
#define OS_COLOR_BLACK_AND_WHITE 2

// Converts one image of the output in place (a pixel pass, not a re-encode of its bytes). A colour image is decoded at its own
// size and converted to grey. Grayscale writes it back as lossless (Flate) grey, which the image rewrite that follows downsamples
// and encodes as JPEG at [quality] once, kept only when smaller; writing a JPEG here made two lossy generations, the first with
// no "smaller" check. Black-and-white thresholds it at mid grey and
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
    unsigned char *rows = NULL;
    unsigned char *deflated = NULL;
    fz_var(loaded);
    fz_var(pixmap);
    fz_var(grey);
    fz_var(encoded);
    fz_var(bits);
    fz_var(rows);
    fz_var(deflated);
    fz_try(ctx) {
        loaded = pdf_load_image(ctx, doc, image);
        pixmap = fz_get_pixmap_from_image(ctx, loaded, NULL, NULL, NULL, NULL);
        if (fz_pixmap_alpha(ctx, pixmap) != 0) fz_throw(ctx, FZ_ERROR_ARGUMENT, "an image with transparency is kept");
        if (mode == OS_COLOR_GRAYSCALE && fz_pixmap_components(ctx, pixmap) == 1) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "an image already in grey is kept");
        }
        grey = fz_convert_pixmap(ctx, pixmap, fz_device_gray(ctx), NULL, NULL, fz_default_color_params, 0);
        if (mode == OS_COLOR_GRAYSCALE) {
            (void)quality;
            int width = fz_pixmap_width(ctx, grey);
            int height = fz_pixmap_height(ctx, grey);
            int stride = fz_pixmap_stride(ctx, grey);
            unsigned char *samples = fz_pixmap_samples(ctx, grey);
            size_t plain = (size_t)width * (size_t)height;
            rows = (unsigned char *)fz_malloc(ctx, plain > 0 ? plain : 1);
            for (int y = 0; y < height; y++) {
                memcpy(rows + (size_t)y * (size_t)width, samples + (size_t)y * (size_t)stride, (size_t)width);
            }
            size_t packed = 0;
            deflated = fz_new_deflated_data(ctx, &packed, rows, plain, FZ_DEFLATE_DEFAULT);
            encoded = fz_new_buffer_from_data(ctx, deflated, packed);
            deflated = NULL;  // the buffer owns it now
            pdf_dict_put(ctx, image, PDF_NAME(ColorSpace), PDF_NAME(DeviceGray));
            pdf_dict_put_int(ctx, image, PDF_NAME(BitsPerComponent), 8);
            pdf_dict_put(ctx, image, PDF_NAME(Filter), PDF_NAME(FlateDecode));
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
        fz_free(ctx, rows);
        fz_free(ctx, deflated);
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
    jint encryption, jint permissions, jstring userPassword, jstring ownerPassword, jboolean objectStreams) {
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
            // Object streams pack the small objects of the file into compressed streams (FR-PDF-020).
            opts.do_use_objstms = objectStreams ? 1 : 0;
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

// ---------------------------------------------------------------- annotations (phase 3.5, carried into composed copies)

// Grafting copies an object with everything it refers to, so an annotation's page reference, its link destination and its
// reply thread would each copy whole pages and comments that the output does not use. Those references are taken out of the
// source first, and the copy is given the output's own page and destination instead.

static pdf_obj *resolve_or_null(fz_context *ctx, pdf_obj *obj) {
    return obj != NULL ? pdf_resolve_indirect(ctx, obj) : NULL;
}

// Whether output page [output] is a second copy of a source page that an earlier output page already is. Its annotations cannot
// share the first copy's objects, so they are copied afresh.
static int is_duplicate_page(EditSession *s, int output) {
    for (int j = 0; j < output; j++) {
        if (s->page_doc[j] == s->page_doc[output] && s->page_index[j] == s->page_index[output]) return 1;
    }
    return 0;
}

// The output page that shows page [target] of source document [src_doc], or -1 when the output does not show it.
static int output_page_showing(EditSession *s, int src_doc, pdf_obj *target) {
    fz_context *ctx = s->ctx;
    pdf_obj *wanted = resolve_or_null(ctx, target);
    for (int j = 0; j < s->page_count; j++) {
        if (s->page_doc[j] != src_doc || s->page_index[j] < 0) continue;
        pdf_obj *page = pdf_lookup_page_obj(ctx, s->documents[src_doc], s->page_index[j]);
        if (resolve_or_null(ctx, page) == wanted) return j;
    }
    return -1;
}

// Takes the kids out of the field tree above a widget in the source, so that copying the widget does not copy every other widget
// of its field. The copy is given back the kids the output shows, by attach_widget.
static void detach_field_kids(fz_context *ctx, pdf_obj *widget) {
    pdf_obj *node = resolve_or_null(ctx, pdf_dict_get(ctx, widget, PDF_NAME(Parent)));
    for (int depth = 0; node != NULL && depth < 64; depth++) {
        pdf_dict_del(ctx, node, PDF_NAME(Kids));
        node = resolve_or_null(ctx, pdf_dict_get(ctx, node, PDF_NAME(Parent)));
    }
}

// Whether a field in [fields] already has the name [candidate].
static int field_name_used(fz_context *ctx, pdf_obj *fields, const char *candidate) {
    int count = pdf_array_len(ctx, fields);
    for (int i = 0; i < count; i++) {
        pdf_obj *field = resolve_or_null(ctx, pdf_array_get(ctx, fields, i));
        if (field == NULL) continue;
        const char *name = pdf_dict_get_text_string(ctx, field, PDF_NAME(T));
        if (name != NULL && strcmp(name, candidate) == 0) return 1;
    }
    return 0;
}

// Adds a root field to the document's form. A field of the same name as one already there is renamed (name_2, name_3 ...), since
// the name is what a form reader uses to tell two fields apart.
static void add_root_field(fz_context *ctx, pdf_obj *catalog, pdf_obj *field) {
    pdf_obj *acro = resolve_or_null(ctx, pdf_dict_get(ctx, catalog, PDF_NAME(AcroForm)));
    if (acro == NULL) acro = pdf_dict_put_dict(ctx, catalog, PDF_NAME(AcroForm), 2);
    pdf_obj *fields = resolve_or_null(ctx, pdf_dict_get(ctx, acro, PDF_NAME(Fields)));
    if (fields == NULL) fields = pdf_dict_put_array(ctx, acro, PDF_NAME(Fields), 4);
    if (pdf_array_contains(ctx, fields, field)) return;
    pdf_obj *field_dict = resolve_or_null(ctx, field);
    const char *current = pdf_dict_get_text_string(ctx, field_dict, PDF_NAME(T));
    char base[200];
    char candidate[256];
    strncpy(base, current != NULL ? current : "field", sizeof(base) - 1);
    base[sizeof(base) - 1] = '\0';
    strncpy(candidate, base, sizeof(candidate) - 1);
    candidate[sizeof(candidate) - 1] = '\0';
    int suffix = 2;
    while (field_name_used(ctx, fields, candidate) && suffix < 100000) {
        snprintf(candidate, sizeof(candidate), "%s_%d", base, suffix);
        suffix++;
    }
    pdf_dict_put_text_string(ctx, field_dict, PDF_NAME(T), candidate);
    pdf_array_push(ctx, fields, field);
}

// Attaches a copied widget to its copied field tree: each parent gets the widget (or the parent below it) among its kids, and the
// root field joins the document's form.
static void attach_widget(fz_context *ctx, pdf_obj *catalog, pdf_obj *widget) {
    pdf_obj *child = widget;
    for (int depth = 0; depth < 64; depth++) {
        pdf_obj *parent_ref = pdf_dict_get(ctx, resolve_or_null(ctx, child), PDF_NAME(Parent));
        if (parent_ref == NULL) {
            add_root_field(ctx, catalog, child);
            return;
        }
        pdf_obj *parent = resolve_or_null(ctx, parent_ref);
        pdf_obj *kids = resolve_or_null(ctx, pdf_dict_get(ctx, parent, PDF_NAME(Kids)));
        if (kids == NULL) kids = pdf_dict_put_array(ctx, parent, PDF_NAME(Kids), 1);
        if (!pdf_array_contains(ctx, kids, child)) pdf_array_push(ctx, kids, child);
        child = parent_ref;
    }
}

// Returns a copy of annotation [entry] (a reference in the list of source page [src_doc]) for the output page [output_page]: owned,
// or NULL for an annotation that is not carried (a pop-up, or one that cannot be read).
static pdf_obj *copy_annotation(EditSession *s, int output_page, int src_doc, pdf_obj *entry, int duplicate) {
    fz_context *ctx = s->ctx;
    pdf_document *dst = s->documents[s->output];
    pdf_obj *annot = resolve_or_null(ctx, entry);
    if (annot == NULL || !pdf_is_dict(ctx, annot)) return NULL;
    const char *subtype = pdf_dict_get_name(ctx, annot, PDF_NAME(Subtype));
    if (subtype == NULL || strcmp(subtype, "Popup") == 0) return NULL;
    int widget = strcmp(subtype, "Widget") == 0;

    // A link's destination is rewritten to the output's copy of its page, when the output has that page.
    pdf_obj *new_dest = NULL;
    pdf_obj *dest = resolve_or_null(ctx, pdf_dict_get(ctx, annot, PDF_NAME(Dest)));
    if (dest != NULL && pdf_is_array(ctx, dest) && pdf_array_len(ctx, dest) > 0) {
        int target = output_page_showing(s, src_doc, pdf_array_get(ctx, dest, 0));
        if (target >= 0) {
            int length = pdf_array_len(ctx, dest);
            new_dest = pdf_new_array(ctx, dst, length);
            pdf_array_push(ctx, new_dest, page_reference(ctx, dst, target));
            for (int i = 1; i < length; i++) pdf_array_push(ctx, new_dest, pdf_array_get(ctx, dest, i));
        }
    }
    pdf_dict_del(ctx, annot, PDF_NAME(Dest));
    pdf_dict_del(ctx, annot, PDF_NAME(P));
    pdf_dict_del(ctx, annot, PDF_NAME(Popup));
    pdf_dict_del(ctx, annot, PDF_NAME(IRT));
    pdf_obj *action = resolve_or_null(ctx, pdf_dict_get(ctx, annot, PDF_NAME(A)));
    if (action != NULL) {
        const char *type = pdf_dict_get_name(ctx, action, PDF_NAME(S));
        if (type != NULL && (strcmp(type, "GoTo") == 0 || strcmp(type, "GoToR") == 0)) pdf_dict_del(ctx, annot, PDF_NAME(A));
    }
    if (widget) detach_field_kids(ctx, annot);

    pdf_obj *copy = NULL;
    if (duplicate) {
        copy = pdf_graft_object(ctx, dst, entry);
    } else {
        if (s->maps[src_doc] == NULL) s->maps[src_doc] = pdf_new_graft_map(ctx, dst);
        copy = pdf_graft_mapped_object(ctx, s->maps[src_doc], entry);
    }
    pdf_obj *copy_dict = resolve_or_null(ctx, copy);
    pdf_dict_put(ctx, copy_dict, PDF_NAME(P), page_reference(ctx, dst, output_page));
    if (new_dest != NULL) pdf_dict_put_drop(ctx, copy_dict, PDF_NAME(Dest), new_dest);
    if (widget) attach_widget(ctx, pdf_dict_get(ctx, pdf_trailer(ctx, dst), PDF_NAME(Root)), copy);
    return copy;
}

// Carries the annotations of every source page into its output copy, and the form fields of the widgets with them.
static void carry_annotations(EditSession *s, int output) {
    fz_context *ctx = s->ctx;
    pdf_document *dst = s->documents[output];
    int count = pdf_count_pages(ctx, dst);
    for (int page = 0; page < count && page < s->page_count; page++) {
        int src_doc = s->page_doc[page];
        if (src_doc < 0 || src_doc >= s->count || src_doc == output || s->documents[src_doc] == NULL) continue;
        pdf_obj *src_page = pdf_lookup_page_obj(ctx, s->documents[src_doc], s->page_index[page]);
        pdf_obj *annots = resolve_or_null(ctx, pdf_dict_get(ctx, src_page, PDF_NAME(Annots)));
        if (annots == NULL || !pdf_is_array(ctx, annots)) continue;
        int entries = pdf_array_len(ctx, annots);
        if (entries == 0) continue;
        int duplicate = is_duplicate_page(s, page);
        pdf_obj *copies = pdf_new_array(ctx, dst, entries);
        for (int k = 0; k < entries; k++) {
            pdf_obj *entry = pdf_array_get(ctx, annots, k);
            pdf_obj *copy = NULL;
            fz_var(copy);
            fz_try(ctx) {
                copy = copy_annotation(s, page, src_doc, entry, duplicate);
            }
            fz_catch(ctx) {
                // An annotation that cannot be carried is left out; the rest of the page is still written.
                copy = NULL;
            }
            if (copy != NULL) {
                pdf_array_push(ctx, copies, copy);
                pdf_drop_obj(ctx, copy);
            }
        }
        pdf_dict_put(ctx, pdf_lookup_page_obj(ctx, dst, page), PDF_NAME(Annots), copies);
        pdf_drop_obj(ctx, copies);
    }
}

// Carries the annotations and form widgets of the output's source pages into the output. Call it once every page is added and
// before the output is written.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_carryAnnotations(
    JNIEnv *env, jclass clazz, jlong handle, jint output) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    if (document_at(s, output) == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        carry_annotations(s, output);
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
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

// ---------------------------------------------------------------- expert compression (phase 5.5, FR-PDF-020)

// Fonts are subset to the glyphs the output draws. MuPDF calls this experimental; a failure fails the write, which is then retried
// without the option by the caller's choice (the output is never half written).
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_subsetFonts(
    JNIEnv *env, jclass clazz, jlong handle, jint output) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        pdf_subset_fonts(s->ctx, doc, 0, NULL);
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// Removes the thumbnail images of every page of [output] (FR-PDF-020, drop thumbnails). The page's own image is not touched.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_dropThumbnails(
    JNIEnv *env, jclass clazz, jlong handle, jint output) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        int count = pdf_count_pages(s->ctx, doc);
        for (int index = 0; index < count; index++) {
            pdf_obj *page = pdf_lookup_page_obj(s->ctx, doc, index);
            if (pdf_dict_get(s->ctx, page, PDF_NAME(Thumb)) != NULL) {
                pdf_dict_dels(s->ctx, page, "Thumb");
                pdf_dirty_obj(s->ctx, page);
            }
        }
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// ---------------------------------------------------------------- image inventory (phase 5.5, FR-PDF-020)

// A device that records every image the page draws, with the matrix it is drawn with. MuPDF caches a decoded image by its
// dictionary, so the address of an image XObject's fz_image is the same whether the page or the inventory asks for it.
typedef struct {
    fz_device base;
    fz_image **images;
    fz_matrix *matrices;
    int count;
    int capacity;
} PlacementDevice;

static void placement_fill_image(fz_context *ctx, fz_device *dev, fz_image *image, fz_matrix ctm, float alpha, fz_color_params color_params) {
    PlacementDevice *placements = (PlacementDevice *)dev;
    (void)alpha;
    (void)color_params;
    if (placements->count == placements->capacity) {
        int next = placements->capacity == 0 ? 32 : placements->capacity * 2;
        fz_image **images = realloc(placements->images, sizeof(*images) * (size_t)next);
        fz_matrix *matrices = realloc(placements->matrices, sizeof(*matrices) * (size_t)next);
        if (images == NULL || matrices == NULL) {
            free(images);
            free(matrices);
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing images");
        }
        placements->images = images;
        placements->matrices = matrices;
        placements->capacity = next;
    }
    placements->images[placements->count] = image;
    placements->matrices[placements->count] = ctm;
    placements->count++;
}

static void placement_drop(fz_context *ctx, fz_device *dev) {
    (void)ctx;
    PlacementDevice *placements = (PlacementDevice *)dev;
    free(placements->images);
    free(placements->matrices);
    placements->images = NULL;
    placements->matrices = NULL;
}

static fz_device *placement_device_new(fz_context *ctx) {
    PlacementDevice *placements = fz_new_derived_device(ctx, PlacementDevice);
    placements->images = NULL;
    placements->matrices = NULL;
    placements->count = 0;
    placements->capacity = 0;
    placements->base.fill_image = placement_fill_image;
    placements->base.drop_device = placement_drop;
    return &placements->base;
}

// The image XObjects a page's own resources name, in dictionary order: the name (a copy the caller frees), and the entry as it
// is stored (usually an indirect reference). Returns how many were found, at most [capacity].
static int image_xobjects(fz_context *ctx, pdf_obj *page, char **names, pdf_obj **objects, int capacity) {
    pdf_obj *inherited = pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources));
    if (inherited == NULL) return 0;
    pdf_obj *xobjects = pdf_dict_get(ctx, pdf_resolve_indirect(ctx, inherited), PDF_NAME(XObject));
    if (xobjects == NULL) return 0;
    xobjects = pdf_resolve_indirect(ctx, xobjects);
    int found = 0;
    int entries = pdf_dict_len(ctx, xobjects);
    for (int entry = 0; entry < entries && found < capacity; entry++) {
        pdf_obj *value = pdf_dict_get_val(ctx, xobjects, entry);
        pdf_obj *resolved = pdf_resolve_indirect(ctx, value);
        if (resolved == NULL || !pdf_is_dict(ctx, resolved)) continue;
        const char *subtype = pdf_dict_get_name(ctx, resolved, PDF_NAME(Subtype));
        if (subtype == NULL || strcmp(subtype, "Image") != 0) continue;
        names[found] = copy_string(pdf_to_name(ctx, pdf_dict_get_key(ctx, xobjects, entry)));
        objects[found] = value;
        found++;
    }
    return found;
}

#define OS_IMAGE_FIELDS 10
#define OS_IMAGE_CAPACITY 512

// Describes every image XObject the page names: [object number, pixel width, pixel height, bits per component, components,
// stored bytes, displayed width in points, displayed height in points, left and top of the box it is drawn in], ten floats per
// image, in the order of [pageImageNames]. The displayed size and the box are 0 when the page does not draw the image itself
// (a form draws it, for instance). The box is in page space, points, y down, the same space as the text lines' boxes.
JNIEXPORT jfloatArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageImageInfo(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc)) {
        set_error(s, "no such page");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    char *names[OS_IMAGE_CAPACITY];
    pdf_obj *objects[OS_IMAGE_CAPACITY];
    int count = 0;
    pdf_page *pg = NULL;
    fz_device *dev = NULL;
    float *values = NULL;
    jfloatArray result = NULL;
    fz_var(count);
    fz_var(pg);
    fz_var(dev);
    fz_var(values);
    fz_var(result);
    fz_try(ctx) {
        pdf_obj *page_obj = pdf_lookup_page_obj(ctx, doc, page);
        count = image_xobjects(ctx, page_obj, names, objects, OS_IMAGE_CAPACITY);
        pg = pdf_load_page(ctx, doc, page);
        dev = placement_device_new(ctx);
        fz_run_page(ctx, &pg->super, dev, fz_identity, NULL);
        fz_close_device(ctx, dev);
        PlacementDevice *placements = (PlacementDevice *)dev;
        values = calloc((size_t)count * OS_IMAGE_FIELDS + 1, sizeof(float));
        if (values == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory describing images");
        for (int i = 0; i < count; i++) {
            float *row = values + i * OS_IMAGE_FIELDS;
            pdf_obj *stream = pdf_resolve_indirect(ctx, objects[i]);
            fz_image *image = pdf_load_image(ctx, doc, stream);
            row[0] = (float)pdf_to_num(ctx, objects[i]);
            row[1] = (float)image->w;
            row[2] = (float)image->h;
            row[3] = (float)image->bpc;
            row[4] = (float)image->n;
            fz_buffer *raw = pdf_load_raw_stream(ctx, stream);
            row[5] = (float)fz_buffer_storage(ctx, raw, NULL);
            fz_drop_buffer(ctx, raw);
            for (int p = 0; p < placements->count; p++) {
                if (placements->images[p] == image) {
                    fz_matrix m = placements->matrices[p];
                    row[6] = sqrtf(m.a * m.a + m.b * m.b);
                    row[7] = sqrtf(m.c * m.c + m.d * m.d);
                    // The unit square of the image maps to four corners; their bounds are the box the image is drawn in.
                    float xs[4] = { m.e, m.e + m.a, m.e + m.c, m.e + m.a + m.c };
                    float ys[4] = { m.f, m.f + m.b, m.f + m.d, m.f + m.b + m.d };
                    float left = xs[0];
                    float top = ys[0];
                    for (int corner = 1; corner < 4; corner++) {
                        left = fminf(left, xs[corner]);
                        top = fminf(top, ys[corner]);
                    }
                    row[8] = left;
                    row[9] = top;
                }
            }
            fz_drop_image(ctx, image);
        }
        jsize n = (jsize)(count * OS_IMAGE_FIELDS);
        result = (*env)->NewFloatArray(env, n);
        if (result != NULL && n > 0) (*env)->SetFloatArrayRegion(env, result, 0, n, values);
    }
    fz_always(ctx) {
        if (dev != NULL) fz_drop_device(ctx, dev);
        if (pg != NULL) pdf_drop_page(ctx, pg);
        free(values);
        for (int i = 0; i < count; i++) free(names[i]);
    }
    fz_catch(ctx) {
        remember(s);
        result = NULL;
    }
    return result;
}

// The XObject names of the page's image XObjects, in the order [pageImageInfo] describes them.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageImageNames(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc)) {
        set_error(s, "no such page");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    char *names[OS_IMAGE_CAPACITY];
    pdf_obj *objects[OS_IMAGE_CAPACITY];
    int count = 0;
    jobjectArray result = NULL;
    fz_var(result);
    fz_try(ctx) {
        count = image_xobjects(ctx, pdf_lookup_page_obj(ctx, doc, page), names, objects, OS_IMAGE_CAPACITY);
        jclass string_class = (*env)->FindClass(env, "java/lang/String");
        result = (*env)->NewObjectArray(env, count, string_class, NULL);
        for (int i = 0; result != NULL && i < count; i++) {
            jstring name = (*env)->NewStringUTF(env, names[i]);
            (*env)->SetObjectArrayElement(env, result, i, name);
            (*env)->DeleteLocalRef(env, name);
        }
    }
    fz_always(ctx) {
        for (int i = 0; i < count; i++) free(names[i]);
    }
    fz_catch(ctx) {
        remember(s);
        result = NULL;
    }
    return result;
}

// Defined with the content editing below; declared here because the per-image recompression uses it.
static pdf_obj *page_subdict(fz_context *ctx, pdf_document *doc, pdf_obj *page, pdf_obj *key);

// Recompresses one image XObject of a page (FR-PDF-020, per-image DPI and quality). The image is scaled down, never up, so that
// its pixels are no more than [maxDpi] at the size the page displays it ([displayWidth] by [displayHeight] points; a zero size
// leaves the scale alone), and re-encoded as JPEG at [quality]. Returns 1 when the image was rewritten, 0 when it was left as it is
// (a mask, a transparent or bilevel image, an inline image, or one already at or below the target), and a negative status on failure.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_rewriteImageOn(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint page, jstring name, jint maxDpi, jint quality,
    jfloat displayWidth, jfloat displayHeight) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL || output != s->output || page < 0 || page >= pdf_count_pages(s->ctx, doc) || maxDpi <= 0 ||
        quality < 1 || quality > 100) {
        set_error(s, "the image settings are out of range");
        return OS_FAILED;
    }
    const char *key = (*env)->GetStringUTFChars(env, name, NULL);
    if (key == NULL) {
        set_error(s, "out of memory");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    fz_image *loaded = NULL;
    fz_pixmap *pixmap = NULL;
    fz_pixmap *rgb = NULL;
    fz_buffer *encoded = NULL;
    int rewritten = 0;
    int result = 0;
    fz_var(loaded);
    fz_var(pixmap);
    fz_var(rgb);
    fz_var(encoded);
    fz_var(rewritten);
    fz_var(result);
    fz_try(ctx) {
        pdf_obj *page_obj = pdf_lookup_page_obj(ctx, doc, page);
        pdf_obj *xobjects = page_subdict(ctx, doc, page_obj, PDF_NAME(XObject));
        pdf_obj *entry = pdf_dict_gets(ctx, xobjects, key);
        if (entry == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the page has no image named %s", key);
        pdf_obj *stream = pdf_resolve_indirect(ctx, entry);
        const char *subtype = pdf_dict_get_name(ctx, stream, PDF_NAME(Subtype));
        int eligible = pdf_is_indirect(ctx, entry) && subtype != NULL && strcmp(subtype, "Image") == 0 &&
            pdf_dict_get(ctx, stream, PDF_NAME(SMask)) == NULL && pdf_dict_get(ctx, stream, PDF_NAME(Mask)) == NULL &&
            !pdf_dict_get_bool(ctx, stream, PDF_NAME(ImageMask)) && pdf_dict_get_int(ctx, stream, PDF_NAME(BitsPerComponent)) != 1;
        if (eligible) {
            loaded = pdf_load_image(ctx, doc, stream);
            fz_matrix target;
            fz_matrix *ctm = NULL;
            int width = loaded->w;
            int height = loaded->h;
            if (displayWidth > 0 && displayHeight > 0) {
                float fit_w = displayWidth / 72.0f * (float)maxDpi;
                float fit_h = displayHeight / 72.0f * (float)maxDpi;
                float scale = 1.0f;
                if (fit_w < (float)loaded->w && fit_w > 0) scale = fit_w / (float)loaded->w;
                if (fit_h < (float)loaded->h * scale && fit_h > 0) scale = fit_h / (float)loaded->h;
                if (scale < 1.0f) {
                    width = (int)(loaded->w * scale + 0.5f);
                    height = (int)(loaded->h * scale + 0.5f);
                    if (width < 1) width = 1;
                    if (height < 1) height = 1;
                    target = fz_make_matrix((float)width, 0, 0, (float)height, 0, 0);
                    ctm = &target;
                }
            }
            pixmap = fz_get_pixmap_from_image(ctx, loaded, NULL, ctm, &width, &height);
            if (fz_pixmap_alpha(ctx, pixmap) == 0) {
                fz_pixmap *out = pixmap;
                int components = fz_pixmap_components(ctx, pixmap);
                if (components != 1 && components != 3) {
                    rgb = fz_convert_pixmap(ctx, pixmap, fz_device_rgb(ctx), NULL, NULL, fz_default_color_params, 0);
                    out = rgb;
                    components = 3;
                }
                encoded = fz_new_buffer_from_pixmap_as_jpeg(ctx, out, fz_default_color_params, quality, 0);
                pdf_dict_put_int(ctx, stream, PDF_NAME(Width), fz_pixmap_width(ctx, out));
                pdf_dict_put_int(ctx, stream, PDF_NAME(Height), fz_pixmap_height(ctx, out));
                pdf_dict_put_int(ctx, stream, PDF_NAME(BitsPerComponent), 8);
                pdf_dict_put(ctx, stream, PDF_NAME(ColorSpace), components == 1 ? PDF_NAME(DeviceGray) : PDF_NAME(DeviceRGB));
                pdf_dict_put(ctx, stream, PDF_NAME(Filter), PDF_NAME(DCTDecode));
                pdf_dict_dels(ctx, stream, "DecodeParms");
                pdf_dict_dels(ctx, stream, "Decode");
                pdf_update_stream(ctx, doc, stream, encoded, 1);
                rewritten = 1;
            }
        }
        result = rewritten;
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, encoded);
        fz_drop_pixmap(ctx, rgb);
        fz_drop_pixmap(ctx, pixmap);
        fz_drop_image(ctx, loaded);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseStringUTFChars(env, name, key);
    return result;
}

// ---------------------------------------------------------------- content editing (phase 5.5, FR-PDF-012)

#define OS_MISSING_GLYPH (-5)

// The page's own resources. An inherited dictionary is copied onto the page first, so an edit lands on this page alone.
static pdf_obj *page_resources(fz_context *ctx, pdf_document *doc, pdf_obj *page) {
    pdf_obj *own = pdf_dict_get(ctx, page, PDF_NAME(Resources));
    if (own == NULL) {
        pdf_obj *inherited = pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources));
        pdf_obj *copy = inherited != NULL ? pdf_copy_dict(ctx, pdf_resolve_indirect(ctx, inherited)) : pdf_new_dict(ctx, doc, 4);
        pdf_dict_put(ctx, page, PDF_NAME(Resources), copy);
        pdf_drop_obj(ctx, copy);
    }
    return pdf_resolve_indirect(ctx, pdf_dict_get(ctx, page, PDF_NAME(Resources)));
}

// A fresh copy of one of the page's resource sub-dictionaries (Font or XObject), made in place, so that an edit to it does not
// reach another page that shares the original.
static pdf_obj *page_subdict(fz_context *ctx, pdf_document *doc, pdf_obj *page, pdf_obj *key) {
    pdf_obj *resources = page_resources(ctx, doc, page);
    pdf_obj *existing = pdf_dict_get(ctx, resources, key);
    pdf_obj *resolved = existing == NULL ? NULL : pdf_resolve_indirect(ctx, existing);
    if (resolved != NULL && !pdf_is_dict(ctx, resolved)) fz_throw(ctx, FZ_ERROR_FORMAT, "the page's resources are malformed");
    pdf_obj *copy = resolved != NULL ? pdf_copy_dict(ctx, resolved) : pdf_new_dict(ctx, doc, 4);
    pdf_dict_put(ctx, resources, key, copy);
    pdf_drop_obj(ctx, copy);
    return pdf_resolve_indirect(ctx, pdf_dict_get(ctx, resources, key));
}

// The first name prefix+n that [dict] does not hold, written to [out].
static void fresh_name(fz_context *ctx, pdf_obj *dict, const char *prefix, char *out, size_t size) {
    for (int n = 1; n < 1000000; n++) {
        snprintf(out, size, "%s%d", prefix, n);
        if (pdf_dict_gets(ctx, dict, out) == NULL) return;
    }
    fz_throw(ctx, FZ_ERROR_GENERIC, "no free resource name");
}

// A new stream object holding [text], owned by the caller.
static pdf_obj *new_text_stream(fz_context *ctx, pdf_document *doc, const char *text) {
    fz_buffer *buf = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)text, strlen(text));
    pdf_obj *stream = NULL;
    fz_try(ctx) {
        stream = pdf_add_stream(ctx, doc, buf, NULL, 0);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, buf);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
    return stream;
}

// Adds [text] to the page's content after what the page already draws. The page's own streams are kept as they are, bracketed by
// a q and a Q, and the new content is a stream of its own with its own graphics state, so a state the page left open cannot move it.
static void append_content(fz_context *ctx, pdf_document *doc, pdf_obj *page, const char *text) {
    pdf_obj *contents = pdf_dict_get(ctx, page, PDF_NAME(Contents));
    pdf_obj *list = pdf_new_array(ctx, doc, 4);
    fz_var(list);
    fz_try(ctx) {
        pdf_array_push_drop(ctx, list, new_text_stream(ctx, doc, "q\n"));
        if (contents != NULL) {
            if (pdf_is_array(ctx, contents)) {
                int n = pdf_array_len(ctx, contents);
                for (int i = 0; i < n; i++) pdf_array_push(ctx, list, pdf_array_get(ctx, contents, i));
            } else {
                pdf_array_push(ctx, list, contents);
            }
        }
        pdf_array_push_drop(ctx, list, new_text_stream(ctx, doc, "Q\n"));
        pdf_array_push_drop(ctx, list, new_text_stream(ctx, doc, text));
        pdf_dict_put(ctx, page, PDF_NAME(Contents), list);
        pdf_dirty_obj(ctx, page);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, list);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// Maps a page-space point (points, origin at the top left of the crop box, y down: the coordinates the caller uses) to the user
// space the page's content is written in. The page transform takes user space to page space, so this is its inverse.
static fz_point user_point(pdf_obj *page, fz_context *ctx, float x, float y) {
    fz_rect box;
    fz_matrix page_from_user;
    pdf_page_obj_transform(ctx, page, &box, &page_from_user);
    return fz_transform_point(fz_make_point(x, y), fz_invert_matrix(page_from_user));
}

// Encodes [utf8] as the two-byte glyph ids of [font], in hex between angle brackets, for an Identity-H font. A character the font has no
// glyph for is written to [missing] and fails the encoding; a space or a line break needs no glyph of its own.
static char *encode_glyphs(fz_context *ctx, fz_font *font, const char *utf8, size_t length, int *missing) {
    size_t runes = 0;
    for (size_t i = 0; i < length;) {
        int rune = 0;
        int used = fz_chartorunen(&rune, utf8 + i, length - i);
        if (used <= 0) break;
        i += (size_t)used;
        runes++;
    }
    char *out = fz_malloc(ctx, runes * 4 + 3);
    char *p = out;
    *p++ = '<';
    for (size_t i = 0; i < length;) {
        int rune = 0;
        int used = fz_chartorunen(&rune, utf8 + i, length - i);
        if (used <= 0) break;
        i += (size_t)used;
        int glyph = fz_encode_character(ctx, font, rune);
        if (glyph == 0 && rune != ' ' && rune != '\n' && rune != '\t') {
            *missing = rune;
            fz_free(ctx, out);
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "the font has no glyph for this character");
        }
        snprintf(p, 5, "%04X", glyph & 0xFFFF);
        p += 4;
    }
    *p++ = '>';
    *p = '\0';
    return out;
}

// Adds a line of text in an embedded font (FR-PDF-012). [font] is a TrueType or OpenType file. The text is drawn with its baseline
// starting at (x, y) in page space, [size] points high, in the colour (red, green, blue) of 0 to 1. A character the font has no
// glyph for fails with OS_MISSING_GLYPH, and lastError names it; nothing is written in that case.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_addText(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jbyteArray font, jbyteArray text, jfloat size,
    jfloat red, jfloat green, jfloat blue, jfloat x, jfloat y) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc) || size <= 0) {
        set_error(s, "the text cannot be placed on that page");
        return OS_FAILED;
    }
    jsize font_length = (*env)->GetArrayLength(env, font);
    jsize text_length = (*env)->GetArrayLength(env, text);
    jbyte *font_bytes = (*env)->GetByteArrayElements(env, font, NULL);
    jbyte *text_bytes = (*env)->GetByteArrayElements(env, text, NULL);
    fz_context *ctx = s->ctx;
    fz_buffer *font_buffer = NULL;
    fz_font *loaded = NULL;
    pdf_obj *font_object = NULL;
    char *hex = NULL;
    char *stream = NULL;
    int missing = 0;
    int result = 0;
    fz_var(font_buffer);
    fz_var(loaded);
    fz_var(font_object);
    fz_var(hex);
    fz_var(stream);
    fz_var(missing);
    fz_var(result);
    if (font_bytes == NULL || text_bytes == NULL) {
        set_error(s, "out of memory");
        result = OS_FAILED;
    } else {
        fz_try(ctx) {
            pdf_obj *page_obj = pdf_lookup_page_obj(ctx, doc, page);
            font_buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)font_bytes, (size_t)font_length);
            loaded = fz_new_font_from_buffer(ctx, "OpenScanner", font_buffer, 0, 0);
            hex = encode_glyphs(ctx, loaded, (const char *)text_bytes, (size_t)text_length, &missing);
            pdf_obj *fonts = page_subdict(ctx, doc, page_obj, PDF_NAME(Font));
            char name[32];
            fresh_name(ctx, fonts, "OSF", name, sizeof(name));
            font_object = pdf_add_cid_font(ctx, doc, loaded);
            pdf_dict_puts_drop(ctx, fonts, name, font_object);
            font_object = NULL;
            fz_point origin = user_point(page_obj, ctx, x, y);
            size_t capacity = strlen(hex) + 256;
            stream = fz_malloc(ctx, capacity);
            snprintf(stream, capacity,
                "q BT /%s %.3f Tf %.4f %.4f %.4f rg 1 0 0 1 %.4f %.4f Tm %s Tj ET Q\n",
                name, size, red, green, blue, origin.x, origin.y, hex);
            append_content(ctx, doc, page_obj, stream);
        }
        fz_always(ctx) {
            if (font_object != NULL) pdf_drop_obj(ctx, font_object);
            fz_free(ctx, hex);
            fz_free(ctx, stream);
            fz_drop_font(ctx, loaded);
            fz_drop_buffer(ctx, font_buffer);
        }
        fz_catch(ctx) {
            if (missing != 0) {
                char message[96];
                snprintf(message, sizeof(message), "the font has no glyph for U+%04X", missing);
                set_error(s, message);
                result = OS_MISSING_GLYPH;
            } else {
                remember(s);
                result = OS_FAILED;
            }
        }
    }
    if (font_bytes != NULL) (*env)->ReleaseByteArrayElements(env, font, font_bytes, JNI_ABORT);
    if (text_bytes != NULL) (*env)->ReleaseByteArrayElements(env, text, text_bytes, JNI_ABORT);
    return result;
}

// Adds an image to the page, drawn in the rectangle (x, y, width, height) of page space (points, y down). [bytes] is a JPEG or PNG.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_addImage(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jbyteArray bytes, jfloat x, jfloat y, jfloat width,
    jfloat height) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc) || width <= 0 || height <= 0) {
        set_error(s, "the image cannot be placed on that page");
        return OS_FAILED;
    }
    jsize length = (*env)->GetArrayLength(env, bytes);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (data == NULL) {
        set_error(s, "out of memory");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    fz_buffer *buffer = NULL;
    fz_image *image = NULL;
    pdf_obj *image_object = NULL;
    char *stream = NULL;
    int result = 0;
    fz_var(buffer);
    fz_var(image);
    fz_var(image_object);
    fz_var(stream);
    fz_var(result);
    fz_try(ctx) {
        pdf_obj *page_obj = pdf_lookup_page_obj(ctx, doc, page);
        buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)data, (size_t)length);
        image = fz_new_image_from_buffer(ctx, buffer);
        image_object = pdf_add_image(ctx, doc, image);
        pdf_obj *xobjects = page_subdict(ctx, doc, page_obj, PDF_NAME(XObject));
        char name[32];
        fresh_name(ctx, xobjects, "OSI", name, sizeof(name));
        pdf_dict_puts_drop(ctx, xobjects, name, image_object);
        image_object = NULL;
        fz_point bottom_left = user_point(page_obj, ctx, x, y + height);
        fz_point bottom_right = user_point(page_obj, ctx, x + width, y + height);
        fz_point top_left = user_point(page_obj, ctx, x, y);
        stream = fz_malloc(ctx, 256);
        // The image's unit square maps to the corners: (0,0) bottom left, (1,0) bottom right, (0,1) top left (an image's first row is its top).
        snprintf(stream, 256, "q %.4f %.4f %.4f %.4f %.4f %.4f cm /%s Do Q\n",
            bottom_right.x - bottom_left.x, bottom_right.y - bottom_left.y,
            top_left.x - bottom_left.x, top_left.y - bottom_left.y,
            bottom_left.x, bottom_left.y, name);
        append_content(ctx, doc, page_obj, stream);
    }
    fz_always(ctx) {
        if (image_object != NULL) pdf_drop_obj(ctx, image_object);
        fz_free(ctx, stream);
        fz_drop_image(ctx, image);
        fz_drop_buffer(ctx, buffer);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    return result;
}

// Replaces the image XObject [name] that the page draws with a new JPEG or PNG. The new image takes the old one's place on the
// page: the page's content still draws it through the same name, at the same size.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_replaceImage(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jstring name, jbyteArray bytes) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc)) {
        set_error(s, "the image cannot be replaced on that page");
        return OS_FAILED;
    }
    const char *key = (*env)->GetStringUTFChars(env, name, NULL);
    jsize length = (*env)->GetArrayLength(env, bytes);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (key == NULL || data == NULL) {
        set_error(s, "out of memory");
        if (key != NULL) (*env)->ReleaseStringUTFChars(env, name, key);
        if (data != NULL) (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    fz_buffer *buffer = NULL;
    fz_image *image = NULL;
    pdf_obj *image_object = NULL;
    int result = 0;
    fz_var(buffer);
    fz_var(image);
    fz_var(image_object);
    fz_var(result);
    fz_try(ctx) {
        pdf_obj *page_obj = pdf_lookup_page_obj(ctx, doc, page);
        pdf_obj *xobjects = page_subdict(ctx, doc, page_obj, PDF_NAME(XObject));
        if (pdf_dict_gets(ctx, xobjects, key) == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the page has no image named %s", key);
        buffer = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)data, (size_t)length);
        image = fz_new_image_from_buffer(ctx, buffer);
        image_object = pdf_add_image(ctx, doc, image);
        pdf_dict_puts_drop(ctx, xobjects, key, image_object);
        image_object = NULL;
        pdf_dirty_obj(ctx, page_obj);
    }
    fz_always(ctx) {
        if (image_object != NULL) pdf_drop_obj(ctx, image_object);
        fz_drop_image(ctx, image);
        fz_drop_buffer(ctx, buffer);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, name, key);
    return result;
}

// Removes the text, images and line art under the rectangle (x0, y0) to (x1, y1) of page space, for good: the redaction is applied
// to the page's content, not drawn over it (FR-PDF-018). The caller then overlays the new text, which is the redact-and-overlay
// edit of a run whose font has no glyph for the new text.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_redactRegion(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jfloat x0, jfloat y0, jfloat x1, jfloat y1) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc)) {
        set_error(s, "the region cannot be redacted on that page");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    pdf_page *pg = NULL;
    int result = 0;
    fz_var(pg);
    fz_var(result);
    fz_try(ctx) {
        pg = pdf_load_page(ctx, doc, page);
        pdf_annot *annot = pdf_create_annot(ctx, pg, PDF_ANNOT_REDACT);
        fz_try(ctx) {
            pdf_set_annot_rect(ctx, annot, fz_make_rect(fminf(x0, x1), fminf(y0, y1), fmaxf(x0, x1), fmaxf(y0, y1)));
        }
        fz_always(ctx) {
            pdf_drop_annot(ctx, annot);
        }
        fz_catch(ctx) {
            fz_rethrow(ctx);
        }
        pdf_redact_options options;
        memset(&options, 0, sizeof(options));
        options.black_boxes = 0;
        options.image_method = PDF_REDACT_IMAGE_PIXELS;
        options.line_art = PDF_REDACT_LINE_ART_NONE;
        options.text = PDF_REDACT_TEXT_REMOVE;
        pdf_redact_page(ctx, doc, pg, &options);
    }
    fz_always(ctx) {
        if (pg != NULL) pdf_drop_page(ctx, pg);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// ---------------------------------------------------------------- text lines (phase 5.5, FR-PDF-012)

// Appends one rune in modified UTF-8, the form the JVM reads with NewStringUTF: a supplementary character is a surrogate pair.
static void append_modified_utf8(fz_context *ctx, fz_buffer *out, int rune) {
    unsigned units[2];
    int count = 1;
    if (rune >= 0x10000) {
        units[0] = 0xD800u + (((unsigned)rune - 0x10000u) >> 10);
        units[1] = 0xDC00u + (((unsigned)rune - 0x10000u) & 0x3FFu);
        count = 2;
    } else {
        units[0] = (unsigned)rune;
    }
    for (int i = 0; i < count; i++) {
        unsigned u = units[i];
        if (u >= 1 && u <= 0x7F) {
            fz_append_byte(ctx, out, (int)u);
        } else if (u <= 0x7FF) {
            fz_append_byte(ctx, out, (int)(0xC0u | (u >> 6)));
            fz_append_byte(ctx, out, (int)(0x80u | (u & 0x3Fu)));
        } else {
            fz_append_byte(ctx, out, (int)(0xE0u | (u >> 12)));
            fz_append_byte(ctx, out, (int)(0x80u | ((u >> 6) & 0x3Fu)));
            fz_append_byte(ctx, out, (int)(0x80u | (u & 0x3Fu)));
        }
    }
}

// The text lines of a page in reading order. A line with no characters is skipped; the same lines come back from
// [pageTextLineTexts] and [pageTextLineBoxes], in the same order.
JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageTextLineTexts(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc)) {
        set_error(s, "no such page");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    pdf_page *pg = NULL;
    fz_stext_page *text = NULL;
    fz_buffer *out = NULL;
    unsigned char *bytes = NULL;
    jstring result = NULL;
    fz_var(pg);
    fz_var(text);
    fz_var(out);
    fz_var(result);
    fz_try(ctx) {
        pg = pdf_load_page(ctx, doc, page);
        fz_stext_options options;
        memset(&options, 0, sizeof(options));
        text = fz_new_stext_page_from_page(ctx, &pg->super, &options);
        out = fz_new_buffer(ctx, 256);
        for (fz_stext_block *block = text->first_block; block; block = block->next) {
            if (block->type != FZ_STEXT_BLOCK_TEXT) continue;
            for (fz_stext_line *line = block->u.t.first_line; line; line = line->next) {
                if (line->first_char == NULL) continue;
                for (fz_stext_char *ch = line->first_char; ch; ch = ch->next) append_modified_utf8(ctx, out, ch->c);
                fz_append_byte(ctx, out, '\n');
            }
        }
        fz_append_byte(ctx, out, 0);
        size_t size = fz_buffer_storage(ctx, out, &bytes);
        (void)size;
        result = (*env)->NewStringUTF(env, (const char *)bytes);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, out);
        fz_drop_stext_page(ctx, text);
        if (pg != NULL) pdf_drop_page(ctx, pg);
    }
    fz_catch(ctx) {
        remember(s);
        result = NULL;
    }
    return result;
}

// The boxes of the text lines [pageTextLineTexts] returns: five floats per line, the left, top, right and bottom of the line in page
// space (points, y down) and the size of its first character in points.
JNIEXPORT jfloatArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageTextLineBoxes(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || page < 0 || page >= pdf_count_pages(s->ctx, doc)) {
        set_error(s, "no such page");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    pdf_page *pg = NULL;
    fz_stext_page *text = NULL;
    float *values = NULL;
    int lines = 0;
    int capacity = 0;
    jfloatArray result = NULL;
    fz_var(pg);
    fz_var(text);
    fz_var(values);
    fz_var(lines);
    fz_var(capacity);
    fz_var(result);
    fz_try(ctx) {
        pg = pdf_load_page(ctx, doc, page);
        fz_stext_options options;
        memset(&options, 0, sizeof(options));
        text = fz_new_stext_page_from_page(ctx, &pg->super, &options);
        for (fz_stext_block *block = text->first_block; block; block = block->next) {
            if (block->type != FZ_STEXT_BLOCK_TEXT) continue;
            for (fz_stext_line *line = block->u.t.first_line; line; line = line->next) {
                if (line->first_char == NULL) continue;
                if (lines == capacity) {
                    int next = capacity == 0 ? 64 : capacity * 2;
                    float *grown = realloc(values, sizeof(float) * 5 * (size_t)next);
                    if (grown == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory reading text");
                    values = grown;
                    capacity = next;
                }
                float *row = values + lines * 5;
                row[0] = line->bbox.x0;
                row[1] = line->bbox.y0;
                row[2] = line->bbox.x1;
                row[3] = line->bbox.y1;
                row[4] = line->first_char->size;
                lines++;
            }
        }
        jsize n = (jsize)(lines * 5);
        result = (*env)->NewFloatArray(env, n);
        if (result != NULL && n > 0) (*env)->SetFloatArrayRegion(env, result, 0, n, values);
    }
    fz_always(ctx) {
        free(values);
        fz_drop_stext_page(ctx, text);
        if (pg != NULL) pdf_drop_page(ctx, pg);
    }
    fz_catch(ctx) {
        remember(s);
        result = NULL;
    }
    return result;
}

// ---------------------------------------------------------------- whole-file rewrite of an edited copy (phase 5.5)

// Whether an incremental save can write the document: a repaired file or a redacted one must be written whole.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_canSaveIncrementally(
    JNIEnv *env, jclass clazz, jlong handle, jint document) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) return JNI_FALSE;
    return pdf_can_be_saved_incrementally(s->ctx, doc) ? JNI_TRUE : JNI_FALSE;
}

// Writes a document opened from a file to [destination] in full, with garbage collection and compression, keeping its encryption and
// its permissions as they are. The writer does not hold the owner password, so an encrypted copy is written with its encryption kept.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_writeDocument(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jstring destination, jboolean objectStreams) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    const char *path = (*env)->GetStringUTFChars(env, destination, NULL);
    if (path == NULL) {
        set_error(s, "out of memory");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        pdf_write_options opts = pdf_default_write_options;
        opts.do_incremental = 0;
        opts.do_encrypt = 0; // PDF_ENCRYPT_KEEP
        opts.do_garbage = 3;
        opts.do_compress = 1;
        opts.do_compress_images = 1;
        opts.do_compress_fonts = 1;
        opts.do_use_objstms = objectStreams ? 1 : 0;
        opts.dont_regenerate_id = 1;
        pdf_save_document(s->ctx, doc, path, &opts);
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseStringUTFChars(env, destination, path);
    return result;
}

// ---------------------------------------------------------------- workbench composition (phase 5.1, FR-PDF-013 to 017)

#define OS_MAX_FORM_DEPTH 4

// The rotation a page's /Rotate gives, as 0, 90, 180 or 270 clockwise.
static int page_quarter_turns(fz_context *ctx, pdf_obj *page) {
    int rotation = pdf_dict_get_inheritable_int(ctx, page, PDF_NAME(Rotate)) % 360;
    if (rotation < 0) rotation += 360;
    return rotation / 90 * 90;
}

// The stored box of a page, in its own user space: the crop box when it has one, else the media box.
static fz_rect page_stored_box(fz_context *ctx, pdf_obj *page) {
    fz_rect box = pdf_dict_get_inheritable_rect(ctx, page, PDF_NAME(CropBox));
    if (fz_is_empty_rect(box)) box = pdf_dict_get_inheritable_rect(ctx, page, PDF_NAME(MediaBox));
    return box;
}

// The matrix that takes the stored box to the box a viewer shows: the page's origin moved to zero, then turned as /Rotate turns it.
// It is the transform core/domain writes as PageGeometry.displayTransform, so both sides agree on where a page lands.
static fz_matrix page_display_matrix(fz_rect box, int rotation) {
    float w = box.x1 - box.x0;
    float h = box.y1 - box.y0;
    fz_matrix origin = fz_translate(-box.x0, -box.y0);
    fz_matrix turn;
    switch (rotation) {
        case 90: turn = fz_make_matrix(0, -1, 1, 0, 0, w); break;
        case 180: turn = fz_make_matrix(-1, 0, 0, -1, w, h); break;
        case 270: turn = fz_make_matrix(0, 1, -1, 0, h, 0); break;
        default: turn = fz_identity; break;
    }
    return fz_concat(origin, turn);
}

// Keeps an owned reference in the session's handle table and returns its handle, or -1 when the table cannot grow.
static int keep_handle(EditSession *s, pdf_obj *obj) {
    if (s->handle_count == s->handle_capacity) {
        int capacity = s->handle_capacity == 0 ? 64 : s->handle_capacity * 2;
        pdf_obj **handles = (pdf_obj **)realloc(s->handles, sizeof(pdf_obj *) * (size_t)capacity);
        if (handles == NULL) return -1;
        s->handles = handles;
        s->handle_capacity = capacity;
    }
    s->handles[s->handle_count] = obj;
    return s->handle_count++;
}

// The page's content streams, joined into one stream the way a page draws them.
static fz_buffer *page_contents_of(fz_context *ctx, pdf_obj *page) {
    fz_buffer *joined = fz_new_buffer(ctx, 4096);
    fz_var(joined);
    fz_try(ctx) {
        pdf_obj *contents = pdf_dict_get(ctx, page, PDF_NAME(Contents));
        if (contents != NULL && pdf_is_array(ctx, contents)) {
            int count = pdf_array_len(ctx, contents);
            for (int i = 0; i < count; i++) {
                fz_buffer *part = pdf_load_stream(ctx, pdf_array_get(ctx, contents, i));
                fz_append_buffer(ctx, joined, part);
                fz_append_byte(ctx, joined, '\n');
                fz_drop_buffer(ctx, part);
            }
        } else if (contents != NULL) {
            fz_buffer *part = pdf_load_stream(ctx, contents);
            fz_append_buffer(ctx, joined, part);
            fz_drop_buffer(ctx, part);
        }
    }
    fz_catch(ctx) {
        fz_drop_buffer(ctx, joined);
        fz_rethrow(ctx);
    }
    return joined;
}

// Registers page [page] of source [document] as a form XObject of the output. Its content and resources are copied once; its BBox is
// its stored box and its /Matrix turns it to the displayed frame, so a placement only has to fit that frame. Returns the handle that
// drawPage uses, or OS_FAILED.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_registerPage(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint document, jint page) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *dst = document_at(s, output);
    pdf_document *src = document_at(s, document);
    if (dst == NULL || src == NULL || output != s->output || output == document) {
        set_error(s, "a page must come from a source document");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    pdf_obj *form = NULL;
    pdf_obj *resources = NULL;
    fz_buffer *contents = NULL;
    int result = OS_FAILED;
    fz_var(form);
    fz_var(resources);
    fz_var(contents);
    fz_try(ctx) {
        if (page < 0 || page >= pdf_count_pages(ctx, src)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", page + 1);
        pdf_obj *pageobj = pdf_lookup_page_obj(ctx, src, page);
        fz_rect box = page_stored_box(ctx, pageobj);
        fz_matrix matrix = page_display_matrix(box, page_quarter_turns(ctx, pageobj));
        if (s->maps[document] == NULL) s->maps[document] = pdf_new_graft_map(ctx, dst);
        pdf_obj *inherited = pdf_dict_get_inheritable(ctx, pageobj, PDF_NAME(Resources));
        resources = inherited != NULL ? pdf_graft_mapped_object(ctx, s->maps[document], inherited) : pdf_new_dict(ctx, dst, 1);
        contents = page_contents_of(ctx, pageobj);
        form = pdf_new_xobject(ctx, dst, box, matrix, resources, contents);
        int slot = keep_handle(s, form);
        if (slot < 0) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory keeping a page");
        form = NULL;
        result = slot;
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, form);
        pdf_drop_obj(ctx, resources);
        fz_drop_buffer(ctx, contents);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// Registers a JPEG (`components` 1 or 3) as an image XObject of the output, embedded untouched as DCTDecode. Returns its handle.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_registerJpeg(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jbyteArray jpeg, jint widthPx, jint heightPx, jint components) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *dst = document_at(s, output);
    if (dst == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    if ((components != 1 && components != 3) || widthPx <= 0 || heightPx <= 0) {
        set_error(s, "an image needs a size and one or three components");
        return OS_FAILED;
    }
    jsize length = (*env)->GetArrayLength(env, jpeg);
    jbyte *data = (*env)->GetByteArrayElements(env, jpeg, NULL);
    if (data == NULL) {
        set_error(s, "out of memory reading an image");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    fz_buffer *buffer = NULL;
    pdf_obj *image = NULL;
    int result = OS_FAILED;
    fz_var(buffer);
    fz_var(image);
    fz_try(ctx) {
        buffer = fz_new_buffer(ctx, (size_t)length);
        fz_append_data(ctx, buffer, data, (size_t)length);
        image = pdf_add_new_dict(ctx, dst, 8);
        pdf_dict_puts_drop(ctx, image, "Type", pdf_new_name(ctx, "XObject"));
        pdf_dict_puts_drop(ctx, image, "Subtype", pdf_new_name(ctx, "Image"));
        pdf_dict_puts_drop(ctx, image, "Width", pdf_new_int(ctx, widthPx));
        pdf_dict_puts_drop(ctx, image, "Height", pdf_new_int(ctx, heightPx));
        pdf_dict_puts_drop(ctx, image, "ColorSpace", pdf_new_name(ctx, components == 1 ? "DeviceGray" : "DeviceRGB"));
        pdf_dict_puts_drop(ctx, image, "BitsPerComponent", pdf_new_int(ctx, 8));
        pdf_dict_puts_drop(ctx, image, "Filter", pdf_new_name(ctx, "DCTDecode"));
        pdf_update_stream(ctx, dst, image, buffer, 1);
        int slot = keep_handle(s, image);
        if (slot < 0) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory keeping an image");
        image = NULL;
        result = slot;
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, buffer);
        pdf_drop_obj(ctx, image);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseByteArrayElements(env, jpeg, data, JNI_ABORT);
    return result;
}

// Draws one page of the output. [content] is its content stream; [pieceIds] names the XObjects it draws ("OsX<id>"), which [handles]
// refer to; [alphas] gives the opacities named "OsGS<k>". The page's resources and contents are replaced, so the page must be a blank
// one that appendBlank made.
// The three standard fonts a stamp can use: the resource name each has on a composed page, and its BaseFont (phase 5.1).
#define OS_STAMP_FONTS 3
static const struct {
    const char *name;
    const char *base;
} os_stamp_fonts[OS_STAMP_FONTS] = {
    {"OsF1", "Helvetica"},
    {"OsF2", "Times-Roman"},
    {"OsF3", "Courier"},
};

// A standard font dictionary: Type1 with its BaseFont and the WinAnsi encoding. Returns an owned reference.
static pdf_obj *base14_font(fz_context *ctx, pdf_document *dst, const char *base) {
    pdf_obj *font = pdf_new_dict(ctx, dst, 4);
    pdf_dict_puts_drop(ctx, font, "Type", pdf_new_name(ctx, "Font"));
    pdf_dict_puts_drop(ctx, font, "Subtype", pdf_new_name(ctx, "Type1"));
    pdf_dict_puts_drop(ctx, font, "BaseFont", pdf_new_name(ctx, base));
    pdf_dict_puts_drop(ctx, font, "Encoding", pdf_new_name(ctx, "WinAnsiEncoding"));
    return font;
}

// Carries the annotations of source page [srcPage] of [document] onto composed page [outputPage] of the output, through [placement]: the
// matrix the composer drew the page with, from its displayed frame. Each annotation is copied as an assembly copies one, so its link
// destinations are kept only where the output shows the target, and its rectangle is taken through the same matrix as the page. An
// annotation that cannot be carried is left out and the page is still written (phase 5.1, FR-PDF-015).
static void carry_placed(EditSession *s, int output, int outputPage, int document, int srcPage, fz_matrix placement) {
    fz_context *ctx = s->ctx;
    pdf_document *dst = s->documents[output];
    pdf_obj *srcPageObj = pdf_lookup_page_obj(ctx, s->documents[document], srcPage);
    pdf_obj *annots = resolve_or_null(ctx, pdf_dict_get(ctx, srcPageObj, PDF_NAME(Annots)));
    if (annots == NULL || !pdf_is_array(ctx, annots)) return;
    fz_matrix total = fz_concat(page_display_matrix(page_stored_box(ctx, srcPageObj), page_quarter_turns(ctx, srcPageObj)), placement);
    pdf_obj *pageObj = pdf_lookup_page_obj(ctx, dst, outputPage);
    int entries = pdf_array_len(ctx, annots);
    for (int k = 0; k < entries; k++) {
        pdf_obj *copy = NULL;
        fz_var(copy);
        fz_try(ctx) {
            copy = copy_annotation(s, outputPage, document, pdf_array_get(ctx, annots, k), 0);
            if (copy != NULL) {
                pdf_obj *dict = resolve_or_null(ctx, copy);
                if (dict != NULL && pdf_is_dict(ctx, dict)) {
                    fz_rect rect = pdf_dict_get_rect(ctx, dict, PDF_NAME(Rect));
                    pdf_dict_put_drop(ctx, dict, PDF_NAME(Rect), pdf_new_rect(ctx, dst, fz_transform_rect(rect, total)));
                }
                pdf_obj *list = pdf_dict_get(ctx, pageObj, PDF_NAME(Annots));
                if (list == NULL || !pdf_is_array(ctx, list)) {
                    pdf_obj *fresh = pdf_new_array(ctx, dst, 4);
                    pdf_dict_put(ctx, pageObj, PDF_NAME(Annots), fresh);
                    pdf_drop_obj(ctx, fresh);
                    list = pdf_dict_get(ctx, pageObj, PDF_NAME(Annots));
                }
                pdf_array_push(ctx, list, copy);
            }
        }
        fz_always(ctx) {
            pdf_drop_obj(ctx, copy);
        }
        fz_catch(ctx) {
            // Left out: this annotation cannot be carried, and the rest of the page is still written.
        }
    }
}

// Carries the annotations of source page [srcPage] of [document] onto output page [outputPage], through the matrix (a, b, c, d, e, f).
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_carryPlacedAnnotations(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint outputPage, jint document, jint srcPage,
    jfloat a, jfloat b, jfloat c, jfloat d, jfloat e, jfloat f) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    if (document_at(s, output) == NULL || document_at(s, document) == NULL || output != s->output || output == document) {
        set_error(s, "a placed page must come from a source document");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        carry_placed(s, output, outputPage, document, srcPage, fz_make_matrix(a, b, c, d, e, f));
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_drawPage(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint page, jbyteArray content, jintArray pieceIds,
    jintArray handles, jfloatArray alphas) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *dst = document_at(s, output);
    if (dst == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    jsize pieces = (*env)->GetArrayLength(env, pieceIds);
    if ((*env)->GetArrayLength(env, handles) != pieces) {
        set_error(s, "every piece needs a handle");
        return OS_FAILED;
    }
    jint *ids = (*env)->GetIntArrayElements(env, pieceIds, NULL);
    jint *slots = (*env)->GetIntArrayElements(env, handles, NULL);
    jsize alphaCount = (*env)->GetArrayLength(env, alphas);
    jfloat *opacity = (*env)->GetFloatArrayElements(env, alphas, NULL);
    jsize length = (*env)->GetArrayLength(env, content);
    jbyte *bytes = (*env)->GetByteArrayElements(env, content, NULL);
    fz_context *ctx = s->ctx;
    int result = 0;
    if (ids == NULL || slots == NULL || opacity == NULL || bytes == NULL) {
        set_error(s, "out of memory drawing a page");
        result = OS_FAILED;
    } else {
        pdf_obj *resources = NULL;
        pdf_obj *xobjects = NULL;
        pdf_obj *fonts = NULL;
        pdf_obj *font = NULL;
        pdf_obj *states = NULL;
        pdf_obj *stream = NULL;
        fz_buffer *buffer = NULL;
        fz_var(resources);
        fz_var(xobjects);
        fz_var(fonts);
        fz_var(font);
        fz_var(states);
        fz_var(stream);
        fz_var(buffer);
        fz_try(ctx) {
            if (page < 0 || page >= pdf_count_pages(ctx, dst)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", page + 1);
            pdf_obj *pageobj = pdf_lookup_page_obj(ctx, dst, page);

            resources = pdf_new_dict(ctx, dst, 4);
            xobjects = pdf_new_dict(ctx, dst, (int)pieces + 1);
            for (jsize i = 0; i < pieces; i++) {
                if (slots[i] < 0 || slots[i] >= s->handle_count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no piece %d", (int)slots[i]);
                char name[32];
                snprintf(name, sizeof(name), "OsX%d", (int)ids[i]);
                pdf_dict_puts(ctx, xobjects, name, s->handles[slots[i]]);
            }
            pdf_dict_puts(ctx, resources, "XObject", xobjects);

            // The three standard fonts a stamp can use, each with the WinAnsi encoding. They are named OsF1 (Helvetica), OsF2
            // (Times-Roman) and OsF3 (Courier), so they cannot clash with the page's own fonts (phase 5.1: font choice).
            fonts = pdf_new_dict(ctx, dst, 3);
            for (int f = 0; f < OS_STAMP_FONTS; f++) {
                font = base14_font(ctx, dst, os_stamp_fonts[f].base);
                pdf_dict_puts(ctx, fonts, os_stamp_fonts[f].name, font);
                pdf_drop_obj(ctx, font);
                font = NULL;
            }
            pdf_dict_puts(ctx, resources, "Font", fonts);

            if (alphaCount > 0) {
                states = pdf_new_dict(ctx, dst, alphaCount);
                for (jsize k = 0; k < alphaCount; k++) {
                    pdf_obj *state = pdf_new_dict(ctx, dst, 3);
                    pdf_dict_puts_drop(ctx, state, "Type", pdf_new_name(ctx, "ExtGState"));
                    pdf_dict_puts_drop(ctx, state, "ca", pdf_new_real(ctx, opacity[k]));
                    pdf_dict_puts_drop(ctx, state, "CA", pdf_new_real(ctx, opacity[k]));
                    char name[32];
                    snprintf(name, sizeof(name), "OsGS%d", (int)k);
                    pdf_dict_puts_drop(ctx, states, name, state);
                }
                pdf_dict_puts(ctx, resources, "ExtGState", states);
            }

            buffer = fz_new_buffer(ctx, (size_t)length);
            fz_append_data(ctx, buffer, bytes, (size_t)length);
            stream = pdf_add_new_dict(ctx, dst, 2);
            pdf_update_stream(ctx, dst, stream, buffer, 0);

            pdf_dict_puts(ctx, pageobj, "Resources", resources);
            pdf_dict_puts(ctx, pageobj, "Contents", stream);
        }
        fz_always(ctx) {
            pdf_drop_obj(ctx, resources);
            pdf_drop_obj(ctx, xobjects);
            pdf_drop_obj(ctx, fonts);
            pdf_drop_obj(ctx, font);
            pdf_drop_obj(ctx, states);
            pdf_drop_obj(ctx, stream);
            fz_drop_buffer(ctx, buffer);
        }
        fz_catch(ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    if (bytes != NULL) (*env)->ReleaseByteArrayElements(env, content, bytes, JNI_ABORT);
    if (opacity != NULL) (*env)->ReleaseFloatArrayElements(env, alphas, opacity, JNI_ABORT);
    if (slots != NULL) (*env)->ReleaseIntArrayElements(env, handles, slots, JNI_ABORT);
    if (ids != NULL) (*env)->ReleaseIntArrayElements(env, pieceIds, ids, JNI_ABORT);
    return result;
}

// Sets the visible area of output page [index] to (x0, y0)-(x1, y1), given in the displayed frame (the page as a viewer shows it, after
// /Rotate). The CropBox is written in the page's stored space, so the page keeps the rest of its content.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_setDisplayCrop(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint index, jfloat x0, jfloat y0, jfloat x1, jfloat y1) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *dst = document_at(s, output);
    if (dst == NULL || output != s->output) {
        set_error(s, "no such output");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    int result = 0;
    fz_try(ctx) {
        if (index < 0 || index >= pdf_count_pages(ctx, dst)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", index + 1);
        pdf_obj *pageobj = pdf_lookup_page_obj(ctx, dst, index);
        fz_rect box = page_stored_box(ctx, pageobj);
        fz_matrix to_display = page_display_matrix(box, page_quarter_turns(ctx, pageobj));
        fz_matrix to_stored = fz_invert_matrix(to_display);
        fz_rect stored = fz_transform_rect(fz_make_rect(x0, y0, x1, y1), to_stored);
        if (fz_is_empty_rect(stored)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a crop needs an area");
        pdf_dict_puts_drop(ctx, pageobj, "CropBox", pdf_new_rect(ctx, dst, stored));
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// ---------------------------------------------------------------- image extraction (phase 5.1, FR-PDF-017)

// Adds the image XObjects of a resources dictionary to the session's list, recursing into form XObjects up to a small depth.
static void collect_images(EditSession *s, pdf_obj *resources, int depth) {
    fz_context *ctx = s->ctx;
    if (resources == NULL || depth > OS_MAX_FORM_DEPTH) return;
    pdf_obj *xobjects_entry = pdf_dict_gets(ctx, resources, "XObject");
    if (xobjects_entry == NULL) return;
    pdf_obj *xobjects = pdf_resolve_indirect(ctx, xobjects_entry);
    if (xobjects == NULL || !pdf_is_dict(ctx, xobjects)) return;
    int count = pdf_dict_len(ctx, xobjects);
    for (int i = 0; i < count; i++) {
        pdf_obj *ref = pdf_dict_get_val(ctx, xobjects, i);
        pdf_obj *target = pdf_resolve_indirect(ctx, ref);
        if (target == NULL || !pdf_is_dict(ctx, target)) continue;
        const char *subtype = pdf_to_name(ctx, pdf_dict_gets(ctx, target, "Subtype"));
        if (strcmp(subtype, "Image") == 0) {
            if (s->image_count == s->image_capacity) {
                int capacity = s->image_capacity == 0 ? 16 : s->image_capacity * 2;
                pdf_obj **images = (pdf_obj **)realloc(s->images, sizeof(pdf_obj *) * (size_t)capacity);
                if (images == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing the images");
                s->images = images;
                char **names = (char **)realloc(s->image_names, sizeof(char *) * (size_t)capacity);
                if (names == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing the images");
                s->image_names = names;
                s->image_capacity = capacity;
            }
            // The name is the page's own resource name, which is what a `Do` operator uses; an image in a form has none to remove by.
            s->images[s->image_count] = pdf_keep_obj(ctx, ref);
            s->image_names[s->image_count] = copy_string(depth == 0 ? pdf_to_name(ctx, pdf_dict_get_key(ctx, xobjects, i)) : "");
            s->image_count++;
        } else if (strcmp(subtype, "Form") == 0) {
            collect_images(s, pdf_dict_gets(ctx, target, "Resources"), depth + 1);
        }
    }
}

// Lists the image XObjects a page uses, including those inside its forms, and returns how many. The list replaces the previous one.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_listImages(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page) {
    (void)env;
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    for (int i = 0; i < s->image_count; i++) {
        pdf_drop_obj(ctx, s->images[i]);
        free(s->image_names[i]);
    }
    s->image_count = 0;
    int result = 0;
    fz_try(ctx) {
        if (page < 0 || page >= pdf_count_pages(ctx, doc)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", page + 1);
        pdf_obj *pageobj = pdf_lookup_page_obj(ctx, doc, page);
        collect_images(s, pdf_dict_get_inheritable(ctx, pageobj, PDF_NAME(Resources)), 0);
        result = s->image_count;
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

// The raw bytes of image [index] of the list, exactly as the file stores them: a DCTDecode image is a JPEG file. Null when unreadable.
JNIEXPORT jbyteArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imageBytes(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    if (index < 0 || index >= s->image_count) {
        set_error(s, "no such image");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    fz_buffer *raw = NULL;
    jbyteArray out = NULL;
    fz_var(raw);
    fz_try(ctx) {
        raw = pdf_load_raw_stream(ctx, s->images[index]);
        unsigned char *data = NULL;
        size_t size = fz_buffer_storage(ctx, raw, &data);
        out = (*env)->NewByteArray(env, (jsize)size);
        if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, (jsize)size, (const jbyte *)data);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, raw);
    }
    fz_catch(ctx) {
        remember(s);
        out = NULL;
    }
    return out;
}

// The stream's filter names joined with commas (for example "DCTDecode"), or an empty string when it has none.
JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imageFilter(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    if (index < 0 || index >= s->image_count) return (*env)->NewStringUTF(env, "");
    fz_context *ctx = s->ctx;
    pdf_obj *dict = pdf_resolve_indirect(ctx, s->images[index]);
    pdf_obj *filter = pdf_dict_gets(ctx, dict, "Filter");
    char joined[256] = "";
    if (filter != NULL && pdf_is_array(ctx, filter)) {
        int count = pdf_array_len(ctx, filter);
        for (int i = 0; i < count; i++) {
            const char *name = pdf_to_name(ctx, pdf_array_get(ctx, filter, i));
            if (i > 0) strncat(joined, ",", sizeof(joined) - strlen(joined) - 1);
            strncat(joined, name, sizeof(joined) - strlen(joined) - 1);
        }
    } else if (filter != NULL) {
        strncpy(joined, pdf_to_name(ctx, filter), sizeof(joined) - 1);
    }
    return (*env)->NewStringUTF(env, joined);
}

// The width, height and bits per component of image [index]: `[width, height, bits]`, zeros where the image has no such entry.
JNIEXPORT jintArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imageGeometry(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    jint values[3] = {0, 0, 0};
    if (index >= 0 && index < s->image_count) {
        fz_context *ctx = s->ctx;
        pdf_obj *dict = pdf_resolve_indirect(ctx, s->images[index]);
        pdf_obj *width = pdf_dict_gets(ctx, dict, "Width");
        pdf_obj *height = pdf_dict_gets(ctx, dict, "Height");
        pdf_obj *bits = pdf_dict_gets(ctx, dict, "BitsPerComponent");
        values[0] = width != NULL ? pdf_to_int(ctx, width) : 0;
        values[1] = height != NULL ? pdf_to_int(ctx, height) : 0;
        values[2] = bits != NULL ? pdf_to_int(ctx, bits) : 0;
    }
    jintArray out = (*env)->NewIntArray(env, 3);
    if (out != NULL) (*env)->SetIntArrayRegion(env, out, 0, 3, values);
    return out;
}

// ================================================================ the signature editor (M3 3.4, FR-SIG-004)
//
// NativePdfEditor is a separate surface from NativePdfEdit above: it places pictures and text on the pages of one existing file, in
// place, with an incremental save. Its JNI names are NativePdfEditor_*, so the two sets never collide, and its helpers are named
// editor_* and display_matrix, which the page-tools code does not use.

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

// ---------------------------------------------------------------- image removal and full save (phase 5.1, FR-PDF-017)

// The resource names a removal drops, as listImages gave them.
typedef struct {
    int count;
    const char **names;
} OsRemovalSet;

// The sanitize filter asks, for each image a page draws, whether to keep it. An image whose name is listed is released and not returned,
// so no `Do` draws it; every other image is handed back unchanged.
static fz_image *os_drop_listed_image(fz_context *ctx, void *opaque, fz_matrix ctm, const char *name, fz_image *image, fz_rect scissor) {
    (void)ctm;
    (void)scissor;
    OsRemovalSet *set = (OsRemovalSet *)opaque;
    for (int i = 0; i < set->count; i++) {
        if (strcmp(set->names[i], name) == 0) {
            fz_drop_image(ctx, image);
            return NULL;
        }
    }
    return image;
}

// Removes the images named in [names] from the content of page [index] of [document], and from the page's resources. The change is made in
// memory; saveDocument writes it. An image inside a form is not removed, because the names listed are the page's own.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_removeImages(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint index, jobjectArray names) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    jsize count = (*env)->GetArrayLength(env, names);
    if (count == 0) return 0;
    fz_context *ctx = s->ctx;
    const char **texts = (const char **)calloc((size_t)count, sizeof(const char *));
    jstring *refs = (jstring *)calloc((size_t)count, sizeof(jstring));
    int result = 0;
    if (texts == NULL || refs == NULL) {
        set_error(s, "out of memory removing images");
        result = OS_FAILED;
    } else {
        for (jsize i = 0; i < count; i++) {
            refs[i] = (jstring)(*env)->GetObjectArrayElement(env, names, i);
            texts[i] = refs[i] != NULL ? (*env)->GetStringUTFChars(env, refs[i], NULL) : NULL;
            if (texts[i] == NULL) {
                set_error(s, "out of memory removing images");
                result = OS_FAILED;
                break;
            }
        }
    }
    if (result == 0) {
        OsRemovalSet set = {(int)count, texts};
        pdf_filter_factory factories[2];
        memset(factories, 0, sizeof(factories));
        pdf_sanitize_filter_options sopts;
        memset(&sopts, 0, sizeof(sopts));
        sopts.opaque = &set;
        sopts.image_filter = os_drop_listed_image;
        factories[0].filter = pdf_new_sanitize_filter;
        factories[0].options = &sopts;
        // The factory list ends with an entry whose filter is NULL, which is how MuPDF reads its length.
        pdf_filter_options fopts;
        memset(&fopts, 0, sizeof(fopts));
        fopts.filters = factories;
        fz_try(ctx) {
            if (index < 0 || index >= pdf_count_pages(ctx, doc)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no page %d", index + 1);
            pdf_page *page = pdf_load_page(ctx, doc, index);
            fz_try(ctx) {
                pdf_filter_page_contents(ctx, doc, page, &fopts);
            }
            fz_always(ctx) {
                fz_drop_page(ctx, &page->super);
            }
            fz_catch(ctx) {
                fz_rethrow(ctx);
            }
            // The page's resources no longer name the removed images. The page gets its own copy of its resources and of their XObject
            // dictionary, so another page that shares them keeps its images.
            pdf_obj *pageobj = pdf_lookup_page_obj(ctx, doc, index);
            pdf_obj *inherited = pdf_dict_get_inheritable(ctx, pageobj, PDF_NAME(Resources));
            if (inherited != NULL) {
                pdf_obj *res = pdf_copy_dict(ctx, inherited);
                pdf_obj *entry = resolve_or_null(ctx, pdf_dict_gets(ctx, res, "XObject"));
                if (entry != NULL && pdf_is_dict(ctx, entry)) {
                    pdf_obj *xobjects = pdf_copy_dict(ctx, entry);
                    for (jsize i = 0; i < count; i++) {
                        pdf_obj *key = pdf_new_name(ctx, texts[i]);
                        pdf_dict_del(ctx, xobjects, key);
                        pdf_drop_obj(ctx, key);
                    }
                    pdf_dict_puts_drop(ctx, res, "XObject", xobjects);
                }
                pdf_dict_put_drop(ctx, pageobj, PDF_NAME(Resources), res);
            }
        }
        fz_catch(ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    for (jsize i = 0; texts != NULL && refs != NULL && i < count; i++) {
        if (texts[i] != NULL) (*env)->ReleaseStringUTFChars(env, refs[i], texts[i]);
    }
    free((void *)texts);
    free(refs);
    return result;
}

// Writes document [document] of the session, as it now stands, to [destination]: a full rewrite with its garbage collected, not an
// incremental save. Only for a document the session opened without a password, so no encryption is lost.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_saveDocument(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jstring destination) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    const char *path = (*env)->GetStringUTFChars(env, destination, NULL);
    if (path == NULL) {
        set_error(s, "out of memory saving");
        return OS_FAILED;
    }
    int result = 0;
    fz_try(s->ctx) {
        pdf_write_options opts = pdf_default_write_options;
        opts.do_incremental = 0;
        opts.do_encrypt = 0; // PDF_ENCRYPT_KEEP: the source was not encrypted, so none is written
        opts.do_garbage = 3;
        opts.do_compress = 1;
        opts.do_compress_images = 1;
        opts.do_compress_fonts = 1;
        pdf_save_document(s->ctx, doc, path, &opts);
    }
    fz_catch(s->ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseStringUTFChars(env, destination, path);
    return result;
}

// The resource name image [index] of the last list has on its page; empty for an image inside a form.
JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imageName(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    const char *name = (index >= 0 && index < s->image_count && s->image_names[index] != NULL) ? s->image_names[index] : "";
    return (*env)->NewStringUTF(env, name);
}
