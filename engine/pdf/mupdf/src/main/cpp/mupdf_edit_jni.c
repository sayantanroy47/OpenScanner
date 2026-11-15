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

#include "incremental_save.h"
#include "jni_text.h"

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
    // The document the listed images belong to (borrowed: the session owns its documents), which decoding an image needs.
    pdf_document *image_document;
    char error[256];
} EditSession;

static EditSession *session_of(jlong handle) {
    return (EditSession *)(intptr_t)handle;
}

static void set_error(EditSession *s, const char *message) {
    strncpy(s->error, message, sizeof(s->error) - 1);
    s->error[sizeof(s->error) - 1] = '\0';
}

// Keeps the caught error's message and marks the error handled. fz_try does not clear a caught error, so without this the next
// throw on the context logs "UNHANDLED EXCEPTION" with the old message.
static void remember(EditSession *s) {
    const char *message = fz_convert_error(s->ctx, NULL);
    set_error(s, message ? message : "unknown error");
}

static pdf_document *document_at(EditSession *s, jint index) {
    return (index >= 0 && index < s->count) ? s->documents[index] : NULL;
}

// Whether [page] is a page of [doc]. Counting the pages can throw on a damaged page tree, and a throw outside fz_try ends the
// process, so the count is taken inside one here.
static int has_page(EditSession *s, pdf_document *doc, jint page) {
    int count = -1;
    fz_var(count);
    fz_try(s->ctx) {
        count = pdf_count_pages(s->ctx, doc);
    }
    fz_catch(s->ctx) {
        fz_report_error(s->ctx);
        count = -1;
    }
    return page >= 0 && page < count;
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
            // The page is looked up first, and the array is made in place on its item, which owns it from the start: made apart
            // and handed over last, it was never released when a page the document does not have threw (M2-008).
            pdf_obj *target = page_reference(ctx, doc, pages[i]);
            pdf_obj *dest = pdf_dict_put_array(ctx, items[i], PDF_NAME(Dest), 5);
            pdf_array_push(ctx, dest, target);
            pdf_array_push_name(ctx, dest, "XYZ");
            pdf_array_push(ctx, dest, PDF_NULL);
            pdf_array_push(ctx, dest, PDF_NULL);
            pdf_array_push(ctx, dest, PDF_NULL);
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
    return os_jstring_of(env, s == NULL ? "no edit session" : s->error);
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
    // Standard UTF-8 for both: the file name as the file system has it, and the password as save() writes one.
    char *file = os_utf8_of(env, path);
    // Each conversion waits for the one before it: a failed one may leave an OutOfMemoryError pending, and no JNI call follows that (A4b-007).
    char *secret = file != NULL ? os_utf8_of(env, password) : NULL;
    if (file == NULL || secret == NULL) {
        free(file);
        free(secret);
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
        s->documents[s->count] = doc;
        s->paths[s->count] = file;  // the session owns the name now
        file = NULL;
        result = s->count;
        s->count++;
    } else if (doc != NULL) {
        pdf_drop_document(ctx, doc);
    }
    free(file);
    free(secret);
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

// A page's crop-box width and height in points, and its effective rotation in degrees: float[3]. The width and height are of the
// page as it is shown, with its /Rotate (and /UserUnit) applied: a portrait page turned a quarter is reported wider than it is high.
// The page stamps and the device tests read it so; core/domain's WorkbenchPlanner.sourceFrameOf turns it once more (R05 cross item).
// An empty array when the page cannot be read.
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
            // Snapped to the quarter MuPDF draws and measures the page at (PdfPageInfo promises 0, 90, 180 or 270): a /Rotate of 89
            // was reported as 89 beside a width and height measured at 90.
            box[2] = (float)((rotation + 45) / 90 * 90 % 360);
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
    if (ok && result != NULL) (*env)->SetFloatArrayRegion(env, result, 0, 3, box);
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
    fz_var(b);
    fz_var(result);
    fz_var(ok);
    fz_try(s->ctx) {
        collect_bookmarks(s->ctx, doc, &b);
        jclass string_class = (*env)->FindClass(env, "java/lang/String");
        result = string_class != NULL ? (*env)->NewObjectArray(env, b.count, string_class, NULL) : NULL;
        // A failed allocation leaves a Java exception pending, and no other JNI call may follow it.
        if (result == NULL) fz_throw(s->ctx, FZ_ERROR_SYSTEM, "out of memory reading the bookmarks");
        for (int i = 0; i < b.count; i++) {
            jstring title = os_jstring_of(env, b.titles[i]);
            if (title == NULL) fz_throw(s->ctx, FZ_ERROR_SYSTEM, "out of memory reading the bookmarks");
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
    fz_var(b);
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
        if (result != NULL) (*env)->SetIntArrayRegion(env, result, 0, b.count * 2, pairs);
        free(pairs);
        if (result == NULL) fz_throw(s->ctx, FZ_ERROR_SYSTEM, "out of memory reading the bookmarks");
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
    // Each title is copied out as UTF-8 and its local reference dropped at once: a book can have more bookmarks than the JNI
    // local reference table holds (512).
    char **texts = (char **)calloc((size_t)n, sizeof(char *));
    int *pages = (int *)malloc(sizeof(int) * (size_t)n);
    int *depths = (int *)malloc(sizeof(int) * (size_t)n);
    jint *values = (*env)->GetIntArrayElements(env, layout, NULL);
    int result = 0;
    if (texts == NULL || pages == NULL || depths == NULL || values == NULL) {
        set_error(s, "out of memory writing the bookmarks");
        result = OS_FAILED;
    } else {
        for (jsize i = 0; i < n; i++) {
            pages[i] = (int)values[2 * i];
            depths[i] = (int)values[2 * i + 1];
            jstring title = (jstring)(*env)->GetObjectArrayElement(env, titles, i);
            texts[i] = title != NULL ? os_utf8_of(env, title) : NULL;
            if (title != NULL) (*env)->DeleteLocalRef(env, title);
            if (texts[i] == NULL) {
                set_error(s, "out of memory writing the bookmarks");
                result = OS_FAILED;
                break;
            }
        }
    }
    if (values != NULL) (*env)->ReleaseIntArrayElements(env, layout, values, JNI_ABORT);
    if (result == 0) {
        fz_try(s->ctx) {
            write_bookmarks(s->ctx, doc, (int)n, (const char **)texts, pages, depths);
        }
        fz_catch(s->ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    for (jsize i = 0; texts != NULL && i < n; i++) free(texts[i]);
    free(texts);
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

// The document information dictionary of a document this session created, made when it has none. The trailer's /Info must be an
// indirect reference (ISO 32000-1, 7.5.5), so a new one is added as an object. pdf_create_document also leaves an /Info with a
// "MuPDF" producer inside the catalog, where no reader looks; it is removed so the file says only what save() writes.
static pdf_obj *output_info(fz_context *ctx, pdf_document *doc) {
    pdf_obj *trailer = pdf_trailer(ctx, doc);
    pdf_dict_del(ctx, pdf_dict_get(ctx, trailer, PDF_NAME(Root)), PDF_NAME(Info));
    pdf_obj *info = pdf_dict_get(ctx, trailer, PDF_NAME(Info));
    if (info != NULL && pdf_is_dict(ctx, info)) return pdf_resolve_indirect(ctx, info);
    info = pdf_add_new_dict(ctx, doc, 8);
    pdf_dict_put_drop(ctx, trailer, PDF_NAME(Info), info);
    return pdf_resolve_indirect(ctx, pdf_dict_get(ctx, trailer, PDF_NAME(Info)));
}

// Converts every page of the document at [source] to a PDF written to [destination], titled [title]. [format] is the magic MuPDF
// picks the document handler by (".xps" or ".oxps"). The pages keep their size and their drawing; the outline, when it can be
// read, becomes the PDF's bookmarks, and an outline that cannot be read is left out rather than failing the conversion.
// Returns the number of pages written, or OS_FAILED with the reason in lastError(). A document with no pages fails.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_convertToPdf(
    JNIEnv *env, jclass clazz, jlong handle, jstring source, jstring format, jstring destination, jstring title) {
    (void)clazz;
    EditSession *s = session_of(handle);
    // Standard UTF-8, so a title with an emoji is written whole. Each conversion waits for the one before it (A4b-007).
    char *path = os_utf8_of(env, source);
    char *magic = path != NULL ? os_utf8_of(env, format) : NULL;
    char *out = magic != NULL ? os_utf8_of(env, destination) : NULL;
    char *name = out != NULL ? os_utf8_of(env, title) : NULL;
    if (path == NULL || magic == NULL || out == NULL || name == NULL) {
        set_error(s, "out of memory");
        free(path);
        free(magic);
        free(out);
        free(name);
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    fz_stream *stream = NULL;
    fz_document *document = NULL;
    pdf_document *dst = NULL;
    Bookmarks marks;
    memset(&marks, 0, sizeof(marks));
    int pages = 0;
    fz_var(marks);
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
            // Marked handled, or the next throw on the context logs this one as unhandled.
            fz_report_error(ctx);
            bookmarks_free(&marks);
        }
        keep_resolved_bookmarks(&marks);
        if (marks.count > 0) {
            write_bookmarks(ctx, dst, marks.count, (const char **)marks.titles, marks.pages, marks.depths);
        }
        pdf_obj *info = output_info(ctx, dst);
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
    free(path);
    free(magic);
    free(out);
    free(name);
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
        // Loaded by its reference: MuPDF finds an image's stream by the object number, which only the reference carries. Handed
        // the resolved dictionary it looked for object 0 and threw, so no image was ever converted (DU1).
        loaded = pdf_load_image(ctx, doc, reference);
        pixmap = fz_get_pixmap_from_image(ctx, loaded, NULL, NULL, NULL, NULL);
        if (fz_pixmap_alpha(ctx, pixmap) != 0) fz_throw(ctx, FZ_ERROR_ARGUMENT, "an image with transparency is kept");
        // One component is not always grey: a spot-colour (Separation) image has one too, and is converted like any colour image.
        if (mode == OS_COLOR_GRAYSCALE && fz_pixmap_components(ctx, pixmap) == 1 &&
            fz_colorspace_is_gray(ctx, fz_pixmap_colorspace(ctx, pixmap))) {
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
            // fz_new_buffer_from_data owns the data from the call on, and frees it itself when it throws, so it is handed over
            // before the call: cleared after it, the always block below freed it a second time on that throw (M2-006).
            unsigned char *handed = deflated;
            deflated = NULL;
            encoded = fz_new_buffer_from_data(ctx, handed, packed);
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
        // The image stays as it was. Most of these are the deliberate skips above, so the error is cleared without a log line.
        fz_ignore_error(ctx);
    }
}

// How deep convert_resources follows forms inside forms. The page of a composed sheet is one form; a source page that draws its scan
// through a form of its own (as many scanner and office producers write) is a second.
#define OS_MAX_CONVERT_DEPTH 4

// Converts the images a resources dictionary names, and those of the forms it names, down to OS_MAX_CONVERT_DEPTH. Without the forms
// a grayscale or black-and-white write left in colour every scan a form draws: every page of a workbench sheet, and the pages of
// producers that wrap their picture in a form (R05-005).
// [budget] counts the forms still to be entered across the whole document, so a damaged file whose forms name many forms each cannot
// multiply the walk level by level.
static void convert_resources(fz_context *ctx, pdf_document *doc, pdf_obj *resources, int mode, int quality, int depth,
                              int *budget) {
    resources = resources != NULL ? pdf_resolve_indirect(ctx, resources) : NULL;
    if (resources == NULL || !pdf_is_dict(ctx, resources) || depth > OS_MAX_CONVERT_DEPTH) return;
    pdf_obj *xobjects = pdf_resolve_indirect(ctx, pdf_dict_get(ctx, resources, PDF_NAME(XObject)));
    if (xobjects == NULL || !pdf_is_dict(ctx, xobjects)) return;
    int entries = pdf_dict_len(ctx, xobjects);
    for (int entry = 0; entry < entries; entry++) {
        pdf_obj *value = pdf_dict_get_val(ctx, xobjects, entry);
        pdf_obj *target = pdf_resolve_indirect(ctx, value);
        if (target == NULL || !pdf_is_dict(ctx, target)) continue;
        if (pdf_name_eq(ctx, pdf_dict_get(ctx, target, PDF_NAME(Subtype)), PDF_NAME(Form))) {
            // A form that names itself among its resources is a loop in a damaged file; the depth bound ends it.
            if (*budget <= 0) continue;
            *budget -= 1;
            convert_resources(ctx, doc, pdf_dict_get(ctx, target, PDF_NAME(Resources)), mode, quality, depth + 1, budget);
        } else {
            convert_image(ctx, doc, value, mode, quality);
        }
    }
}

// Converts every image the output's pages draw, with those inside forms. A shared image is listed by each page that uses it; once
// converted it is no longer colour or 8-bit, so the second visit leaves it alone.
static void convert_images(fz_context *ctx, pdf_document *doc, int mode, int quality) {
    int count = pdf_count_pages(ctx, doc);
    int budget = 100000;
    for (int index = 0; index < count; index++) {
        pdf_obj *page = pdf_lookup_page_obj(ctx, doc, index);
        convert_resources(ctx, doc, pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources)), mode, quality, 0, &budget);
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
    char *path = os_utf8_of(env, destination);
    // Standard UTF-8 for the title and the passwords: AES-256 passwords are UTF-8 (ISO 32000-2, 7.6.4.3.3), and another reader
    // must be able to open the file with the same password typed in. Each step waits for the one before it, and the identifier is
    // read only when every conversion has worked, so no JNI call follows a failed one (A4b-007).
    char *name = path != NULL ? os_utf8_of(env, title) : NULL;
    char *user = name != NULL ? os_utf8_of(env, userPassword) : NULL;
    char *owner = user != NULL ? os_utf8_of(env, ownerPassword) : NULL;
    jbyte *id_bytes = NULL;
    jsize id_length = 0;
    if (owner != NULL) {
        id_length = (*env)->GetArrayLength(env, id);
        id_bytes = (*env)->GetByteArrayElements(env, id, NULL);
    }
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
            // The document information already on the output (copied from the source by copyInfo) is kept; only the title and the
            // producer are set on it, so an author or a date survives the rewrite (A4-010).
            pdf_obj *info = output_info(ctx, doc);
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
    free(path);
    free(name);
    free(user);
    free(owner);
    return result;
}

// Copies the document information (the Info dictionary: author, subject, keywords, creator and the creation date) of document
// [document] onto the output, so a rewrite keeps what the source says about itself (A4-010; on a merge the first source's, as
// Acrobat's Combine does, A4b-014). The modification date is [modDate], a PDF date string ("D:20261029143000Z") that Kotlin makes
// from its clock: the output was made now, and saying it was last changed when its source was would be false (A4d-021). An empty
// [modDate] keeps the source's. save then sets the title and the producer.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_copyInfo(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint document, jstring modDate) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *out = document_at(s, output);
    pdf_document *src = document_at(s, document);
    if (out == NULL || src == NULL || output != s->output) {
        set_error(s, "no such document");
        return OS_FAILED;
    }
    char *now = os_utf8_of(env, modDate);
    if (now == NULL) {
        set_error(s, "out of memory");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    int result = 0;
    fz_try(ctx) {
        pdf_obj *source_ref = pdf_dict_get(ctx, pdf_trailer(ctx, src), PDF_NAME(Info));
        pdf_obj *source_info = source_ref != NULL ? pdf_resolve_indirect(ctx, source_ref) : NULL;
        pdf_obj *info = output_info(ctx, out);
        if (source_info != NULL && pdf_is_dict(ctx, source_info)) {
            pdf_obj *keys[6];
            keys[0] = PDF_NAME(Author);
            keys[1] = PDF_NAME(Subject);
            keys[2] = PDF_NAME(Keywords);
            keys[3] = PDF_NAME(Creator);
            keys[4] = PDF_NAME(CreationDate);
            keys[5] = PDF_NAME(ModDate);
            // The source's modification date only when no date of the write was given.
            int copied = now[0] != '\0' ? 5 : 6;
            for (int i = 0; i < copied; i++) {
                const char *text = pdf_dict_get_text_string_opt(ctx, source_info, keys[i]);
                if (text != NULL && text[0] != '\0') pdf_dict_put_text_string(ctx, info, keys[i], text);
            }
        }
        if (now[0] != '\0') pdf_dict_put_text_string(ctx, info, PDF_NAME(ModDate), now);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    free(now);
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

// The explicit destination array [dest] stands for in [doc]: the array itself, or the one a named destination (a name or a string)
// leads to through the document's /Dests dictionary or /Names /Dests tree, whose value may also be a dictionary holding it as /D. NULL
// when there is none. The depth bound stops a name that leads back to itself (MuPDF's resolve_dest_rec does the same).
static pdf_obj *explicit_destination(fz_context *ctx, pdf_document *doc, pdf_obj *dest) {
    for (int depth = 0; dest != NULL && depth < 10; depth++) {
        dest = pdf_resolve_indirect(ctx, dest);
        if (dest == NULL) return NULL;
        if (pdf_is_array(ctx, dest)) return dest;
        if (pdf_is_name(ctx, dest) || pdf_is_string(ctx, dest)) {
            dest = pdf_lookup_dest(ctx, doc, dest);
        } else if (pdf_is_dict(ctx, dest)) {
            dest = pdf_dict_get(ctx, dest, PDF_NAME(D));
        } else {
            return NULL;
        }
    }
    return NULL;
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

    pdf_obj *new_dest = NULL;
    pdf_obj *saved_dest = NULL;
    pdf_obj *saved_action = NULL;
    pdf_obj *copy = NULL;
    fz_var(new_dest);
    fz_var(saved_dest);
    fz_var(saved_action);
    fz_var(copy);
    fz_try(ctx) {
        // A link's destination is rewritten to the output's copy of its page, when the output has that page. The destination is
        // either the annotation's /Dest or the /D of a GoTo action (the form most writers use); an explicit page array is followed.
        pdf_obj *action = resolve_or_null(ctx, pdf_dict_get(ctx, annot, PDF_NAME(A)));
        const char *action_type = action != NULL ? pdf_dict_get_name(ctx, action, PDF_NAME(S)) : NULL;
        int local_goto = action_type != NULL && strcmp(action_type, "GoTo") == 0;
        // A GoToR names a page of another file by number, which copies nothing of this one, so it is carried as it is. Only one whose
        // destination wrongly refers to a page object here is taken out, as a GoTo is (R05-004: every link to another file was lost).
        int goto_action = local_goto;
        if (action_type != NULL && strcmp(action_type, "GoToR") == 0) {
            pdf_obj *remote = resolve_or_null(ctx, pdf_dict_get(ctx, action, PDF_NAME(D)));
            goto_action = remote != NULL && pdf_is_array(ctx, remote) && pdf_is_indirect(ctx, pdf_array_get(ctx, remote, 0));
        }
        // A named destination (the form LaTeX and most word processors write) is looked up in the source's /Dests or /Names tree,
        // which the output does not have: unresolved, every such link was dropped from a merged or split file (R05-004).
        pdf_obj *dest = explicit_destination(ctx, s->documents[src_doc], pdf_dict_get(ctx, annot, PDF_NAME(Dest)));
        if (dest == NULL && local_goto) dest = explicit_destination(ctx, s->documents[src_doc], pdf_dict_get(ctx, action, PDF_NAME(D)));
        if (dest != NULL && pdf_is_array(ctx, dest) && pdf_array_len(ctx, dest) > 0) {
            int target = output_page_showing(s, src_doc, pdf_array_get(ctx, dest, 0));
            if (target >= 0) {
                int length = pdf_array_len(ctx, dest);
                new_dest = pdf_new_array(ctx, dst, length);
                pdf_array_push(ctx, new_dest, page_reference(ctx, dst, target));
                for (int i = 1; i < length; i++) pdf_array_push(ctx, new_dest, pdf_array_get(ctx, dest, i));
            }
        }
        // The destination and the action are put back on the source once the copy is made, so a second copy of the same page (a
        // duplicated page, or one placed twice) finds them too. The page, pop-up and reply links are always replaced or left out.
        saved_dest = pdf_keep_obj(ctx, pdf_dict_get(ctx, annot, PDF_NAME(Dest)));
        pdf_dict_del(ctx, annot, PDF_NAME(Dest));
        pdf_dict_del(ctx, annot, PDF_NAME(P));
        pdf_dict_del(ctx, annot, PDF_NAME(Popup));
        pdf_dict_del(ctx, annot, PDF_NAME(IRT));
        if (goto_action) {
            saved_action = pdf_keep_obj(ctx, pdf_dict_get(ctx, annot, PDF_NAME(A)));
            pdf_dict_del(ctx, annot, PDF_NAME(A));
        }
        if (widget) detach_field_kids(ctx, annot);

        if (duplicate) {
            copy = pdf_graft_object(ctx, dst, entry);
        } else {
            if (s->maps[src_doc] == NULL) s->maps[src_doc] = pdf_new_graft_map(ctx, dst);
            copy = pdf_graft_mapped_object(ctx, s->maps[src_doc], entry);
            // The graft map hands back the object it copied before when this annotation was already carried (a page the composer
            // places twice). That copy belongs to the other page, which its /P names, so this page gets a copy of its own.
            pdf_obj *earlier = resolve_or_null(ctx, copy);
            if (earlier != NULL && pdf_dict_get(ctx, earlier, PDF_NAME(P)) != NULL) {
                pdf_drop_obj(ctx, copy);
                copy = NULL;
                copy = pdf_graft_object(ctx, dst, entry);
            }
        }
        pdf_obj *copy_dict = resolve_or_null(ctx, copy);
        pdf_dict_put(ctx, copy_dict, PDF_NAME(P), page_reference(ctx, dst, output_page));
        if (new_dest != NULL) {
            pdf_obj *placed = new_dest;
            new_dest = NULL;
            pdf_dict_put_drop(ctx, copy_dict, PDF_NAME(Dest), placed);
        }
        if (widget) attach_widget(ctx, pdf_dict_get(ctx, pdf_trailer(ctx, dst), PDF_NAME(Root)), copy);
    }
    fz_always(ctx) {
        if (saved_dest != NULL) pdf_dict_put(ctx, annot, PDF_NAME(Dest), saved_dest);
        if (saved_action != NULL) pdf_dict_put(ctx, annot, PDF_NAME(A), saved_action);
        pdf_drop_obj(ctx, saved_dest);
        pdf_drop_obj(ctx, saved_action);
        pdf_drop_obj(ctx, new_dest);
    }
    fz_catch(ctx) {
        pdf_drop_obj(ctx, copy);
        fz_rethrow(ctx);
    }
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
        // The list is made on the page itself, so the page owns it and nothing leaks if a later step throws.
        pdf_obj *copies = pdf_dict_put_array(ctx, pdf_lookup_page_obj(ctx, dst, page), PDF_NAME(Annots), entries);
        for (int k = 0; k < entries; k++) {
            pdf_obj *entry = pdf_array_get(ctx, annots, k);
            pdf_obj *copy = NULL;
            fz_var(copy);
            fz_try(ctx) {
                copy = copy_annotation(s, page, src_doc, entry, duplicate);
            }
            fz_catch(ctx) {
                // An annotation that cannot be carried is left out; the rest of the page is still written.
                fz_report_error(ctx);
                copy = NULL;
            }
            if (copy != NULL) pdf_array_push_drop(ctx, copies, copy);
        }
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

// A growable list of object numbers.
typedef struct {
    int *nums;
    int count;
    int capacity;
} NumList;

static int num_list_has(const NumList *list, int num) {
    for (int i = 0; i < list->count; i++) {
        if (list->nums[i] == num) return 1;
    }
    return 0;
}

static void num_list_add(fz_context *ctx, NumList *list, int num) {
    if (num <= 0 || num_list_has(list, num)) return;
    if (list->count == list->capacity) {
        int capacity = list->capacity == 0 ? 32 : list->capacity * 2;
        int *grown = (int *)realloc(list->nums, sizeof(int) * (size_t)capacity);
        if (grown == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory editing pages");
        list->nums = grown;
        list->capacity = capacity;
    }
    list->nums[list->count++] = num;
}

static void num_list_remove(NumList *list, int num) {
    for (int i = 0; i < list->count; i++) {
        if (list->nums[i] == num) {
            list->nums[i] = list->nums[--list->count];
            return;
        }
    }
}

// The widgets of the pages editInPlace removes (those [kept] marks 0), as object numbers in [out]. A widget that a kept page also lists
// is not one of them.
static void widgets_leaving(fz_context *ctx, pdf_document *doc, int count, const unsigned char *kept, NumList *out) {
    for (int pass = 0; pass < 2; pass++) {
        for (int i = 0; i < count; i++) {
            if ((pass == 0) == (kept[i] != 0)) continue;  // pass 0: removed pages add, pass 1: kept pages take back
            pdf_obj *annots = pdf_dict_get(ctx, pdf_lookup_page_obj(ctx, doc, i), PDF_NAME(Annots));
            int entries = pdf_array_len(ctx, annots);
            for (int k = 0; k < entries; k++) {
                pdf_obj *entry = pdf_array_get(ctx, annots, k);
                if (!pdf_is_indirect(ctx, entry)) continue;
                if (pass == 1) {
                    num_list_remove(out, pdf_to_num(ctx, entry));
                } else if (pdf_name_eq(ctx, pdf_dict_get(ctx, entry, PDF_NAME(Subtype)), PDF_NAME(Widget))) {
                    num_list_add(ctx, out, pdf_to_num(ctx, entry));
                }
            }
        }
    }
}

// Takes the widgets [leaving] out of a field array (/Fields or a field's /Kids), and a field whose kids all went with them, recording
// every node taken out in [gone]. A field with a widget on a page that stays keeps that widget and stays itself.
static void prune_fields(fz_context *ctx, pdf_obj *array, const NumList *leaving, NumList *gone, int depth) {
    if (array == NULL || !pdf_is_array(ctx, array) || depth > 32) return;
    for (int i = pdf_array_len(ctx, array) - 1; i >= 0; i--) {
        pdf_obj *item = pdf_array_get(ctx, array, i);
        int num = pdf_to_num(ctx, item);
        if (num > 0 && num_list_has(leaving, num)) {
            pdf_array_delete(ctx, array, i);
            num_list_add(ctx, gone, num);
            continue;
        }
        pdf_obj *kids = pdf_dict_get(ctx, item, PDF_NAME(Kids));
        if (kids == NULL || !pdf_is_array(ctx, kids) || pdf_array_len(ctx, kids) == 0) continue;
        prune_fields(ctx, kids, leaving, gone, depth + 1);
        if (pdf_array_len(ctx, kids) == 0) {
            pdf_array_delete(ctx, array, i);
            num_list_add(ctx, gone, num);
        }
    }
}

// Takes the form fields of removed pages out of the form: a page deleted in place left them in /AcroForm /Fields, so other readers
// still listed, exported and calculated fields with no page (R05-015). /CO loses the fields that went.
static void prune_form(fz_context *ctx, pdf_document *doc, const NumList *leaving) {
    pdf_obj *acroform = pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/AcroForm");
    if (acroform == NULL) return;
    NumList gone;
    memset(&gone, 0, sizeof(gone));
    fz_var(gone);
    fz_try(ctx) {
        prune_fields(ctx, pdf_dict_get(ctx, acroform, PDF_NAME(Fields)), leaving, &gone, 0);
        pdf_obj *order = pdf_dict_get(ctx, acroform, PDF_NAME(CO));
        if (pdf_is_array(ctx, order)) {
            for (int i = pdf_array_len(ctx, order) - 1; i >= 0; i--) {
                if (num_list_has(&gone, pdf_to_num(ctx, pdf_array_get(ctx, order, i)))) pdf_array_delete(ctx, order, i);
            }
        }
    }
    fz_always(ctx) {
        free(gone.nums);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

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
    unsigned char *seen = NULL;
    NumList leaving;
    memset(&leaving, 0, sizeof(leaving));
    fz_var(fresh);
    fz_var(result);
    fz_var(seen);
    fz_var(leaving);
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
                // A page kept twice would sit twice in /Kids, but a page object has one /Parent, so the tree would be invalid. Such an
                // edit is answered like a nested tree: Kotlin assembles a new file, which copies the page.
                seen = (unsigned char *)calloc((size_t)count, 1);
                if (seen == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory editing pages");
                int repeated = 0;
                for (jsize i = 0; i < n && !repeated; i++) {
                    if (seen[keep[i]]) repeated = 1;
                    seen[keep[i]] = 1;
                }
                if (repeated) {
                    result = OS_NOT_FLAT;
                    fz_throw(ctx, FZ_ERROR_ARGUMENT, "a page is kept twice");
                }
                // The widgets of the pages that leave, read while the tree still has them (R05-015).
                widgets_leaving(ctx, doc, count, seen, &leaving);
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
                    if (leaving.count > 0) prune_form(ctx, doc, &leaving);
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
            if (result != OS_NOT_FLAT) result = OS_FAILED;  // a repeated page is answered with OS_NOT_FLAT, above
        }
    }
    free(seen);
    free(leaving.nums);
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
        // Each block is kept as soon as it is grown: a block realloc moved is no longer at the old address, so freeing the new one
        // here and leaving the old pointer in place would free it twice when the device is dropped.
        fz_image **images = realloc(placements->images, sizeof(*images) * (size_t)next);
        if (images == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing images");
        placements->images = images;
        fz_matrix *matrices = realloc(placements->matrices, sizeof(*matrices) * (size_t)next);
        if (matrices == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing images");
        placements->matrices = matrices;
        placements->capacity = next;
    }
    // Kept, not borrowed: an image the store let go of during the run would be freed, and the address compared below could then be
    // another image's, or the inventory's own load of it a new one, which left the image with no displayed size (R05-006). Held,
    // it stays in the store, so the inventory's pdf_load_image is handed this same image.
    placements->images[placements->count] = fz_keep_image(ctx, image);
    placements->matrices[placements->count] = ctm;
    placements->count++;
}

static void placement_drop(fz_context *ctx, fz_device *dev) {
    PlacementDevice *placements = (PlacementDevice *)dev;
    for (int i = 0; i < placements->count; i++) fz_drop_image(ctx, placements->images[i]);
    placements->count = 0;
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
// is stored (usually an indirect reference). [*found] counts them as they are added, at most [capacity], so a caller that catches a
// throw part way still frees every name made.
static void image_xobjects(fz_context *ctx, pdf_obj *page, char **names, pdf_obj **objects, int capacity, int *found) {
    *found = 0;
    pdf_obj *inherited = pdf_dict_get_inheritable(ctx, page, PDF_NAME(Resources));
    if (inherited == NULL) return;
    pdf_obj *xobjects = pdf_dict_get(ctx, pdf_resolve_indirect(ctx, inherited), PDF_NAME(XObject));
    if (xobjects == NULL) return;
    xobjects = pdf_resolve_indirect(ctx, xobjects);
    int entries = pdf_dict_len(ctx, xobjects);
    for (int entry = 0; entry < entries && *found < capacity; entry++) {
        pdf_obj *value = pdf_dict_get_val(ctx, xobjects, entry);
        pdf_obj *resolved = pdf_resolve_indirect(ctx, value);
        if (resolved == NULL || !pdf_is_dict(ctx, resolved)) continue;
        const char *subtype = pdf_dict_get_name(ctx, resolved, PDF_NAME(Subtype));
        if (subtype == NULL || strcmp(subtype, "Image") != 0) continue;
        char *name = copy_string(pdf_to_name(ctx, pdf_dict_get_key(ctx, xobjects, entry)));
        if (name == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing images");
        names[*found] = name;
        objects[*found] = value;
        (*found)++;
    }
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
    if (doc == NULL || !has_page(s, doc, page)) {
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
    fz_image *image = NULL;
    fz_buffer *raw = NULL;
    jfloatArray result = NULL;
    fz_var(count);
    fz_var(pg);
    fz_var(dev);
    fz_var(values);
    fz_var(image);
    fz_var(raw);
    fz_var(result);
    fz_try(ctx) {
        pdf_obj *page_obj = pdf_lookup_page_obj(ctx, doc, page);
        image_xobjects(ctx, page_obj, names, objects, OS_IMAGE_CAPACITY, &count);
        pg = pdf_load_page(ctx, doc, page);
        dev = placement_device_new(ctx);
        fz_run_page(ctx, &pg->super, dev, fz_identity, NULL);
        fz_close_device(ctx, dev);
        PlacementDevice *placements = (PlacementDevice *)dev;
        values = calloc((size_t)count * OS_IMAGE_FIELDS + 1, sizeof(float));
        if (values == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory describing images");
        for (int i = 0; i < count; i++) {
            float *row = values + i * OS_IMAGE_FIELDS;
            // Both loads take the reference, as the page's own drawing does: MuPDF finds a stream by its object number, which only
            // the reference carries, and caches the image under it. Handed the resolved dictionary they looked for object 0 and
            // threw, so the inventory was unreadable for every PDF with an image (DU1).
            image = pdf_load_image(ctx, doc, objects[i]);
            row[0] = (float)pdf_to_num(ctx, objects[i]);
            row[1] = (float)image->w;
            row[2] = (float)image->h;
            row[3] = (float)image->bpc;
            row[4] = (float)image->n;
            raw = pdf_load_raw_stream(ctx, objects[i]);
            row[5] = (float)fz_buffer_storage(ctx, raw, NULL);
            fz_drop_buffer(ctx, raw);
            raw = NULL;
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
            image = NULL;
        }
        jsize n = (jsize)(count * OS_IMAGE_FIELDS);
        result = (*env)->NewFloatArray(env, n);
        if (result != NULL && n > 0) (*env)->SetFloatArrayRegion(env, result, 0, n, values);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, raw);
        fz_drop_image(ctx, image);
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
    if (doc == NULL || !has_page(s, doc, page)) {
        set_error(s, "no such page");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    char *names[OS_IMAGE_CAPACITY];
    pdf_obj *objects[OS_IMAGE_CAPACITY];
    int count = 0;
    jobjectArray result = NULL;
    fz_var(count);
    fz_var(result);
    fz_try(ctx) {
        image_xobjects(ctx, pdf_lookup_page_obj(ctx, doc, page), names, objects, OS_IMAGE_CAPACITY, &count);
        jclass string_class = (*env)->FindClass(env, "java/lang/String");
        result = string_class != NULL ? (*env)->NewObjectArray(env, count, string_class, NULL) : NULL;
        if (result == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing images");
        for (int i = 0; i < count; i++) {
            // A PDF name is bytes, not always UTF-8; os_jstring_of reads a bad byte as U+FFFD instead of handing JNI invalid text.
            jstring name = os_jstring_of(env, names[i]);
            if (name == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory listing images");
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

// True when the stream's last filter is a lossy one (DCTDecode or JPXDecode): its pixels already went through one lossy encode.
static int has_lossy_filter(fz_context *ctx, pdf_obj *stream) {
    pdf_obj *filter = pdf_dict_get(ctx, stream, PDF_NAME(Filter));
    if (pdf_is_array(ctx, filter)) {
        int n = pdf_array_len(ctx, filter);
        filter = n > 0 ? pdf_array_get(ctx, filter, n - 1) : NULL;
    }
    return pdf_name_eq(ctx, filter, PDF_NAME(DCTDecode)) || pdf_name_eq(ctx, filter, PDF_NAME(JPXDecode));
}

// Recompresses one image XObject of a page (FR-PDF-020, per-image DPI and quality). The image is scaled down, never up, so that
// its pixels are no more than [maxDpi] at the size the page displays it ([displayWidth] by [displayHeight] points; a zero size
// leaves the scale alone), and re-encoded as JPEG at [quality]. Returns 1 when the image was rewritten, 0 when it was left as it is
// (a mask, a transparent or bilevel image, an inline image, a JPEG already at or below the target, or a rewrite that would not be
// smaller), and a negative status on failure. As rewriteImages does, it never adds a lossy generation for nothing and never grows
// the file (A4d-019).
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_rewriteImageOn(
    JNIEnv *env, jclass clazz, jlong handle, jint output, jint page, jstring name, jint maxDpi, jint quality,
    jfloat displayWidth, jfloat displayHeight) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, output);
    if (doc == NULL || output != s->output || !has_page(s, doc, page) || maxDpi <= 0 ||
        quality < 1 || quality > 100) {
        set_error(s, "the image settings are out of range");
        return OS_FAILED;
    }
    char *key = os_utf8_of(env, name);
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
        // The stored size, for the keep-only-if-smaller check; 0 when the file does not say, and then a rewrite is kept.
        int64_t stored = eligible ? pdf_dict_get_int64(ctx, stream, PDF_NAME(Length)) : 0;
        if (eligible) {
            // By the reference (eligible ones are indirect): MuPDF finds the stream by the object number only the reference
            // carries; handed the resolved dictionary it threw, and every per-image compression failed (DU1).
            loaded = pdf_load_image(ctx, doc, entry);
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
            // A JPEG that needs no scaling is at the target already: a second encode would only lose detail.
            int at_target = ctm == NULL && has_lossy_filter(ctx, stream);
            if (!at_target) pixmap = fz_get_pixmap_from_image(ctx, loaded, NULL, ctm, &width, &height);
            if (pixmap != NULL && fz_pixmap_alpha(ctx, pixmap) == 0) {
                fz_pixmap *out = pixmap;
                int components = fz_pixmap_components(ctx, pixmap);
                fz_colorspace *space = fz_pixmap_colorspace(ctx, pixmap);
                // The JPEG is labelled DeviceGray or DeviceRGB, so anything else is converted first: CMYK, Lab, and a one-component
                // spot colour (Separation), whose tint written as grey would come out inverted.
                int gray = components == 1 && fz_colorspace_is_gray(ctx, space);
                int plain_rgb = components == 3 && fz_colorspace_is_rgb(ctx, space);
                if (!gray && !plain_rgb) {
                    int to_gray = components == 1;
                    rgb = fz_convert_pixmap(ctx, pixmap, to_gray ? fz_device_gray(ctx) : fz_device_rgb(ctx), NULL, NULL,
                                            fz_default_color_params, 0);
                    out = rgb;
                    components = to_gray ? 1 : 3;
                }
                encoded = fz_new_buffer_from_pixmap_as_jpeg(ctx, out, fz_default_color_params, quality, 0);
                // Kept only when smaller than what the file already stores, as MuPDF's own rewriter's "when smaller" rule.
                if (stored <= 0 || (int64_t)fz_buffer_storage(ctx, encoded, NULL) < stored) {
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
    free(key);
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
    // A number that is not finite would be printed as "nan" or "inf" into the content stream, which no reader parses.
    if (doc == NULL || !has_page(s, doc, page) || !(size > 0) || !isfinite(size) || !isfinite(x) || !isfinite(y) ||
        !isfinite(red) || !isfinite(green) || !isfinite(blue)) {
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
            // pdf_dict_puts_drop releases the font even when it throws, so it is handed over before the call.
            pdf_obj *handed = font_object;
            font_object = NULL;
            pdf_dict_puts_drop(ctx, fonts, name, handed);
            fz_point origin = user_point(page_obj, ctx, x, y);
            // Room for seven numbers of up to about 47 characters each (a finite float printed with %.4f), the name and the operators.
            size_t capacity = strlen(hex) + 512;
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
    if (doc == NULL || !has_page(s, doc, page) || !(width > 0) || !(height > 0) || !isfinite(x) || !isfinite(y) ||
        !isfinite(width) || !isfinite(height)) {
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
        // pdf_dict_puts_drop releases the image even when it throws, so it is handed over before the call.
        pdf_obj *handed = image_object;
        image_object = NULL;
        pdf_dict_puts_drop(ctx, xobjects, name, handed);
        fz_point bottom_left = user_point(page_obj, ctx, x, y + height);
        fz_point bottom_right = user_point(page_obj, ctx, x + width, y + height);
        fz_point top_left = user_point(page_obj, ctx, x, y);
        stream = fz_malloc(ctx, 512);  // six numbers of up to about 47 characters each, the name and the operators
        // The image's unit square maps to the corners: (0,0) bottom left, (1,0) bottom right, (0,1) top left (an image's first row is its top).
        snprintf(stream, 512, "q %.4f %.4f %.4f %.4f %.4f %.4f cm /%s Do Q\n",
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
    if (doc == NULL || !has_page(s, doc, page)) {
        set_error(s, "the image cannot be replaced on that page");
        return OS_FAILED;
    }
    char *key = os_utf8_of(env, name);
    jsize length = (*env)->GetArrayLength(env, bytes);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (key == NULL || data == NULL) {
        set_error(s, "out of memory");
        free(key);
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
        pdf_obj *handed = image_object;  // released by pdf_dict_puts_drop even when it throws
        image_object = NULL;
        pdf_dict_puts_drop(ctx, xobjects, key, handed);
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
    free(key);
    return result;
}

// The first annotation (or, with [widgets], form widget) from [first] on that lies even in part under [area], in page space, or
// NULL. Pop-ups are skipped: they hold nothing of their own, and go with the annotation they belong to.
static pdf_annot *annotation_under(fz_context *ctx, pdf_annot *first, int widgets, fz_rect area) {
    for (pdf_annot *annot = first; annot != NULL; annot = widgets ? pdf_next_widget(ctx, annot) : pdf_next_annot(ctx, annot)) {
        if (pdf_annot_type(ctx, annot) == PDF_ANNOT_POPUP) continue;
        if (!fz_is_empty_rect(fz_intersect_rect(pdf_bound_annot(ctx, annot), area))) return annot;
    }
    return NULL;
}

// Takes out of the page every annotation and form field that lies under a redaction, as Acrobat's redaction does: MuPDF's own
// redaction removes only the links and free-text notes there, so a highlight that carries the words it marks in /Contents, a
// sticky note, a stamp or a filled-in field over the blacked-out area kept what the redaction was meant to remove (R05-002).
// The page's thumbnail, a picture of the page before the redaction, and its /PieceInfo go too.
static void redact_annotations(fz_context *ctx, pdf_page *pg, fz_rect area) {
    // Each pass deletes one and starts again, as MuPDF's pdf_redact_page_annotations does: a deletion unlinks it from the list.
    // The bound only guards against a list that does not shrink.
    for (int pass = 0; pass < 100000; pass++) {
        pdf_annot *annot = annotation_under(ctx, pdf_first_annot(ctx, pg), 0, area);
        if (annot == NULL) annot = annotation_under(ctx, pdf_first_widget(ctx, pg), 1, area);
        if (annot == NULL) break;
        pdf_delete_annot(ctx, pg, annot);
    }
    if (pdf_dict_get(ctx, pg->obj, PDF_NAME(Thumb)) != NULL) pdf_dict_del(ctx, pg->obj, PDF_NAME(Thumb));
    // /PieceInfo is private application data (Illustrator and Office keep a whole private copy of the page there), which no
    // redaction reads through.
    if (pdf_dict_get(ctx, pg->obj, PDF_NAME(PieceInfo)) != NULL) pdf_dict_del(ctx, pg->obj, PDF_NAME(PieceInfo));
}

// A picture of a page as it was before a redaction: its object, its size in pixels, and whether it was stored lossy (a JPEG).
typedef struct {
    int num;
    int w;
    int h;
    int lossy;
} OsImageNote;

#define OS_IMAGE_NOTES 64

// The quality a picture a redaction cleared pixels of is stored at again. High: these pixels have been through one JPEG already.
#define OS_REDACT_JPEG_QUALITY 90

// The page's picture XObjects, read without changing the page: null when it has none.
static pdf_obj *page_xobjects(fz_context *ctx, pdf_obj *page_obj) {
    pdf_obj *resources = pdf_dict_get_inheritable(ctx, page_obj, PDF_NAME(Resources));
    return pdf_dict_get(ctx, resources, PDF_NAME(XObject));
}

static int is_image_object(fz_context *ctx, pdf_obj *entry) {
    if (!pdf_is_indirect(ctx, entry)) return 0;
    return pdf_name_eq(ctx, pdf_dict_get(ctx, pdf_resolve_indirect(ctx, entry), PDF_NAME(Subtype)), PDF_NAME(Image));
}

// Notes the page's pictures before a redaction clears pixels in them. Returns how many were noted.
static int note_page_images(fz_context *ctx, pdf_obj *page_obj, OsImageNote *notes, int max) {
    pdf_obj *xobjects = page_xobjects(ctx, page_obj);
    int n = pdf_dict_len(ctx, xobjects);
    int count = 0;
    for (int i = 0; i < n && count < max; i++) {
        pdf_obj *entry = pdf_dict_get_val(ctx, xobjects, i);
        if (!is_image_object(ctx, entry)) continue;
        pdf_obj *stream = pdf_resolve_indirect(ctx, entry);
        notes[count].num = pdf_to_num(ctx, entry);
        notes[count].w = pdf_dict_get_int(ctx, stream, PDF_NAME(Width));
        notes[count].h = pdf_dict_get_int(ctx, stream, PDF_NAME(Height));
        notes[count].lossy = has_lossy_filter(ctx, stream);
        count++;
    }
    return count;
}

// MuPDF's redaction stores a picture it cleared pixels in as raw pixels, deflated: a scanned page, a JPEG of about a megabyte,
// came back at seven, and the file at more than twice its size (DT6-A5a). A picture that was a JPEG before is stored as a JPEG
// again, when that is smaller. A picture that was stored without loss stays so, and one with a mask or transparency is left alone.
// A picture that cannot be encoded again is kept as the redaction left it: the redaction itself has been done either way.
static void keep_redacted_images_as_jpeg(fz_context *ctx, pdf_document *doc, pdf_obj *page_obj, const OsImageNote *before,
                                         int noted) {
    pdf_obj *xobjects = page_xobjects(ctx, page_obj);
    int n = pdf_dict_len(ctx, xobjects);
    for (int i = 0; i < n; i++) {
        pdf_obj *entry = pdf_dict_get_val(ctx, xobjects, i);
        if (!is_image_object(ctx, entry)) continue;
        pdf_obj *stream = pdf_resolve_indirect(ctx, entry);
        if (has_lossy_filter(ctx, stream)) continue;
        int num = pdf_to_num(ctx, entry);
        int w = pdf_dict_get_int(ctx, stream, PDF_NAME(Width));
        int h = pdf_dict_get_int(ctx, stream, PDF_NAME(Height));
        int was_lossy = 0;
        int was_lossless = 0;
        for (int k = 0; k < noted; k++) {
            if (before[k].num == num && !before[k].lossy) was_lossless = 1;
            if (before[k].lossy && before[k].w == w && before[k].h == h) was_lossy = 1;
        }
        if (was_lossless || !was_lossy) continue;
        if (pdf_dict_get(ctx, stream, PDF_NAME(SMask)) != NULL || pdf_dict_get(ctx, stream, PDF_NAME(Mask)) != NULL ||
            pdf_dict_get_bool(ctx, stream, PDF_NAME(ImageMask)) || pdf_dict_get_int(ctx, stream, PDF_NAME(BitsPerComponent)) != 8) {
            continue;
        }
        fz_image *loaded = NULL;
        fz_pixmap *pixmap = NULL;
        fz_buffer *encoded = NULL;
        fz_var(loaded);
        fz_var(pixmap);
        fz_var(encoded);
        fz_try(ctx) {
            int64_t stored = pdf_dict_get_int64(ctx, stream, PDF_NAME(Length));
            // The reference, not the resolved dictionary: MuPDF finds a stream only through its reference (DU1).
            loaded = pdf_load_image(ctx, doc, entry);
            pixmap = fz_get_pixmap_from_image(ctx, loaded, NULL, NULL, NULL, NULL);
            int components = fz_pixmap_components(ctx, pixmap);
            fz_colorspace *space = fz_pixmap_colorspace(ctx, pixmap);
            int gray = components == 1 && fz_colorspace_is_gray(ctx, space);
            int plain_rgb = components == 3 && fz_colorspace_is_rgb(ctx, space);
            if (fz_pixmap_alpha(ctx, pixmap) == 0 && (gray || plain_rgb)) {
                encoded = fz_new_buffer_from_pixmap_as_jpeg(ctx, pixmap, fz_default_color_params, OS_REDACT_JPEG_QUALITY, 0);
                if (stored <= 0 || (int64_t)fz_buffer_storage(ctx, encoded, NULL) < stored) {
                    pdf_dict_put(ctx, stream, PDF_NAME(ColorSpace), gray ? PDF_NAME(DeviceGray) : PDF_NAME(DeviceRGB));
                    pdf_dict_put(ctx, stream, PDF_NAME(Filter), PDF_NAME(DCTDecode));
                    pdf_dict_dels(ctx, stream, "DecodeParms");
                    pdf_dict_dels(ctx, stream, "Decode");
                    pdf_update_stream(ctx, doc, stream, encoded, 1);
                }
            }
        }
        fz_always(ctx) {
            fz_drop_buffer(ctx, encoded);
            fz_drop_pixmap(ctx, pixmap);
            fz_drop_image(ctx, loaded);
        }
        fz_catch(ctx) {
            // Kept as the redaction left it.
        }
    }
}

// Applies one redaction of [count] rectangles of page space ([rects]: left, top, right, bottom each) to the page's content, for
// good: what it removes is gone from the file, not drawn over. [line_art], [image_method] and [text] are MuPDF's PDF_REDACT_*
// choices, which differ between a redaction and a text edit (A4b-015). [annotations] is a redaction: it leaves a black box on each
// rectangle and takes the annotations and fields under them out as well; a text edit does neither.
static jint redact_rects(EditSession *s, jint document, jint page, const float *rects, int count, int line_art, int image_method,
                         int text, int annotations) {
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || !has_page(s, doc, page) || count < 1) {
        set_error(s, "the region cannot be redacted on that page");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    pdf_page *pg = NULL;
    fz_quad *quads = NULL;
    int result = 0;
    fz_var(pg);
    fz_var(quads);
    fz_var(result);
    fz_try(ctx) {
        pg = pdf_load_page(ctx, doc, page);
        quads = fz_malloc_array(ctx, count, fz_quad);
        for (int i = 0; i < count; i++) {
            const float *r = rects + 4 * i;
            quads[i] = fz_quad_from_rect(fz_make_rect(fminf(r[0], r[2]), fminf(r[1], r[3]), fmaxf(r[0], r[2]), fmaxf(r[1], r[3])));
        }
        pdf_annot *annot = pdf_create_annot(ctx, pg, PDF_ANNOT_REDACT);
        fz_try(ctx) {
            if (count == 1) {
                pdf_set_annot_rect(ctx, annot, fz_rect_from_quad(quads[0]));
            } else {
                pdf_set_annot_quad_points(ctx, annot, count, quads);
            }
        }
        fz_always(ctx) {
            pdf_drop_annot(ctx, annot);
        }
        fz_catch(ctx) {
            fz_rethrow(ctx);
        }
        OsImageNote notes[OS_IMAGE_NOTES];
        int noted = image_method == PDF_REDACT_IMAGE_PIXELS ? note_page_images(ctx, pg->obj, notes, OS_IMAGE_NOTES) : 0;
        pdf_redact_options options;
        memset(&options, 0, sizeof(options));
        // A redaction leaves a black box where it removed something, as Acrobat's does, so a reader can see that it did (R05-010);
        // a text edit's clearing leaves the page clean for the text drawn over it.
        options.black_boxes = annotations ? 1 : 0;
        options.image_method = image_method;
        options.line_art = line_art;
        options.text = text;
        pdf_redact_page(ctx, doc, pg, &options);
        if (annotations) {
            for (int i = 0; i < count; i++) redact_annotations(ctx, pg, fz_rect_from_quad(quads[i]));
        }
        if (noted > 0) keep_redacted_images_as_jpeg(ctx, doc, pg->obj, notes, noted);
    }
    fz_always(ctx) {
        fz_free(ctx, quads);
        if (pg != NULL) pdf_drop_page(ctx, pg);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    return result;
}

static jint redact_rect(EditSession *s, jint document, jint page, float x0, float y0, float x1, float y1, int line_art,
                        int image_method, int annotations) {
    float rect[4] = {x0, y0, x1, y1};
    return redact_rects(s, document, page, rect, 1, line_art, image_method, PDF_REDACT_TEXT_REMOVE, annotations);
}

// A redaction, for good (FR-PDF-018). [rects] holds rectangles of page space, four floats each (left, top, right, bottom): the first
// is the box the person drew, the others are the boxes of the words that box touches. Under the first, MuPDF's own test takes the
// text out. Under all of them the pixels of pictures are cleared, line art that touches them goes, annotations and fields go, and a
// black box is left, so a scanned word the box covered only half of is not left readable in the picture above the box (DT6-A5a).
// The text of the touched words is not taken out here: their boxes meet the lines above and below, whose glyphs MuPDF's test would
// take too. The caller removes it glyph by glyph with removeTextAt.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_redactRegions(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jfloatArray rects) {
    (void)clazz;
    EditSession *s = session_of(handle);
    jsize count = rects == NULL ? 0 : (*env)->GetArrayLength(env, rects) / 4;
    if (count <= 0) {
        set_error(s, "the region cannot be redacted on that page");
        return OS_FAILED;
    }
    jfloat *values = (*env)->GetFloatArrayElements(env, rects, NULL);
    if (values == NULL) {
        set_error(s, "the regions cannot be read");
        return OS_FAILED;
    }
    jint result = redact_rects(s, document, page, values, 1, PDF_REDACT_LINE_ART_NONE, PDF_REDACT_IMAGE_NONE,
                               PDF_REDACT_TEXT_REMOVE, 0);
    if (result == 0) {
        result = redact_rects(s, document, page, values, (int)count, PDF_REDACT_LINE_ART_REMOVE_IF_TOUCHED,
                              PDF_REDACT_IMAGE_PIXELS, PDF_REDACT_TEXT_NONE, 1);
    }
    (*env)->ReleaseFloatArrayElements(env, rects, values, JNI_ABORT);
    return result;
}

// Removes the old glyphs of a text run inside the rectangle (x0, y0) to (x1, y1) of page space, so the caller can overlay the new
// text: the redact-and-overlay edit of a run whose font has no glyph for the new text (A4b-015). It is not a redaction: line art is
// removed only when it lies wholly inside the run's box, so a table rule that crosses the run stays, and images are left whole, so a
// letterhead or a scan behind the run does not get a blank hole where the old words were.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_clearTextRun(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jfloat x0, jfloat y0, jfloat x1, jfloat y1) {
    (void)env;
    (void)clazz;
    return redact_rect(session_of(handle), document, page, x0, y0, x1, y1, PDF_REDACT_LINE_ART_REMOVE_IF_COVERED,
                       PDF_REDACT_IMAGE_NONE, 0);
}

// Half the side of the square put around each point removeTextAt is given, in points: small enough to touch no glyph but the one
// drawn over the point, and still a box MuPDF's test can intersect.
#define OS_TEXT_POINT_HALF 0.05f

// Removes from [page] every glyph drawn over one of [points] (x, y pairs in page space), and nothing else: no picture, line art or
// black box. A redaction calls it with the middle of each character of every word its box touches, so a word the box only partly
// covers goes whole; MuPDF's own redaction tests each glyph alone, with its box shrunk by a tenth, and left the rest of the word (and
// a glyph the box only grazed) in the file (DT5-A5-02).
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_removeTextAt(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page, jfloatArray points) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || !has_page(s, doc, page)) {
        set_error(s, "the text cannot be removed on that page");
        return OS_FAILED;
    }
    jsize count = points == NULL ? 0 : (*env)->GetArrayLength(env, points) / 2;
    if (count <= 0) return 0;
    jfloat *xy = (*env)->GetFloatArrayElements(env, points, NULL);
    if (xy == NULL) {
        set_error(s, "the points cannot be read");
        return OS_FAILED;
    }
    fz_context *ctx = s->ctx;
    pdf_page *pg = NULL;
    fz_quad *quads = NULL;
    int result = 0;
    fz_var(pg);
    fz_var(quads);
    fz_var(result);
    fz_try(ctx) {
        quads = fz_malloc_array(ctx, count, fz_quad);
        for (jsize i = 0; i < count; i++) {
            float x = xy[2 * i];
            float y = xy[2 * i + 1];
            quads[i] = fz_quad_from_rect(
                fz_make_rect(x - OS_TEXT_POINT_HALF, y - OS_TEXT_POINT_HALF, x + OS_TEXT_POINT_HALF, y + OS_TEXT_POINT_HALF));
        }
        pg = pdf_load_page(ctx, doc, page);
        pdf_annot *annot = pdf_create_annot(ctx, pg, PDF_ANNOT_REDACT);
        fz_try(ctx) {
            pdf_set_annot_quad_points(ctx, annot, count, quads);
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
        options.image_method = PDF_REDACT_IMAGE_NONE;
        options.line_art = PDF_REDACT_LINE_ART_NONE;
        options.text = PDF_REDACT_TEXT_REMOVE;
        pdf_redact_page(ctx, doc, pg, &options);
    }
    fz_always(ctx) {
        fz_free(ctx, quads);
        if (pg != NULL) pdf_drop_page(ctx, pg);
    }
    fz_catch(ctx) {
        remember(s);
        result = OS_FAILED;
    }
    (*env)->ReleaseFloatArrayElements(env, points, xy, JNI_ABORT);
    return result;
}

// Every character of [page] as five floats: its Unicode code, then the left, top, right and bottom of its box in page space (points,
// y down); a row whose code is -1 ends a line. Unlike the line readers, text outside the page box is listed, and ActualText does not
// stand in for the glyphs, so each box is where its glyph is drawn: a redaction reads them to find the words its box touches.
JNIEXPORT jfloatArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_pageCharBoxes(
    JNIEnv *env, jclass clazz, jlong handle, jint document, jint page) {
    (void)clazz;
    EditSession *s = session_of(handle);
    pdf_document *doc = document_at(s, document);
    if (doc == NULL || !has_page(s, doc, page)) {
        set_error(s, "no such page");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    pdf_page *pg = NULL;
    fz_stext_page *text = NULL;
    float *values = NULL;
    int rows = 0;
    int capacity = 0;
    jfloatArray result = NULL;
    fz_var(pg);
    fz_var(text);
    fz_var(values);
    fz_var(rows);
    fz_var(capacity);
    fz_var(result);
    fz_try(ctx) {
        pg = pdf_load_page(ctx, doc, page);
        fz_stext_options options;
        fz_init_stext_options(ctx, &options);
        options.flags &= ~FZ_STEXT_CLIP;
        options.flags |= FZ_STEXT_IGNORE_ACTUALTEXT;
        text = fz_new_stext_page_from_page(ctx, &pg->super, &options);
        for (fz_stext_block *block = text->first_block; block; block = block->next) {
            if (block->type != FZ_STEXT_BLOCK_TEXT) continue;
            for (fz_stext_line *line = block->u.t.first_line; line; line = line->next) {
                for (fz_stext_char *ch = line->first_char;; ch = ch->next) {
                    if (rows == capacity) {
                        int next = capacity == 0 ? 256 : capacity * 2;
                        float *grown = realloc(values, sizeof(float) * 5 * (size_t)next);
                        if (grown == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory reading text");
                        values = grown;
                        capacity = next;
                    }
                    float *row = values + rows * 5;
                    rows++;
                    if (ch == NULL) {
                        row[0] = -1.0f;
                        row[1] = row[2] = row[3] = row[4] = 0.0f;
                        break;
                    }
                    fz_rect box = fz_rect_from_quad(ch->quad);
                    row[0] = (float)ch->c;
                    row[1] = box.x0;
                    row[2] = box.y0;
                    row[3] = box.x1;
                    row[4] = box.y1;
                }
            }
        }
        jsize n = (jsize)(rows * 5);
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

// ---------------------------------------------------------------- text lines (phase 5.5, FR-PDF-012)

// Appends one rune in modified UTF-8, the form the JVM reads with NewStringUTF: a supplementary character is a surrogate pair.
static void append_modified_utf8(fz_context *ctx, fz_buffer *out, int rune) {
    unsigned units[2];
    int count = 1;
    if (rune < 0 || rune > 0x10FFFF) rune = 0xFFFD;  // not a Unicode scalar: written as the replacement character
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
    if (doc == NULL || !has_page(s, doc, page)) {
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
        // MuPDF's defaults: text clipped away or outside the page box is not listed (the same options in both line readers).
        fz_init_stext_options(ctx, &options);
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
    if (doc == NULL || !has_page(s, doc, page)) {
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
        // MuPDF's defaults: text clipped away or outside the page box is not listed (the same options in both line readers).
        fz_init_stext_options(ctx, &options);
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
    jboolean can = JNI_FALSE;
    fz_var(can);
    // The check reads the document's state and can throw on a damaged file; a throw outside fz_try ends the process.
    fz_try(s->ctx) {
        can = pdf_can_be_saved_incrementally(s->ctx, doc) ? JNI_TRUE : JNI_FALSE;
    }
    fz_catch(s->ctx) {
        remember(s);
        can = JNI_FALSE;
    }
    return can;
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
    char *path = os_utf8_of(env, destination);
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
    free(path);
    return result;
}

// ---------------------------------------------------------------- workbench composition (phase 5.1, FR-PDF-013 to 017)

#define OS_MAX_FORM_DEPTH 4

// The rotation a page's /Rotate gives, as 0, 90, 180 or 270 clockwise, snapped to the nearest quarter as MuPDF snaps it when it
// draws the page and measures it for pageBox (pdf_page_obj_transform_box), so a stray /Rotate 89 is the 90 the viewer shows.
static int page_quarter_turns(fz_context *ctx, pdf_obj *page) {
    int rotation = pdf_dict_get_inheritable_int(ctx, page, PDF_NAME(Rotate)) % 360;
    if (rotation < 0) rotation += 360;
    return (rotation + 45) / 90 * 90 % 360;
}

// The stored box of a page, in its own user space, as MuPDF takes it when it draws and measures the page: the crop box cut to the
// media box, else the media box, else a Letter page. A crop box larger than its paper was used whole here, so the form a composed
// sheet draws, and the crop it is given, did not match the size pageBox reported for the same page (R05-007).
static fz_rect page_stored_box(fz_context *ctx, pdf_obj *page) {
    fz_rect media = pdf_dict_get_inheritable_rect(ctx, page, PDF_NAME(MediaBox));
    fz_rect box = pdf_dict_get_inheritable_rect(ctx, page, PDF_NAME(CropBox));
    box = fz_is_empty_rect(box) ? media : fz_intersect_rect(box, media);
    if (fz_is_empty_rect(box)) box = fz_make_rect(0, 0, 612, 792);
    return box;
}

// The page's /UserUnit: how many points one unit of its user space is (ISO 32000-1, 14.11.2.1). MuPDF scales the page by it, so the
// sizes pageBox reports are in points times this.
static float page_user_unit(fz_context *ctx, pdf_obj *page) {
    float unit = pdf_dict_get_real_default(ctx, page, PDF_NAME(UserUnit), 1);
    return unit > 0 && isfinite(unit) ? unit : 1;
}

// The matrix that takes the stored box to the box a viewer shows: the page's origin moved to zero, scaled by its /UserUnit, then
// turned as /Rotate turns it. It is the transform core/domain writes as PageGeometry.displayTransform (where the unit is always 1),
// so both sides agree on where a page lands; with the unit, a page of another unit lands at the size pageBox reported for it.
static fz_matrix page_display_matrix(fz_rect box, int rotation, float unit) {
    float w = (box.x1 - box.x0) * unit;
    float h = (box.y1 - box.y0) * unit;
    fz_matrix origin = fz_concat(fz_translate(-box.x0, -box.y0), fz_scale(unit, unit));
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
        fz_matrix matrix = page_display_matrix(box, page_quarter_turns(ctx, pageobj), page_user_unit(ctx, pageobj));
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
    fz_try(ctx) {
        pdf_dict_puts_drop(ctx, font, "Type", pdf_new_name(ctx, "Font"));
        pdf_dict_puts_drop(ctx, font, "Subtype", pdf_new_name(ctx, "Type1"));
        pdf_dict_puts_drop(ctx, font, "BaseFont", pdf_new_name(ctx, base));
        pdf_dict_puts_drop(ctx, font, "Encoding", pdf_new_name(ctx, "WinAnsiEncoding"));
    }
    fz_catch(ctx) {
        pdf_drop_obj(ctx, font);
        fz_rethrow(ctx);
    }
    return font;
}

// Carries the annotations of source page [srcPage] of [document] onto composed page [outputPage] of the output, through [placement]: the
// matrix the composer drew the page with, from its displayed frame. Each annotation is copied as an assembly copies one, so its link
// destinations are kept only where the output shows the target, and its rectangle is taken through the same matrix as the page. An
// annotation that cannot be carried is left out and the page is still written (phase 5.1, FR-PDF-015).
// Takes a flat array of x, y numbers through [m], in place: the shape of QuadPoints, Vertices, L and CL.
static void transform_points(fz_context *ctx, pdf_obj *array, fz_matrix m) {
    array = resolve_or_null(ctx, array);
    if (array == NULL || !pdf_is_array(ctx, array)) return;
    int n = pdf_array_len(ctx, array);
    for (int i = 0; i + 1 < n; i += 2) {
        fz_point p = fz_transform_point_xy(pdf_array_get_real(ctx, array, i), pdf_array_get_real(ctx, array, i + 1), m);
        pdf_array_put_real(ctx, array, i, p.x);
        pdf_array_put_real(ctx, array, i + 1, p.y);
    }
}

// Takes every point an annotation stores besides its /Rect through [m] (A4d-020): the quads of a highlight, the strokes of ink, the
// vertices of a polygon or polyline, the ends of a line and the callout line of a free-text note. A reader that draws markup from
// these keys, rather than from the appearance, then draws it where the page now is on the composed sheet.
static void transform_geometry(fz_context *ctx, pdf_obj *annot, fz_matrix m) {
    transform_points(ctx, pdf_dict_get(ctx, annot, PDF_NAME(QuadPoints)), m);
    transform_points(ctx, pdf_dict_get(ctx, annot, PDF_NAME(Vertices)), m);
    transform_points(ctx, pdf_dict_get(ctx, annot, PDF_NAME(L)), m);
    transform_points(ctx, pdf_dict_get(ctx, annot, PDF_NAME(CL)), m);
    pdf_obj *ink = resolve_or_null(ctx, pdf_dict_get(ctx, annot, PDF_NAME(InkList)));
    if (ink != NULL && pdf_is_array(ctx, ink)) {
        int strokes = pdf_array_len(ctx, ink);
        for (int i = 0; i < strokes; i++) transform_points(ctx, pdf_array_get(ctx, ink, i), m);
    }
}

static void carry_placed(EditSession *s, int output, int outputPage, int document, int srcPage, fz_matrix placement) {
    fz_context *ctx = s->ctx;
    pdf_document *dst = s->documents[output];
    pdf_obj *srcPageObj = pdf_lookup_page_obj(ctx, s->documents[document], srcPage);
    pdf_obj *annots = resolve_or_null(ctx, pdf_dict_get(ctx, srcPageObj, PDF_NAME(Annots)));
    if (annots == NULL || !pdf_is_array(ctx, annots)) return;
    fz_matrix shown = page_display_matrix(page_stored_box(ctx, srcPageObj), page_quarter_turns(ctx, srcPageObj),
                                          page_user_unit(ctx, srcPageObj));
    fz_matrix total = fz_concat(shown, placement);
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
                    transform_geometry(ctx, dict, total);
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
            fz_report_error(ctx);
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
                    char name[32];
                    snprintf(name, sizeof(name), "OsGS%d", (int)k);
                    // The state joins its dictionary first, which then owns it (and releases it if that throws), so a later
                    // failure cannot leak it.
                    pdf_obj *state = pdf_new_dict(ctx, dst, 3);
                    pdf_dict_puts_drop(ctx, states, name, state);
                    pdf_dict_puts_drop(ctx, state, "Type", pdf_new_name(ctx, "ExtGState"));
                    pdf_dict_puts_drop(ctx, state, "ca", pdf_new_real(ctx, opacity[k]));
                    pdf_dict_puts_drop(ctx, state, "CA", pdf_new_real(ctx, opacity[k]));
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
        fz_matrix to_display = page_display_matrix(box, page_quarter_turns(ctx, pageobj), page_user_unit(ctx, pageobj));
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
    s->image_document = doc;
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
        if (size > (size_t)INT32_MAX) fz_throw(ctx, FZ_ERROR_LIMIT, "the image is too large to hand over");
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
    char joined[256] = "";
    // Resolving the image can load its object from the file, which can throw; a throw outside fz_try ends the process.
    fz_try(ctx) {
        pdf_obj *dict = pdf_resolve_indirect(ctx, s->images[index]);
        pdf_obj *filter = pdf_dict_gets(ctx, dict, "Filter");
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
    }
    fz_catch(ctx) {
        remember(s);
        joined[0] = '\0';
    }
    return os_jstring_of(env, joined);
}

// The width, height and bits per component of image [index]: `[width, height, bits]`, zeros where the image has no such entry.
JNIEXPORT jintArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imageGeometry(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    jint values[3] = {0, 0, 0};
    if (index >= 0 && index < s->image_count) {
        fz_context *ctx = s->ctx;
        fz_var(values);
        fz_try(ctx) {
            pdf_obj *dict = pdf_resolve_indirect(ctx, s->images[index]);
            pdf_obj *width = pdf_dict_gets(ctx, dict, "Width");
            pdf_obj *height = pdf_dict_gets(ctx, dict, "Height");
            pdf_obj *bits = pdf_dict_gets(ctx, dict, "BitsPerComponent");
            values[0] = width != NULL ? pdf_to_int(ctx, width) : 0;
            values[1] = height != NULL ? pdf_to_int(ctx, height) : 0;
            values[2] = bits != NULL ? pdf_to_int(ctx, bits) : 0;
        }
        fz_catch(ctx) {
            remember(s);
            values[0] = values[1] = values[2] = 0;
        }
    }
    jintArray out = (*env)->NewIntArray(env, 3);
    if (out != NULL) (*env)->SetIntArrayRegion(env, out, 0, 3, values);
    return out;
}

// Image [index] of the list decoded and written as a PNG file (grey or RGB; other colour spaces are converted to RGB, an indexed image is
// expanded). This is for a stream that is not a whole image file (Flate, LZW, CCITT, JBIG2, a chain of filters), whose stored bytes no
// viewer opens (R10a-009). Null when it cannot be decoded, is a stencil mask, or is larger than OS_MAX_PNG_PIXELS.
#define OS_MAX_PNG_PIXELS (40LL * 1000 * 1000)
JNIEXPORT jbyteArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imagePng(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    if (index < 0 || index >= s->image_count || s->image_document == NULL) {
        set_error(s, "no such image");
        return NULL;
    }
    fz_context *ctx = s->ctx;
    fz_image *image = NULL;
    fz_pixmap *pixmap = NULL;
    fz_buffer *png = NULL;
    jbyteArray out = NULL;
    fz_var(image);
    fz_var(pixmap);
    fz_var(png);
    fz_var(out);
    fz_try(ctx) {
        pdf_obj *dict = pdf_resolve_indirect(ctx, s->images[index]);
        if (pdf_dict_get_bool(ctx, dict, PDF_NAME(ImageMask))) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a stencil mask has no picture");
        image = pdf_load_image(ctx, s->image_document, s->images[index]);
        if (image->w <= 0 || image->h <= 0 || (long long)image->w * (long long)image->h > OS_MAX_PNG_PIXELS) {
            fz_throw(ctx, FZ_ERROR_LIMIT, "the image is too large to decode");
        }
        pixmap = fz_get_unscaled_pixmap_from_image(ctx, image);
        if (pixmap->colorspace == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the image has no colours");
        png = fz_new_buffer_from_pixmap_as_png(ctx, pixmap, fz_default_color_params);
        if (png == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the image is empty");
        unsigned char *data = NULL;
        size_t size = fz_buffer_storage(ctx, png, &data);
        if (size > (size_t)INT32_MAX) fz_throw(ctx, FZ_ERROR_LIMIT, "the image is too large to hand over");
        out = (*env)->NewByteArray(env, (jsize)size);
        if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, (jsize)size, (const jbyte *)data);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, png);
        fz_drop_pixmap(ctx, pixmap);
        fz_drop_image(ctx, image);
    }
    fz_catch(ctx) {
        remember(s);
        out = NULL;
    }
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
    const char *message = fz_convert_error(e->ctx, NULL);  // keeps the message and marks the error handled, as remember() does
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
    char *file = os_utf8_of(env, path);
    if (file == NULL) {
        fz_drop_context(e->ctx);
        free(e);
        return 0;
    }
    e->path = strdup(file);
    if (e->path == NULL) {
        // save() compares against the path, so an editor without one cannot be used.
        free(file);
        fz_drop_context(e->ctx);
        free(e);
        return 0;
    }
    fz_try(e->ctx) {
        e->doc = pdf_open_document(e->ctx, file);
    }
    fz_catch(e->ctx) {
        editor_remember(e);
    }
    free(file);
    return (jlong)(intptr_t)e;
}

JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_lastError(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    return os_jstring_of(env, e == NULL ? "no editor" : e->error);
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
    fz_image *image = NULL;
    pdf_obj *page = NULL;
    pdf_obj *picture = NULL;
    fz_var(picture_buffer);
    fz_var(image);
    fz_var(page);
    fz_var(picture);
    fz_try(ctx) {
        int count = pdf_count_pages(ctx, doc);
        if (pageIndex < 0 || pageIndex >= count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no such page %d", (int)pageIndex);
        if (!(width > 0.0f) || !(height > 0.0f)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the image has no size");
        // A number that is not finite would be printed as "nan" or "inf" into the content stream, which no reader parses.
        if (!isfinite(x0) || !isfinite(y0) || !isfinite(width) || !isfinite(height) || !isfinite(degrees)) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "the image's place is not a number");
        }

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

        // The page's content is appended, so what the page already draws is untouched. The page's own streams are wrapped in q and Q
        // first: content that leaves a transform, a clip or a colour set at its end would otherwise move or clip the picture.
        append_content(ctx, doc, page, content);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, picture);
        fz_drop_image(ctx, image);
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
    char *chars = os_utf8_of(env, text);
    if (chars == NULL) {
        editor_fail(e, "the text cannot be read");
        return -1;
    }
    int result = 0;
    pdf_obj *page = NULL;
    pdf_obj *font = NULL;
    pdf_obj *font_ref = NULL;
    fz_var(page);
    fz_var(font);
    fz_var(font_ref);
    fz_try(ctx) {
        int count = pdf_count_pages(ctx, doc);
        if (pageIndex < 0 || pageIndex >= count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no such page %d", (int)pageIndex);
        if (!(width > 0.0f) || !(height > 0.0f)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the text box has no size");
        if (!isfinite(x0) || !isfinite(y0) || !isfinite(width) || !isfinite(height) || !isfinite(degrees)) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "the text box's place is not a number");
        }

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
        // pdf_add_object_drop releases the font even when it throws, so it is handed over before the call; cleared after it, the
        // always block dropped it a second time on that throw. The reference it returns is dropped there on every path (M2-007).
        pdf_obj *handed = font;
        font = NULL;
        font_ref = pdf_add_object_drop(ctx, doc, handed);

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
        pdf_obj *fonts = pdf_dict_get(ctx, resources, PDF_NAME(Font));
        if (fonts == NULL) fonts = pdf_dict_put_dict(ctx, resources, PDF_NAME(Font), 4);

        char name[32];
        int n = 0;
        do {
            snprintf(name, sizeof(name), "OsFont%d", n);
            n++;
        } while (pdf_dict_gets(ctx, fonts, name) != NULL);
        pdf_dict_puts(ctx, fonts, name, font_ref);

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
        // Appended after the page's own content, which is wrapped in q and Q first, as addImage does.
        append_content(ctx, doc, page, content);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, font);
        pdf_drop_obj(ctx, font_ref);
    }
    fz_catch(ctx) {
        editor_remember(e);
        result = -1;
    }
    free(chars);
    return result;
}

// Draws filled shapes over page `pageIndex` (A12a-011: a drawn signature as vector paths). `points` holds the points of every shape in
// turn, two floats each, in the unit square of the box: x runs 0 to 1 across it and y 0 to 1 down, from its top-left corner. `counts`
// gives the number of points of each shape. The box (x0, y0, width, height) is in points from the page's top-left corner and turns by
// `degrees` about its centre, as addImage does. The shapes are filled in `rgb` (0xRRGGBB) with the non-zero rule, so shapes that overlap
// stay solid. Returns 0, or a negative number with the message in lastError().
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_addPaths(
    JNIEnv *env, jclass clazz, jlong handle, jint pageIndex, jfloatArray points, jintArray counts, jfloat x0, jfloat y0,
    jfloat width, jfloat height, jfloat degrees, jint rgb) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL || e->doc == NULL) return -1;
    fz_context *ctx = e->ctx;
    pdf_document *doc = e->doc;
    jsize point_count = (*env)->GetArrayLength(env, points);
    jsize shape_count = (*env)->GetArrayLength(env, counts);
    float *coords = (float *)malloc(sizeof(float) * (size_t)(point_count > 0 ? point_count : 1));
    int *sizes = (int *)malloc(sizeof(int) * (size_t)(shape_count > 0 ? shape_count : 1));
    if (coords == NULL || sizes == NULL) {
        free(coords);
        free(sizes);
        editor_fail(e, "the shapes could not be read");
        return -1;
    }
    if (point_count > 0) (*env)->GetFloatArrayRegion(env, points, 0, point_count, coords);
    if (shape_count > 0) (*env)->GetIntArrayRegion(env, counts, 0, shape_count, sizes);

    int result = 0;
    int s;
    pdf_obj *page = NULL;
    fz_buffer *content = NULL;
    fz_var(page);
    fz_var(content);
    fz_try(ctx) {
        int count = pdf_count_pages(ctx, doc);
        long needed = 0;
        int i;
        if (pageIndex < 0 || pageIndex >= count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "no such page %d", (int)pageIndex);
        if (!(width > 0.0f) || !(height > 0.0f)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the shapes have no size");
        if (!isfinite(x0) || !isfinite(y0) || !isfinite(width) || !isfinite(height) || !isfinite(degrees)) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "the shapes' place is not a number");
        }
        if (shape_count <= 0) fz_throw(ctx, FZ_ERROR_ARGUMENT, "there are no shapes");
        for (s = 0; s < shape_count; s++) {
            if (sizes[s] < 3) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a shape has fewer than three points");
            // Checked before it is added: `long` is 32 bits on armeabi-v7a, so a sum of large counts could wrap round to the right
            // total and the loop below would read the points past their end (M2-009).
            if ((long)sizes[s] > (long)(point_count / 2) - needed) {
                fz_throw(ctx, FZ_ERROR_ARGUMENT, "the shape points do not match their counts");
            }
            needed += sizes[s];
        }
        if (needed * 2 != (long)point_count) fz_throw(ctx, FZ_ERROR_ARGUMENT, "the shape points do not match their counts");
        for (i = 0; i < point_count; i++) {
            if (!isfinite(coords[i])) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a shape point is not a number");
        }

        page = pdf_resolve_indirect(ctx, pdf_lookup_page_obj(ctx, doc, pageIndex));
        if (page == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the page cannot be read");

        fz_rect box;
        fz_matrix page_ctm;
        pdf_page_obj_transform(ctx, page, &box, &page_ctm);

        // The unit square of the box with its top row at v = 1, as display_matrix maps it: a point at y from the top takes v = 1 - y.
        // The display matrix then turns and places it, and the page's inverse takes display points back to user space.
        fz_matrix flip = fz_make_matrix(1.0f, 0.0f, 0.0f, -1.0f, 0.0f, 1.0f);
        fz_matrix display = display_matrix(x0, y0, width, height, degrees);
        fz_matrix user = fz_concat(flip, fz_concat(display, fz_invert_matrix(page_ctm)));

        int red = (rgb >> 16) & 0xFF;
        int green = (rgb >> 8) & 0xFF;
        int blue = rgb & 0xFF;
        char line[256];
        content = fz_new_buffer(ctx, 1024);
        snprintf(line, sizeof(line), "q %.6f %.6f %.6f %.6f %.6f %.6f cm %.4f %.4f %.4f rg\n",
                 user.a, user.b, user.c, user.d, user.e, user.f, red / 255.0, green / 255.0, blue / 255.0);
        fz_append_string(ctx, content, line);
        size_t at = 0;
        for (s = 0; s < shape_count; s++) {
            for (i = 0; i < sizes[s]; i++, at++) {
                snprintf(line, sizeof(line), "%.5f %.5f %s\n", coords[2 * at], coords[2 * at + 1], i == 0 ? "m" : "l");
                fz_append_string(ctx, content, line);
            }
            fz_append_string(ctx, content, "h f\n");
        }
        fz_append_string(ctx, content, "Q\n");
        // The stream is read as text by append_content, so it ends with the zero byte fz_terminate_buffer adds.
        fz_terminate_buffer(ctx, content);
        unsigned char *data = NULL;
        fz_buffer_storage(ctx, content, &data);
        append_content(ctx, doc, page, (const char *)data);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, content);
    }
    fz_catch(ctx) {
        editor_remember(e);
        result = -1;
    }
    free(coords);
    free(sizes);
    return result;
}

// Writes the document to `destination`. An incremental save appends the changes to the file the editor was opened from, so
// `destination` must be that same path. A full save writes a new file. Returns 0, or a negative number.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEditor_save(
    JNIEnv *env, jclass clazz, jlong handle, jstring destination, jboolean incremental) {
    (void)clazz;
    PdfEditor *e = (PdfEditor *)(intptr_t)handle;
    if (e == NULL || e->doc == NULL) return -1;
    char *target = os_utf8_of(env, destination);
    if (target == NULL) {
        editor_fail(e, "the destination cannot be read");
        return -1;
    }
    int result = 0;
    if (incremental && (e->path == NULL || strcmp(target, e->path) != 0)) {
        editor_fail(e, "an incremental save must go to the file the document was opened from");
        result = -1;
    } else {
        pdf_write_options options = pdf_default_write_options;
        options.do_incremental = incremental ? 1 : 0;
        fz_try(e->ctx) {
            pdf_save_document(e->ctx, e->doc, target, &options);
            // A later incremental save of this open document must append after this one, not cut it off (incremental_save.h).
            if (incremental) os_after_incremental_save(e->ctx, e->doc);
        }
        fz_catch(e->ctx) {
            editor_remember(e);
            result = -1;
        }
    }
    free(target);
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

// The sanitize filter asks, for each image a page draws, whether to keep it. An image whose name is listed is not returned, so no `Do`
// draws it; every other image is handed back. The filter does not own [image]: the interpreter that loaded it drops it afterwards, so it
// is never released here (pdf-op-filter.c, pdf_filter_Do_image). An inline image is the exception on the way back: the filter drops
// what it is given for one (pdf_filter_BI), so an inline image is returned with a reference of its own.
static fz_image *os_drop_listed_image(fz_context *ctx, void *opaque, fz_matrix ctm, const char *name, fz_image *image, fz_rect scissor) {
    (void)ctm;
    (void)scissor;
    OsRemovalSet *set = (OsRemovalSet *)opaque;
    if (name == NULL) return image;
    if (strcmp(name, "<inline>") == 0) return fz_keep_image(ctx, image);
    for (int i = 0; i < set->count; i++) {
        if (strcmp(set->names[i], name) == 0) return NULL;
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
    // Each name is copied out and its local reference dropped at once, so a long list cannot fill the local reference table.
    char **texts = (char **)calloc((size_t)count, sizeof(char *));
    int result = 0;
    if (texts == NULL) {
        set_error(s, "out of memory removing images");
        result = OS_FAILED;
    } else {
        for (jsize i = 0; i < count; i++) {
            jstring ref = (jstring)(*env)->GetObjectArrayElement(env, names, i);
            texts[i] = ref != NULL ? os_utf8_of(env, ref) : NULL;
            if (ref != NULL) (*env)->DeleteLocalRef(env, ref);
            if (texts[i] == NULL) {
                set_error(s, "out of memory removing images");
                result = OS_FAILED;
                break;
            }
        }
    }
    if (result == 0) {
        OsRemovalSet set = {(int)count, (const char **)texts};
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
                // Each copy goes onto its owner as soon as it is made, so nothing leaks if a later step throws.
                pdf_dict_put_drop(ctx, pageobj, PDF_NAME(Resources), pdf_copy_dict(ctx, inherited));
                pdf_obj *res = pdf_dict_get(ctx, pageobj, PDF_NAME(Resources));
                pdf_obj *entry = resolve_or_null(ctx, pdf_dict_gets(ctx, res, "XObject"));
                if (entry != NULL && pdf_is_dict(ctx, entry)) {
                    pdf_dict_puts_drop(ctx, res, "XObject", pdf_copy_dict(ctx, entry));
                    pdf_obj *xobjects = pdf_dict_gets(ctx, res, "XObject");
                    for (jsize i = 0; i < count; i++) pdf_dict_dels(ctx, xobjects, texts[i]);
                }
            }
        }
        fz_catch(ctx) {
            remember(s);
            result = OS_FAILED;
        }
    }
    for (jsize i = 0; texts != NULL && i < count; i++) free(texts[i]);
    free(texts);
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
    char *path = os_utf8_of(env, destination);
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
    free(path);
    return result;
}

// The resource name image [index] of the last list has on its page; empty for an image inside a form.
JNIEXPORT jstring JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfEdit_imageName(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    EditSession *s = session_of(handle);
    const char *name = (index >= 0 && index < s->image_count && s->image_names[index] != NULL) ? s->image_names[index] : "";
    return os_jstring_of(env, name);  // a PDF name is bytes; see pageImageNames
}
