// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The document tools (M4 phase 4.4): optional content layers, embedded files, and the facts the document inspector and the
// active-content banner read (FR-VWR-013, FR-VWR-014, FR-VWR-017, FR-VWR-018).
//
// They walk the PDF's object graph, so they say nothing for a document that is not a PDF: each returns an empty answer there.
// The object scan loads every object once and is run on demand (when the inspector or the banner asks), never while a page is
// drawn. Errors are not reported from here: a damaged object counts for nothing and the scan goes on, because a PDF MuPDF can
// open must still be inspectable.

#include <jni.h>

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"
#include "mupdf_reader.h"

#define OS_NAME_BUFFER 256
#define OS_SUBTYPE_BUFFER 32
#define OS_MAX_FONTS 512
#define OS_XMP_DIGIT_WINDOW 40

// The PDF view of the document, or NULL when the file is not a PDF.
static pdf_document *pdf_doc_of(PdfReader *r) {
    return pdf_document_from_fz_document(r->ctx, r->doc);
}

static jobject tools_box_int(JNIEnv *env, int value) {
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jmethodID valueOf = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jobject boxed = (*env)->CallStaticObjectMethod(env, integer_class, valueOf, (jint)value);
    (*env)->DeleteLocalRef(env, integer_class);
    return boxed;
}

static jobject tools_box_bool(JNIEnv *env, int value) {
    jclass boolean_class = (*env)->FindClass(env, "java/lang/Boolean");
    jmethodID valueOf = (*env)->GetStaticMethodID(env, boolean_class, "valueOf", "(Z)Ljava/lang/Boolean;");
    jobject boxed = (*env)->CallStaticObjectMethod(env, boolean_class, valueOf, value ? JNI_TRUE : JNI_FALSE);
    (*env)->DeleteLocalRef(env, boolean_class);
    return boxed;
}

// Stores `value` in `out` at `index` and releases the local reference to it, as the reader does for its arrays.
static void tools_set(JNIEnv *env, jobjectArray out, int index, jobject value) {
    (*env)->SetObjectArrayElement(env, out, index, value);
    if (value != NULL) (*env)->DeleteLocalRef(env, value);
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

// The EmbeddedFiles name tree flattened into one dictionary, or NULL when the document has none. The caller drops it.
static pdf_obj *embedded_files(fz_context *ctx, pdf_document *doc) {
    pdf_obj *tree = NULL;
    fz_var(tree);
    fz_try(ctx) {
        tree = pdf_load_name_tree(ctx, doc, PDF_NAME(EmbeddedFiles));
    }
    fz_catch(ctx) {
        tree = NULL;
    }
    return tree;
}

// ---------------------------------------------------------------------------------------------------------------------
// Layers

// Layers (optional content groups): the name and whether each is visible, two objects a layer.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_layers(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = pdf_doc_of(r);
    int count = 0;
    fz_var(count);
    if (doc != NULL) {
        fz_try(ctx) {
            count = pdf_count_layers(ctx, doc);
        }
        fz_catch(ctx) {
            count = 0;
        }
    }
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result = (*env)->NewObjectArray(env, 2 * count, object_class, NULL);
    for (int i = 0; i < count; i++) {
        char name[OS_NAME_BUFFER];
        int enabled = 0;
        fz_var(enabled);
        name[0] = '\0';
        fz_try(ctx) {
            copy_text(name, sizeof(name), pdf_layer_name(ctx, doc, i));
            enabled = pdf_layer_is_enabled(ctx, doc, i);
        }
        fz_catch(ctx) {
            name[0] = '\0';
            enabled = 0;
        }
        tools_set(env, result, 2 * i, (*env)->NewStringUTF(env, name));
        tools_set(env, result, 2 * i + 1, tools_box_bool(env, enabled));
    }
    return result;
}

// Shows (`enabled`) or hides a layer. The caller drops its display lists, which were recorded with the old visibility.
JNIEXPORT void JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfReader_setLayerEnabled(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jboolean enabled) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    pdf_document *doc = pdf_doc_of(r);
    if (doc == NULL) return;
    fz_try(r->ctx) {
        pdf_enable_layer(r->ctx, doc, index, enabled ? 1 : 0);
    }
    fz_catch(r->ctx) {
        // An index out of range is refused by MuPDF; the layer keeps its state.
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
                copy_text(name, sizeof(name), pdf_to_text_string(ctx, pdf_dict_get_key(ctx, tree, i)));
            }
            copy_text(mime, sizeof(mime), params.mimetype);
            size = params.size;
        }
        fz_catch(ctx) {
            name[0] = '\0';
            mime[0] = '\0';
            size = -1;
        }
        tools_set(env, result, 3 * i, (*env)->NewStringUTF(env, name));
        tools_set(env, result, 3 * i + 1, (*env)->NewStringUTF(env, mime));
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
        tools_set(env, result, 3 * i, (*env)->NewStringUTF(env, list[i].name));
        tools_set(env, result, 3 * i + 1, (*env)->NewStringUTF(env, list[i].subtype));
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
        out[0] = '\0';
    }
}

static void put_text(JNIEnv *env, jobjectArray out, int *at, const char *key, const char *value) {
    tools_set(env, out, *at, (*env)->NewStringUTF(env, key));
    tools_set(env, out, *at + 1, (*env)->NewStringUTF(env, value));
    *at += 2;
}

static void put_int(JNIEnv *env, jobjectArray out, int *at, const char *key, int value) {
    tools_set(env, out, *at, (*env)->NewStringUTF(env, key));
    tools_set(env, out, *at + 1, tools_box_int(env, value));
    *at += 2;
}

static void put_bool(JNIEnv *env, jobjectArray out, int *at, const char *key, int value) {
    tools_set(env, out, *at, (*env)->NewStringUTF(env, key));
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
