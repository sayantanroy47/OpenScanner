// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The document tools (M4 phase 4.4): optional content layers, embedded files, and the facts the document inspector and the
// active-content banner read (FR-VWR-013, FR-VWR-014, FR-VWR-017, FR-VWR-018).
//
// They walk the PDF's object graph, so they say nothing for a document that is not a PDF: each returns an empty answer there.
// The object scan loads every object once and is run on demand (when the inspector or the banner asks), never while a page is
// drawn. Errors are not returned from here: a damaged object counts for nothing and the scan goes on, because a PDF MuPDF can
// open must still be inspectable. Each caught error is still reported (fz_report_error), which logs it and marks it handled;
// an error left unhandled would be logged as "UNHANDLED EXCEPTION" with the wrong message at the next throw.

#include <jni.h>

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"
#include "mupdf_reader.h"

#include "incremental_save.h"
#include "jni_text.h"

#define OS_NAME_BUFFER 256
#define OS_SUBTYPE_BUFFER 32
#define OS_MAX_FONTS 512
#define OS_XMP_DIGIT_WINDOW 40

// The PDF view of the document, or NULL when the file is not a PDF.
static pdf_document *pdf_doc_of(PdfReader *r) {
    return pdf_document_from_fz_document(r->ctx, r->doc);
}

// Out of Java memory, a JNI call has left an exception pending; no further JNI call may be made until the caller returns, so
// the helpers below make none then (DeleteLocalRef excepted, which is allowed).
static int tools_failed(JNIEnv *env) {
    return (*env)->ExceptionCheck(env) == JNI_TRUE;
}

static jobject tools_box_int(JNIEnv *env, int value) {
    if (tools_failed(env)) return NULL;
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jmethodID valueOf = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jobject boxed = (*env)->CallStaticObjectMethod(env, integer_class, valueOf, (jint)value);
    (*env)->DeleteLocalRef(env, integer_class);
    return boxed;
}

static jobject tools_box_bool(JNIEnv *env, int value) {
    if (tools_failed(env)) return NULL;
    jclass boolean_class = (*env)->FindClass(env, "java/lang/Boolean");
    jmethodID valueOf = (*env)->GetStaticMethodID(env, boolean_class, "valueOf", "(Z)Ljava/lang/Boolean;");
    jobject boxed = (*env)->CallStaticObjectMethod(env, boolean_class, valueOf, value ? JNI_TRUE : JNI_FALSE);
    (*env)->DeleteLocalRef(env, boolean_class);
    return boxed;
}

// Stores `value` in `out` at `index` and releases the local reference to it, as the reader does for its arrays.
static void tools_set(JNIEnv *env, jobjectArray out, int index, jobject value) {
    if (out != NULL && !tools_failed(env)) (*env)->SetObjectArrayElement(env, out, index, value);
    if (value != NULL) (*env)->DeleteLocalRef(env, value);
}

// MuPDF's text (standard UTF-8, or a name's raw bytes) as a Java string, through UTF-16 (see jni_text.h).
static jstring tools_text(JNIEnv *env, const char *text) {
    return tools_failed(env) ? NULL : os_jstring_of(env, text);
}

// Copies `text` into `out`, truncated to fit; an absent string leaves `out` empty.
static void copy_text(char *out, size_t size, const char *text) {
    if (text == NULL) {
        out[0] = '\0';
        return;
    }
    strncpy(out, text, size - 1);
    out[size - 1] = '\0';
}

// A name object's text into `out`; anything that is not a name leaves `out` empty.
static void name_text(fz_context *ctx, pdf_obj *obj, char *out, size_t size) {
    if (obj == NULL || !pdf_is_name(ctx, obj)) {
        out[0] = '\0';
        return;
    }
    copy_text(out, size, pdf_to_name(ctx, obj));
}

// The value of `key` in `dict`, with an indirect reference resolved. NULL when there is no such key or `dict` is not a
// dictionary. It may throw on a damaged reference, so callers run it inside fz_try.
static pdf_obj *dict_value(fz_context *ctx, pdf_obj *dict, const char *key) {
    if (dict == NULL || !pdf_is_dict(ctx, dict)) return NULL;
    pdf_obj *value = pdf_dict_gets(ctx, dict, key);
    if (value == NULL) return NULL;
    return pdf_resolve_indirect(ctx, value);
}

static int name_equals(fz_context *ctx, pdf_obj *obj, const char *name) {
    return obj != NULL && pdf_is_name(ctx, obj) && strcmp(pdf_to_name(ctx, obj), name) == 0;
}

// A name tree key as text: keys are names in a flattened dictionary, and strings in a tree as the file wrote them.
static const char *key_text(fz_context *ctx, pdf_obj *key) {
    return pdf_is_name(ctx, key) ? pdf_to_name(ctx, key) : pdf_to_text_string(ctx, key);
}

// The EmbeddedFiles name tree flattened into one dictionary, or NULL when the document has none. The caller drops it.
static pdf_obj *embedded_files(fz_context *ctx, pdf_document *doc) {
    pdf_obj *tree = NULL;
    fz_var(tree);
    fz_try(ctx) {
        tree = pdf_load_name_tree(ctx, doc, PDF_NAME(EmbeddedFiles));
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        tree = NULL;
    }
    return tree;
}

// ---------------------------------------------------------------------------------------------------------------------
// Layers

// How deep a /Order array may nest, and how many of its entries are visited in all: an /Order that names itself (a damaged file)
// would otherwise be walked again at every level.
#define OS_MAX_LAYER_ORDER_DEPTH 32
#define OS_MAX_LAYER_ORDER_VISITS 10000

// MuPDF keeps a document's layers sorted by object number, largest first (pdf_read_ocg in MuPDF 1.28.5), not in the order the
// document lists them, so its layer i is the OCG with i larger object numbers in /OCGs. -1 when [ocg] is not in /OCGs.
static int layer_rank(fz_context *ctx, pdf_obj *ocgs, pdf_obj *ocg) {
    int n = pdf_to_num(ctx, ocg);
    int len = pdf_array_len(ctx, ocgs);
    int rank = 0;
    int found = 0;
    if (n <= 0) return -1;
    for (int i = 0; i < len; i++) {
        int m = pdf_to_num(ctx, pdf_array_get(ctx, ocgs, i));
        if (m > n) rank++;
        else if (m == n) found = 1;
    }
    return found ? rank : -1;
}

// Adds the layers [order] names (nested arrays flattened, labels skipped) to [out], each once, in the order it names them.
static void layer_order_walk(fz_context *ctx, pdf_obj *ocgs, pdf_obj *order, int depth, int *out, int count, int *filled,
                             unsigned char *seen, int *budget) {
    int len = pdf_array_len(ctx, order);
    if (depth > OS_MAX_LAYER_ORDER_DEPTH) return;
    for (int i = 0; i < len && *filled < count && *budget > 0; i++) {
        pdf_obj *item = pdf_array_get(ctx, order, i);
        *budget -= 1;
        if (pdf_is_array(ctx, item)) {
            layer_order_walk(ctx, ocgs, item, depth + 1, out, count, filled, seen, budget);
            continue;
        }
        int rank = layer_rank(ctx, ocgs, item);
        if (rank < 0 || rank >= count || seen[rank]) continue;
        seen[rank] = 1;
        out[(*filled)++] = rank;
    }
}

// MuPDF's layer indexes in the order a reader shows the layers: the order the default configuration's /Order gives them in,
// then any layer it leaves out in /OCGs order (DU1: the list came out by object number, last made first, so a file's
// "Notes, Watermark" read "Watermark, Notes"). [out] has [count] = pdf_count_layers entries. The layer list and the visibility
// switch both use it, so the index the app holds is the shown position. Throws as MuPDF does.
static void layer_display_order(fz_context *ctx, pdf_document *doc, int *out, int count) {
    unsigned char *seen = NULL;
    int filled = 0;
    fz_var(seen);
    if (count <= 0) return;
    fz_try(ctx) {
        seen = (unsigned char *)fz_calloc(ctx, (size_t)count, 1);
        pdf_obj *props = pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/OCProperties");
        pdf_obj *ocgs = pdf_dict_get(ctx, props, PDF_NAME(OCGs));
        // The rank rule holds only for MuPDF's own list, which is /OCGs entry for entry.
        if (pdf_array_len(ctx, ocgs) == count) {
            int budget = OS_MAX_LAYER_ORDER_VISITS;
            layer_order_walk(ctx, ocgs, pdf_dict_getp(ctx, props, "D/Order"), 0, out, count, &filled, seen, &budget);
            for (int i = 0; i < count && filled < count; i++) {
                int rank = layer_rank(ctx, ocgs, pdf_array_get(ctx, ocgs, i));
                if (rank < 0 || rank >= count || seen[rank]) continue;
                seen[rank] = 1;
                out[filled++] = rank;
            }
        }
        // Whatever is still missing (an OCG listed twice, or a list that is not /OCGs) keeps MuPDF's own order.
        for (int rank = 0; rank < count && filled < count; rank++) {
            if (!seen[rank]) out[filled++] = rank;
        }
    }
    fz_always(ctx) {
        fz_free(ctx, seen);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// Layers (optional content groups): the name and whether each is visible, two objects a layer, in the order a reader shows them
// (layer_display_order); setLayerEnabled takes the same positions.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_layers(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    int count = 0;
    int *order = NULL;
    fz_var(count);
    fz_var(order);
    if (doc != NULL) {
        fz_try(ctx) {
            count = pdf_count_layers(ctx, doc);
            if (count > 0) {
                order = (int *)fz_malloc(ctx, sizeof(int) * (size_t)count);
                layer_display_order(ctx, doc, order, count);
            }
        }
        fz_catch(ctx) {
            fz_report_error(ctx);
            fz_free(ctx, order);
            order = NULL;
            count = 0;
        }
    }
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result = (*env)->NewObjectArray(env, 2 * count, object_class, NULL);
    for (int i = 0; i < count; i++) {
        char name[OS_NAME_BUFFER];
        int enabled = 0;
        int layer = order[i];
        fz_var(enabled);
        name[0] = '\0';
        fz_try(ctx) {
            copy_text(name, sizeof(name), pdf_layer_name(ctx, doc, layer));
            enabled = pdf_layer_is_enabled(ctx, doc, layer);
        }
        fz_catch(ctx) {
            fz_report_error(ctx);
            name[0] = '\0';
            enabled = 0;
        }
        tools_set(env, result, 2 * i, tools_text(env, name));
        tools_set(env, result, 2 * i + 1, tools_box_bool(env, enabled));
    }
    fz_free(ctx, order);
    return result;
}

// Shows (`enabled`) or hides the layer at position `index` of the layers list (layer_display_order). The caller drops its
// display lists, which were recorded with the old visibility.
JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_setLayerEnabled(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jboolean enabled) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    pdf_document *doc = pdf_doc_of(r);
    int *order = NULL;
    if (doc == NULL) return;
    fz_var(order);
    fz_try(r->ctx) {
        int count = pdf_count_layers(r->ctx, doc);
        if (index >= 0 && index < count) {
            order = (int *)fz_malloc(r->ctx, sizeof(int) * (size_t)count);
            layer_display_order(r->ctx, doc, order, count);
            pdf_enable_layer(r->ctx, doc, order[index], enabled ? 1 : 0);
        }
    }
    fz_always(r->ctx) {
        fz_free(r->ctx, order);
    }
    fz_catch(r->ctx) {
        // An index out of range is refused by MuPDF; the layer keeps its state.
        fz_report_error(r->ctx);
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Embedded files

// Embedded files: the file name, its MIME type and its size (-1 when unknown), three objects a file.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_attachments(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    pdf_obj *tree = doc != NULL ? embedded_files(ctx, doc) : NULL;
    int count = tree != NULL ? pdf_dict_len(ctx, tree) : 0;
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result = (*env)->NewObjectArray(env, 3 * count, object_class, NULL);
    for (int i = 0; i < count; i++) {
        char name[OS_NAME_BUFFER];
        char mime[OS_NAME_BUFFER];
        int size = -1;
        fz_var(size);
        name[0] = '\0';
        mime[0] = '\0';
        fz_try(ctx) {
            pdf_filespec_params params;
            memset(&params, 0, sizeof(params));
            pdf_get_filespec_params(ctx, pdf_dict_get_val(ctx, tree, i), &params);
            if (params.filename != NULL) {
                copy_text(name, sizeof(name), params.filename);
            } else {
                // The flattened tree's keys are names, which pdf_to_text_string reads as empty.
                copy_text(name, sizeof(name), key_text(ctx, pdf_dict_get_key(ctx, tree, i)));
            }
            copy_text(mime, sizeof(mime), params.mimetype);
            size = params.size;
        }
        fz_catch(ctx) {
            fz_report_error(ctx);
            name[0] = '\0';
            mime[0] = '\0';
            size = -1;
        }
        tools_set(env, result, 3 * i, tools_text(env, name));
        tools_set(env, result, 3 * i + 1, tools_text(env, mime));
        tools_set(env, result, 3 * i + 2, tools_box_int(env, size));
    }
    if (tree != NULL) pdf_drop_obj(ctx, tree);
    return result;
}

// The bytes of embedded file `index` (the order [attachments] lists them in), or null when it cannot be read.
JNIEXPORT jbyteArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_attachmentBytes(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    pdf_obj *tree = doc != NULL ? embedded_files(ctx, doc) : NULL;
    if (tree == NULL) return NULL;
    jbyteArray result = NULL;
    fz_buffer *contents = NULL;
    fz_var(contents);
    fz_var(result);
    fz_try(ctx) {
        if (index >= 0 && index < pdf_dict_len(ctx, tree)) {
            contents = pdf_load_embedded_file_contents(ctx, pdf_dict_get_val(ctx, tree, index));
            unsigned char *data = NULL;
            size_t length = contents != NULL ? fz_buffer_storage(ctx, contents, &data) : 0;
            if (length > (size_t)INT32_MAX) fz_throw(ctx, FZ_ERROR_LIMIT, "the attachment is too large for one array");
            result = (*env)->NewByteArray(env, (jsize)length);
            if (result != NULL && length > 0) {
                (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (const jbyte *)data);
            }
        }
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, contents);
        pdf_drop_obj(ctx, tree);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        result = NULL;
    }
    return result;
}

// ---------------------------------------------------------------------------------------------------------------------
// The object scan

typedef struct {
    int objects;
    int javascript;
    int launch;
    int uri;
    int submit;
    int additional;
    int fonts;
    int embedded_fonts;
    int images;
    int embedded_files;
    int widgets;
} ScanCounts;

typedef struct {
    int pdf_a;
    int pdf_ua;
    int has_form;
    int has_open_action;
    int open_action_script;
} CatalogFacts;

typedef struct {
    char name[OS_NAME_BUFFER];
    char subtype[OS_SUBTYPE_BUFFER];
    int embedded;
} FontRecord;

typedef struct {
    FontRecord *list;
    int filled;
} FontState;

// Whether a font dictionary's font program is embedded. A composite (Type0) font keeps its descriptor on its descendant.
static int font_is_embedded(fz_context *ctx, pdf_obj *font) {
    pdf_obj *subtype = dict_value(ctx, font, "Subtype");
    pdf_obj *descriptor = NULL;
    if (name_equals(ctx, subtype, "Type0")) {
        pdf_obj *descendants = dict_value(ctx, font, "DescendantFonts");
        if (descendants != NULL && pdf_is_array(ctx, descendants) && pdf_array_len(ctx, descendants) > 0) {
            descriptor = dict_value(ctx, pdf_array_get(ctx, descendants, 0), "FontDescriptor");
        }
    } else {
        descriptor = dict_value(ctx, font, "FontDescriptor");
    }
    if (descriptor == NULL) return 0;
    return dict_value(ctx, descriptor, "FontFile") != NULL
        || dict_value(ctx, descriptor, "FontFile2") != NULL
        || dict_value(ctx, descriptor, "FontFile3") != NULL;
}

// Counts what one object is: an action, a font, an image, an embedded file or a form widget.
static void count_object(fz_context *ctx, pdf_obj *obj, ScanCounts *counts) {
    if (obj == NULL || !pdf_is_dict(ctx, obj)) return;
    pdf_obj *action = dict_value(ctx, obj, "S");
    pdf_obj *type = dict_value(ctx, obj, "Type");
    pdf_obj *subtype = dict_value(ctx, obj, "Subtype");
    if (name_equals(ctx, action, "JavaScript") || dict_value(ctx, obj, "JS") != NULL) {
        counts->javascript++;
    } else if (name_equals(ctx, action, "Launch")) {
        counts->launch++;
    } else if (name_equals(ctx, action, "URI")) {
        counts->uri++;
    } else if (name_equals(ctx, action, "SubmitForm")) {
        counts->submit++;
    }
    if (dict_value(ctx, obj, "AA") != NULL) counts->additional++;
    if (name_equals(ctx, type, "Font")) {
        counts->fonts++;
        if (font_is_embedded(ctx, obj)) counts->embedded_fonts++;
    }
    if (name_equals(ctx, subtype, "Image")) counts->images++;
    if (name_equals(ctx, type, "EmbeddedFile")) counts->embedded_files++;
    if (name_equals(ctx, subtype, "Widget")) counts->widgets++;
}

// Records a font dictionary in `list` while there is room for it.
static void collect_font(fz_context *ctx, pdf_obj *obj, FontRecord *list, int *filled) {
    if (*filled >= OS_MAX_FONTS || obj == NULL || !pdf_is_dict(ctx, obj)) return;
    if (!name_equals(ctx, dict_value(ctx, obj, "Type"), "Font")) return;
    FontRecord *record = &list[*filled];
    name_text(ctx, dict_value(ctx, obj, "BaseFont"), record->name, sizeof(record->name));
    name_text(ctx, dict_value(ctx, obj, "Subtype"), record->subtype, sizeof(record->subtype));
    record->embedded = font_is_embedded(ctx, obj);
    *filled += 1;
}

// Loads object `num` and hands it to `visit`. A damaged object is skipped: the scan goes on.
typedef void (*ObjectVisitor)(fz_context *ctx, pdf_obj *obj, void *state);

static void visit_object(fz_context *ctx, pdf_document *doc, int num, ObjectVisitor visit, void *state) {
    pdf_obj *obj = NULL;
    fz_var(obj);
    fz_try(ctx) {
        obj = pdf_load_object(ctx, doc, num);
        visit(ctx, obj, state);
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, obj);
    }
    fz_catch(ctx) {
        // A damaged object counts for nothing.
        fz_report_error(ctx);
    }
}

static void visit_count(fz_context *ctx, pdf_obj *obj, void *state) {
    count_object(ctx, obj, (ScanCounts *)state);
}

static void visit_font(fz_context *ctx, pdf_obj *obj, void *state) {
    FontState *fonts = (FontState *)state;
    collect_font(ctx, obj, fonts->list, &fonts->filled);
}

// The number of objects in the document, or 0 when the xref cannot be read.
static int object_total(fz_context *ctx, pdf_document *doc) {
    int total = 0;
    fz_var(total);
    fz_try(ctx) {
        total = pdf_count_objects(ctx, doc);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        total = 0;
    }
    return total;
}

static void scan_objects(fz_context *ctx, pdf_document *doc, ObjectVisitor visit, void *state, int total) {
    for (int num = 1; num < total; num++) {
        visit_object(ctx, doc, num, visit, state);
    }
}

// The conformance part the XMP metadata names under `marker` (`pdfaid:part` or `pdfuaid:part`), or 0 when it names none.
static int xmp_part(fz_context *ctx, pdf_obj *root, const char *marker) {
    // The stream is loaded through its indirect reference: a direct object has no number to load it by.
    pdf_obj *reference = pdf_dict_gets(ctx, root, "Metadata");
    if (reference == NULL || !pdf_is_indirect(ctx, reference)) return 0;
    fz_buffer *xmp = NULL;
    int part = 0;
    fz_var(xmp);
    fz_var(part);
    fz_try(ctx) {
        xmp = pdf_load_stream(ctx, reference);
        unsigned char *data = NULL;
        size_t length = fz_buffer_storage(ctx, xmp, &data);
        size_t n = strlen(marker);
        for (size_t i = 0; i + n <= length; i++) {
            if (memcmp(data + i, marker, n) != 0) continue;
            for (size_t j = i + n; j < length && j < i + n + OS_XMP_DIGIT_WINDOW; j++) {
                if (data[j] >= '1' && data[j] <= '9') {
                    part = data[j] - '0';
                    break;
                }
            }
            break;
        }
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, xmp);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        part = 0;
    }
    return part;
}

// Reads the catalog: the open action, the form, and the PDF/A and PDF/UA claims made in the XMP metadata.
static void read_catalog(fz_context *ctx, pdf_document *doc, CatalogFacts *facts) {
    fz_try(ctx) {
        pdf_obj *root = dict_value(ctx, pdf_trailer(ctx, doc), "Root");
        if (root != NULL) {
            pdf_obj *open = dict_value(ctx, root, "OpenAction");
            pdf_obj *fields = dict_value(ctx, dict_value(ctx, root, "AcroForm"), "Fields");
            facts->has_open_action = open != NULL;
            facts->open_action_script = dict_value(ctx, open, "JS") != NULL
                || name_equals(ctx, dict_value(ctx, open, "S"), "JavaScript");
            facts->has_form = fields != NULL && pdf_is_array(ctx, fields) && pdf_array_len(ctx, fields) > 0;
            facts->pdf_a = xmp_part(ctx, root, "pdfaid:part");
            facts->pdf_ua = xmp_part(ctx, root, "pdfuaid:part");
        }
    }
    fz_catch(ctx) {
        // A damaged catalog leaves the facts it could not read at zero.
        fz_report_error(ctx);
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Fonts

// Every font dictionary in the file, in object order: the base name, the subtype and whether the font program is embedded.
// Three objects a font. Capped at OS_MAX_FONTS; a document with more fonts than that is listed up to the cap.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_fonts(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    FontRecord *list = (FontRecord *)calloc(OS_MAX_FONTS, sizeof(FontRecord));
    int filled = 0;
    if (doc != NULL && list != NULL) {
        FontState state = {list, 0};
        scan_objects(ctx, doc, visit_font, &state, object_total(ctx, doc));
        filled = state.filled;
    }
    jobjectArray result = (*env)->NewObjectArray(env, 3 * filled, object_class, NULL);
    for (int i = 0; i < filled; i++) {
        tools_set(env, result, 3 * i, tools_text(env, list[i].name));
        tools_set(env, result, 3 * i + 1, tools_text(env, list[i].subtype));
        tools_set(env, result, 3 * i + 2, tools_box_bool(env, list[i].embedded));
    }
    free(list);
    return result;
}

// ---------------------------------------------------------------------------------------------------------------------
// The inspector's facts

static void metadata_text(fz_context *ctx, fz_document *doc, const char *key, char *out, size_t size) {
    out[0] = '\0';
    fz_try(ctx) {
        fz_lookup_metadata(ctx, doc, key, out, size);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        out[0] = '\0';
    }
}

static void put_text(JNIEnv *env, jobjectArray out, int *at, const char *key, const char *value) {
    tools_set(env, out, *at, tools_text(env, key));
    tools_set(env, out, *at + 1, tools_text(env, value));
    *at += 2;
}

static void put_int(JNIEnv *env, jobjectArray out, int *at, const char *key, int value) {
    tools_set(env, out, *at, tools_text(env, key));
    tools_set(env, out, *at + 1, tools_box_int(env, value));
    *at += 2;
}

static void put_bool(JNIEnv *env, jobjectArray out, int *at, const char *key, int value) {
    tools_set(env, out, *at, tools_text(env, key));
    tools_set(env, out, *at + 1, tools_box_bool(env, value));
    *at += 2;
}

// The inspector's facts as key and value pairs (String, Integer or Boolean values). Kotlin reads them by key, so the order
// is not part of the contract. Thirty-two pairs.
#define OS_INSPECTION_PAIRS 32

JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_inspection(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_document *document = r->doc;
    pdf_document *doc = pdf_doc_of(r);
    char text[OS_NAME_BUFFER];
    ScanCounts counts;
    CatalogFacts facts;
    memset(&counts, 0, sizeof(counts));
    memset(&facts, 0, sizeof(facts));
    if (doc != NULL) {
        int total = object_total(ctx, doc);
        counts.objects = total;
        scan_objects(ctx, doc, visit_count, &counts, total);
        read_catalog(ctx, doc, &facts);
    }
    int canPrint = 0, canCopy = 0, canEdit = 0, canAnnotate = 0, canForms = 0, canAssemble = 0;
    if (document != NULL) {
        canPrint = fz_has_permission(ctx, document, FZ_PERMISSION_PRINT);
        canCopy = fz_has_permission(ctx, document, FZ_PERMISSION_COPY);
        canEdit = fz_has_permission(ctx, document, FZ_PERMISSION_EDIT);
        canAnnotate = fz_has_permission(ctx, document, FZ_PERMISSION_ANNOTATE);
        canForms = fz_has_permission(ctx, document, FZ_PERMISSION_FORM);
        canAssemble = fz_has_permission(ctx, document, FZ_PERMISSION_ASSEMBLE);
    }
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result = (*env)->NewObjectArray(env, 2 * OS_INSPECTION_PAIRS, object_class, NULL);
    int at = 0;
    metadata_text(ctx, document, "format", text, sizeof(text));
    put_text(env, result, &at, "version", text);
    metadata_text(ctx, document, "encryption", text, sizeof(text));
    put_text(env, result, &at, "encryption", text);
    metadata_text(ctx, document, "info:Producer", text, sizeof(text));
    put_text(env, result, &at, "producer", text);
    metadata_text(ctx, document, "info:Creator", text, sizeof(text));
    put_text(env, result, &at, "creator", text);
    metadata_text(ctx, document, "info:Title", text, sizeof(text));
    put_text(env, result, &at, "title", text);
    metadata_text(ctx, document, "info:Author", text, sizeof(text));
    put_text(env, result, &at, "author", text);
    metadata_text(ctx, document, "info:Subject", text, sizeof(text));
    put_text(env, result, &at, "subject", text);
    metadata_text(ctx, document, "info:Keywords", text, sizeof(text));
    put_text(env, result, &at, "keywords", text);
    metadata_text(ctx, document, "info:CreationDate", text, sizeof(text));
    put_text(env, result, &at, "creationDate", text);
    metadata_text(ctx, document, "info:ModDate", text, sizeof(text));
    put_text(env, result, &at, "modDate", text);
    put_int(env, result, &at, "pdfA", facts.pdf_a);
    put_int(env, result, &at, "pdfUa", facts.pdf_ua);
    put_bool(env, result, &at, "canPrint", canPrint);
    put_bool(env, result, &at, "canCopy", canCopy);
    put_bool(env, result, &at, "canEdit", canEdit);
    put_bool(env, result, &at, "canAnnotate", canAnnotate);
    put_bool(env, result, &at, "canFillForms", canForms);
    put_bool(env, result, &at, "canAssemble", canAssemble);
    put_int(env, result, &at, "objectCount", counts.objects);
    put_int(env, result, &at, "fontCount", counts.fonts);
    put_int(env, result, &at, "embeddedFontCount", counts.embedded_fonts);
    put_int(env, result, &at, "imageCount", counts.images);
    put_int(env, result, &at, "embeddedFileCount", counts.embedded_files);
    put_int(env, result, &at, "formFieldCount", counts.widgets);
    put_bool(env, result, &at, "hasAcroForm", facts.has_form);
    put_bool(env, result, &at, "hasOpenAction", facts.has_open_action);
    put_bool(env, result, &at, "openActionScript", facts.open_action_script);
    put_int(env, result, &at, "javascriptCount", counts.javascript);
    put_int(env, result, &at, "launchCount", counts.launch);
    put_int(env, result, &at, "uriCount", counts.uri);
    put_int(env, result, &at, "submitCount", counts.submit);
    put_int(env, result, &at, "additionalActionCount", counts.additional);
    return result;
}

// ---------------------------------------------------------------------------------------------------------------------
// Editing embedded files (FR-VWR-014) and per-page usage (FR-VWR-017).
//
// An edit is made on a copy the app owns and written with an incremental save: the copy is opened, changed in memory, and
// saved by appending the changed objects to the same file, which MuPDF does when the file it appends to is the one the
// document was read from. The Kotlin side makes the copy, snapshots the original, and replaces the file once the save is done.

#define OS_MAX_PAGE_FONTS 128
#define OS_MAX_FORM_DEPTH 4

typedef struct {
    char *key;
    pdf_obj *value;
} TreeEntry;

static int compare_tree_entries(const void *a, const void *b) {
    const TreeEntry *x = (const TreeEntry *)a;
    const TreeEntry *y = (const TreeEntry *)b;
    return strcmp(x->key, y->key);
}

static void free_tree_entries(TreeEntry *entries, int count) {
    for (int i = 0; i < count; i++) free(entries[i].key);
    free(entries);
}

// The number of embedded files the document lists; 0 when it has none or the tree cannot be read.
static int embedded_file_total(fz_context *ctx, pdf_document *doc) {
    pdf_obj *tree = NULL;
    int count = 0;
    fz_var(tree);
    fz_var(count);
    fz_try(ctx) {
        tree = embedded_files(ctx, doc);
        count = tree != NULL ? pdf_dict_len(ctx, tree) : 0;
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, tree);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        count = 0;
    }
    return count;
}

// Rewrites the EmbeddedFiles name tree as one sorted leaf: every entry but the one at index `skip` (or -1), with `add_name`
// (when not NULL) added as `add_value` in place of any entry of that name. Returns 1 when the tree was written. The order of the
// tree is what [attachments] and [attachmentBytes] index, so an index means the same entry until the next edit.
static int rewrite_embedded_files(fz_context *ctx, pdf_document *doc, int skip, const char *add_name, pdf_obj *add_value) {
    pdf_obj *flat = NULL;
    pdf_obj *tree = NULL;
    pdf_obj *names = NULL;
    TreeEntry *entries = NULL;
    int count = 0;
    int ok = 0;
    fz_var(flat);
    fz_var(tree);
    fz_var(names);
    fz_var(entries);
    fz_var(count);
    fz_var(ok);
    fz_try(ctx) {
        flat = pdf_load_name_tree(ctx, doc, PDF_NAME(EmbeddedFiles));
        int existing = flat != NULL ? pdf_dict_len(ctx, flat) : 0;
        entries = (TreeEntry *)calloc((size_t)existing + 1, sizeof(TreeEntry));
        if (entries == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (int i = 0; i < existing; i++) {
            if (i == skip) continue;
            const char *key = key_text(ctx, pdf_dict_get_key(ctx, flat, i));
            if (add_name != NULL && strcmp(key, add_name) == 0) continue;
            entries[count].key = strdup(key);
            if (entries[count].key == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
            entries[count].value = pdf_dict_get_val(ctx, flat, i);
            count++;
        }
        if (add_name != NULL) {
            entries[count].key = strdup(add_name);
            if (entries[count].key == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
            entries[count].value = add_value;
            count++;
        }
        qsort(entries, (size_t)count, sizeof(TreeEntry), compare_tree_entries);
        names = pdf_new_array(ctx, doc, 2 * count);
        for (int i = 0; i < count; i++) {
            pdf_array_push_drop(ctx, names, pdf_new_text_string(ctx, entries[i].key));
            pdf_array_push(ctx, names, entries[i].value);
        }
        tree = pdf_new_dict(ctx, doc, 2);
        // put_drop releases the array whether or not it succeeds, so it is no longer this function's to drop.
        pdf_obj *leaf = names;
        names = NULL;
        pdf_dict_put_drop(ctx, tree, PDF_NAME(Names), leaf);
        pdf_obj *catalog = pdf_resolve_indirect(ctx, pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root)));
        if (catalog == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the document has no catalog");
        pdf_obj *names_dict = pdf_resolve_indirect(ctx, pdf_dict_get(ctx, catalog, PDF_NAME(Names)));
        if (names_dict == NULL || !pdf_is_dict(ctx, names_dict)) {
            pdf_dict_put_dict(ctx, catalog, PDF_NAME(Names), 2);
            names_dict = pdf_resolve_indirect(ctx, pdf_dict_get(ctx, catalog, PDF_NAME(Names)));
        }
        if (names_dict == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the document has no name dictionary");
        // Handed over before the call, as the leaf is above: put_drop releases the tree even when it throws, and the always
        // block below then dropped it a second time (M2-012).
        pdf_obj *handed = tree;
        tree = NULL;
        pdf_dict_put_drop(ctx, names_dict, PDF_NAME(EmbeddedFiles), handed);
        ok = 1;
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, names);
        pdf_drop_obj(ctx, tree);
        pdf_drop_obj(ctx, flat);
        free_tree_entries(entries, count);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        ok = 0;
    }
    return ok;
}

// Adds an embedded file named [name] with [bytes], replacing one of the same name. True when it was added.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_addAttachment(
    JNIEnv *env, jclass clazz, jlong handle, jstring name, jstring mime, jbyteArray bytes) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    if (doc == NULL || name == NULL || bytes == NULL) return JNI_FALSE;
    // Each JNI call is made only when the one before it succeeded: after a failure an exception is pending.
    jsize length = (*env)->GetArrayLength(env, bytes);
    // Standard UTF-8, so a file name with an emoji is stored whole (see jni_text.h). os_utf8_of can also fail with no exception
    // pending (its own malloc), which the checks below treat the same way.
    char *filename = os_utf8_of(env, name);
    char *mimetype = filename != NULL && mime != NULL ? os_utf8_of(env, mime) : NULL;
    int mime_failed = filename != NULL && mime != NULL && mimetype == NULL;
    jbyte *data = filename != NULL && !mime_failed ? (*env)->GetByteArrayElements(env, bytes, NULL) : NULL;
    pdf_obj *filespec = NULL;
    fz_buffer *contents = NULL;
    int ok = 0;
    fz_var(filespec);
    fz_var(contents);
    fz_var(ok);
    if (filename != NULL && data != NULL) {
        fz_try(ctx) {
            contents = fz_new_buffer_from_copied_data(ctx, (const unsigned char *)data, (size_t)length);
            filespec = pdf_add_embedded_file(ctx, doc, filename, mimetype, contents, -1, -1, 1);
            ok = rewrite_embedded_files(ctx, doc, -1, filename, filespec);
        }
        fz_always(ctx) {
            fz_drop_buffer(ctx, contents);
            pdf_drop_obj(ctx, filespec);
        }
        fz_catch(ctx) {
            fz_report_error(ctx);
            ok = 0;
        }
    }
    if (data != NULL) (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    free(mimetype);
    free(filename);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Removes embedded file [index], in the order [attachments] lists them. True when it was removed.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_deleteAttachment(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    if (doc == NULL || index < 0 || index >= embedded_file_total(ctx, doc)) return JNI_FALSE;
    int ok = 0;
    fz_var(ok);
    fz_try(ctx) {
        ok = rewrite_embedded_files(ctx, doc, index, NULL, NULL);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        ok = 0;
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Saves the edits by appending them to [path], which must be the file this handle was opened from (the copy the caller made).
// True when the save finished. Only the changed objects are appended, so the bytes of the original are kept as they were.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_saveIncremental(
    JNIEnv *env, jclass clazz, jlong handle, jstring path) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    if (doc == NULL || path == NULL) return JNI_FALSE;
    char *file = os_utf8_of(env, path);  // standard UTF-8, as MuPDF opens it (see jni_text.h)
    int ok = 0;
    fz_var(ok);
    if (file != NULL) {
        fz_try(ctx) {
            pdf_write_options opts = pdf_default_write_options;
            opts.do_incremental = 1;
            opts.do_garbage = 0;
            opts.do_encrypt = PDF_ENCRYPT_KEEP;
            pdf_save_document(ctx, doc, file, &opts);
            os_after_incremental_save(ctx, doc);
            ok = 1;
        }
        fz_catch(ctx) {
            fz_report_error(ctx);
            ok = 0;
        }
        free(file);
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

// The fonts and images a page uses, from its resources, following form XObjects a few levels down. Object 0 is the image
// count (Integer); then three objects a font: base name, subtype and whether its program is embedded.
typedef struct {
    int images;
    FontRecord *fonts;
    int font_count;
} PageUsage;

static void collect_page_font(fz_context *ctx, pdf_obj *font, PageUsage *usage) {
    if (usage->font_count >= OS_MAX_PAGE_FONTS || font == NULL || !pdf_is_dict(ctx, font)) return;
    FontRecord *record = &usage->fonts[usage->font_count];
    name_text(ctx, dict_value(ctx, font, "BaseFont"), record->name, sizeof(record->name));
    name_text(ctx, dict_value(ctx, font, "Subtype"), record->subtype, sizeof(record->subtype));
    record->embedded = font_is_embedded(ctx, font);
    usage->font_count++;
}

static void walk_resources(fz_context *ctx, pdf_obj *resources, int depth, PageUsage *usage) {
    if (resources == NULL || !pdf_is_dict(ctx, resources) || depth > OS_MAX_FORM_DEPTH) return;
    pdf_obj *fonts = dict_value(ctx, resources, "Font");
    if (fonts != NULL && pdf_is_dict(ctx, fonts)) {
        int n = pdf_dict_len(ctx, fonts);
        for (int i = 0; i < n; i++) {
            collect_page_font(ctx, pdf_resolve_indirect(ctx, pdf_dict_get_val(ctx, fonts, i)), usage);
        }
    }
    pdf_obj *xobjects = dict_value(ctx, resources, "XObject");
    if (xobjects != NULL && pdf_is_dict(ctx, xobjects)) {
        int n = pdf_dict_len(ctx, xobjects);
        for (int i = 0; i < n; i++) {
            pdf_obj *xobject = pdf_resolve_indirect(ctx, pdf_dict_get_val(ctx, xobjects, i));
            if (name_equals(ctx, dict_value(ctx, xobject, "Subtype"), "Image")) {
                usage->images++;
            } else if (name_equals(ctx, dict_value(ctx, xobject, "Subtype"), "Form")) {
                walk_resources(ctx, dict_value(ctx, xobject, "Resources"), depth + 1, usage);
            }
        }
    }
}

JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_pageUsage(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    PageUsage usage;
    memset(&usage, 0, sizeof(usage));
    usage.fonts = (FontRecord *)calloc(OS_MAX_PAGE_FONTS, sizeof(FontRecord));
    fz_page *page = NULL;
    fz_var(page);
    fz_var(usage);
    if (doc != NULL && usage.fonts != NULL) {
        fz_try(ctx) {
            page = fz_load_page(ctx, r->doc, index);
            pdf_page *pdf = pdf_page_from_fz_page(ctx, page);
            if (pdf != NULL) walk_resources(ctx, pdf_page_resources(ctx, pdf), 0, &usage);
        }
        fz_always(ctx) {
            fz_drop_page(ctx, page);
        }
        fz_catch(ctx) {
            // A page whose resources cannot be read reports what was found before the damage.
            fz_report_error(ctx);
        }
    }
    jobjectArray result = (*env)->NewObjectArray(env, 1 + 3 * usage.font_count, object_class, NULL);
    tools_set(env, result, 0, tools_box_int(env, usage.images));
    for (int i = 0; i < usage.font_count; i++) {
        tools_set(env, result, 1 + 3 * i, tools_text(env, usage.fonts[i].name));
        tools_set(env, result, 1 + 3 * i + 1, tools_text(env, usage.fonts[i].subtype));
        tools_set(env, result, 1 + 3 * i + 2, tools_box_bool(env, usage.fonts[i].embedded));
    }
    free(usage.fonts);
    return result;
}
