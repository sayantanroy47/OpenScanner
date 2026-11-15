// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the AcroForm layer (M4 4.1, FR-FRM-001 to FR-FRM-003): the widgets of a page, filled through MuPDF's own form
// API and saved incrementally, so the bytes the file had before are still its first bytes. Values are written with
// pdf_set_annot_field_value and pdf_toggle_widget, and the page's appearance streams are regenerated before every save. Flattening
// bakes the widgets and annotations into the page content and writes a complete file.
//
// Geometry crosses the boundary in points from the page's top-left corner, as the reader's does. Widgets are addressed by the number
// of their PDF object. The scripts a field carries are returned as their source text; the Kotlin side runs the Acrobat subset of them
// (engine/pdf/forms), so no JavaScript engine is involved (MuPDF is built without one).
//
// The last two functions, newDocument and createWidget, are the test corpus's generators: a blank document, and a widget of each
// field type added to it. The field designer uses the same createWidget later.

#include <jni.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#include "jni_text.h"
#include "mupdf_reader.h"

// The values of one widget in the array `widgets` returns, in this order. The Kotlin side reads the same indices.
enum {
    FORM_ID = 0,       // Integer: the object number of the widget
    FORM_TYPE,         // Integer: the pdf_widget_type of the widget
    FORM_RECT,         // float[4]: left, top, right, bottom in page-local points
    FORM_NAME,         // byte[]: the fully qualified field name, UTF-8
    FORM_VALUE,        // byte[]: the stored value, UTF-8
    FORM_OPTIONS,      // Object[]: byte[] per choice option, its label
    FORM_EXPORTS,      // Object[]: byte[] per choice option, its export value
    FORM_SELECTED,     // Object[]: byte[] per selected choice value
    FORM_FLAGS,        // Integer: the field flags (/Ff)
    FORM_MAX_LEN,      // Integer: the maximum length of a text field, 0 for none
    FORM_TOOLTIP,      // byte[]: the tooltip (/TU), UTF-8
    FORM_SCRIPTS,      // Object[4]: byte[] or null for the keystroke, format, validate and calculate scripts, in that order
    FORM_CHECKED,      // Boolean: a check box or radio button is ticked
    FORM_ON_STATE,     // byte[]: the on-state name of a button, UTF-8
    FORM_SIGNED,       // Boolean: a signature field the form has signed
    FORM_HAS_AP,       // Boolean: the widget has a normal appearance stream
    FORM_DEFAULT,      // byte[]: the default value (/DV) of the field, UTF-8, or an empty array (added by the field designer, 4.2)
    FORM_STRIDE        // the number of values per widget
};

// The kinds of widget the generator makes. The Kotlin side passes these numbers.
enum {
    KIND_TEXT = 0,
    KIND_CHECKBOX = 1,
    KIND_RADIO = 2,
    KIND_COMBO = 3,
    KIND_LIST = 4,
    KIND_SIGNATURE = 5,
    KIND_BUTTON = 6
};

// The page a form call works on, with the origin its geometry is measured from.
typedef struct {
    pdf_document *doc;
    fz_page *page;
    pdf_page *pdf;
    fz_point origin;
} FormPage;

// Keeps the caught error's message and marks the error handled (fz_catch does not, and the next throw would log the old
// error as unhandled).
static void form_remember_error(PdfReader *r) {
    const char *message = fz_convert_error(r->ctx, NULL);
    strncpy(r->error, message ? message : "unknown error", sizeof(r->error) - 1);
    r->error[sizeof(r->error) - 1] = '\0';
}

static void form_page_open(fz_context *ctx, PdfReader *r, int index, FormPage *p) {
    fz_rect bounds;
    p->doc = pdf_document_from_fz_document(ctx, r->doc);
    if (p->doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
    p->page = fz_load_page(ctx, r->doc, index);
    p->pdf = pdf_page_from_fz_page(ctx, p->page);
    bounds = fz_bound_page(ctx, p->page);
    p->origin.x = bounds.x0;
    p->origin.y = bounds.y0;
}

static void form_page_close(fz_context *ctx, FormPage *p) {
    if (p->page != NULL) fz_drop_page(ctx, p->page);
    p->page = NULL;
    p->pdf = NULL;
    p->doc = NULL;
}

// The widget of page `p` whose object number is `id`, or NULL when the page has none.
static pdf_annot *form_find(fz_context *ctx, FormPage *p, int id) {
    pdf_annot *widget;
    for (widget = pdf_first_widget(ctx, p->pdf); widget != NULL; widget = pdf_next_widget(ctx, widget)) {
        if (pdf_to_num(ctx, pdf_annot_obj(ctx, widget)) == id) return widget;
    }
    return NULL;
}

static int form_count(fz_context *ctx, FormPage *p) {
    int count = 0;
    pdf_annot *widget;
    for (widget = pdf_first_widget(ctx, p->pdf); widget != NULL; widget = pdf_next_widget(ctx, widget)) count++;
    return count;
}

// A Java byte array holding the bytes of `text` (an empty array for NULL). The text is UTF-8; the Kotlin side decodes it.
static jbyteArray bytes_out(JNIEnv *env, const char *text) {
    size_t length = text ? strlen(text) : 0;
    jbyteArray array = (*env)->NewByteArray(env, (jsize)length);
    // Out of Java memory, the array is NULL with the exception pending; a region write to it would abort the process.
    if (array != NULL && length > 0) (*env)->SetByteArrayRegion(env, array, 0, (jsize)length, (const jbyte *)text);
    return array;
}

// The UTF-8 bytes of a Java byte array as a NUL-terminated string. Null only when memory ran out.
static char *text_in(JNIEnv *env, jbyteArray array) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    char *text = (char *)malloc((size_t)n + 1);
    if (text == NULL) return NULL;
    if (n > 0) (*env)->GetByteArrayRegion(env, array, 0, n, (jbyte *)text);
    text[n] = '\0';
    return text;
}

// The script (`AA/<key>/JS`) of a widget, or of its field when the widget has none, as a copy the caller frees. Null when there is
// none. MuPDF reads a script that is a stream or a string; a script that cannot be read is treated as absent.
static char *script_of(fz_context *ctx, pdf_obj *obj, const char *key) {
    char path[32];
    pdf_obj *holder = obj;
    int depth;
    char *copy = NULL;
    snprintf(path, sizeof(path), "AA/%s/JS", key);
    for (depth = 0; holder != NULL && depth < 16; depth++) {
        pdf_obj *js = pdf_dict_getp(ctx, holder, path);
        if (js != NULL) {
            char *text = NULL;
            fz_var(text);
            fz_try(ctx) {
                text = pdf_load_stream_or_string_as_utf8(ctx, js);
                copy = text ? strdup(text) : NULL;
            }
            fz_always(ctx) {
                fz_free(ctx, text);
            }
            fz_catch(ctx) {
                fz_report_error(ctx);
                copy = NULL;
            }
            return copy;
        }
        holder = pdf_dict_gets(ctx, holder, "Parent");
    }
    return copy;
}

// The field name of a widget as a copy the caller frees, or an empty string when the field has none.
static char *name_of(fz_context *ctx, pdf_obj *obj) {
    char *raw = NULL;
    char *copy = NULL;
    fz_var(raw);
    fz_try(ctx) {
        raw = pdf_load_field_name(ctx, obj);
        copy = strdup(raw ? raw : "");
    }
    fz_always(ctx) {
        fz_free(ctx, raw);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        copy = strdup("");
    }
    return copy ? copy : strdup("");
}

// What one widget reads as, in C memory. Freed with form_values_free.
typedef struct {
    int id;
    int type;
    int flags;
    int max_length;
    int checked;
    int signed_field;
    int has_appearance;
    float rect[4];
    char *name;
    char *value;
    char *tooltip;
    char *on_state;
    char *default_value;
    char *scripts[4];
    int noptions;
    char **labels;
    char **exports;
    int nselected;
    char **selected;
} FormValues;

static char **copy_strings(const char **items, int count) {
    char **out = (char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
    int i;
    if (out == NULL) return NULL;
    for (i = 0; items != NULL && i < count; i++) out[i] = strdup(items[i] ? items[i] : "");
    return out;
}

static void strings_free(char **items, int count) {
    int i;
    if (items == NULL) return;
    for (i = 0; i < count; i++) free(items[i]);
    free(items);
}

// The default value of a field, from its own /DV or the nearest parent's, as a copy the caller frees. Null when there is none.
static char *default_of(fz_context *ctx, pdf_obj *obj) {
    pdf_obj *holder = obj;
    int depth;
    for (depth = 0; holder != NULL && depth < 16; depth++) {
        pdf_obj *dv = pdf_dict_gets(ctx, holder, "DV");
        if (dv != NULL) {
            dv = pdf_resolve_indirect(ctx, dv);
            if (pdf_is_string(ctx, dv)) return strdup(pdf_to_text_string(ctx, dv));
            if (pdf_is_name(ctx, dv)) return strdup(pdf_to_name(ctx, dv));
            return NULL;
        }
        holder = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, holder, "Parent"));
    }
    return NULL;
}

static void form_values_free(FormValues *v) {
    int i;
    free(v->name);
    free(v->value);
    free(v->tooltip);
    free(v->on_state);
    free(v->default_value);
    for (i = 0; i < 4; i++) free(v->scripts[i]);
    strings_free(v->labels, v->noptions);
    strings_free(v->exports, v->noptions);
    strings_free(v->selected, v->nselected);
    memset(v, 0, sizeof(*v));
}

// Reads widget `widget` into `v`. Throws when MuPDF cannot read the widget's type or value.
static void form_read(fz_context *ctx, FormPage *p, pdf_annot *widget, FormValues *v) {
    pdf_obj *obj = pdf_annot_obj(ctx, widget);
    enum pdf_widget_type type = pdf_widget_type(ctx, widget);
    fz_rect bounds;
    pdf_obj *as;
    int count;
    const char *value;
    const char *on_state;

    memset(v, 0, sizeof(*v));
    v->id = pdf_to_num(ctx, obj);
    v->type = (int)type;
    v->flags = pdf_field_flags(ctx, obj);
    bounds = pdf_bound_widget(ctx, widget);
    v->rect[0] = bounds.x0 - p->origin.x;
    v->rect[1] = bounds.y0 - p->origin.y;
    v->rect[2] = bounds.x1 - p->origin.x;
    v->rect[3] = bounds.y1 - p->origin.y;
    v->name = name_of(ctx, obj);
    v->max_length = type == PDF_WIDGET_TYPE_TEXT ? pdf_text_widget_max_len(ctx, widget) : 0;
    v->has_appearance = pdf_dict_getp(ctx, obj, "AP/N") != NULL;
    v->signed_field = type == PDF_WIDGET_TYPE_SIGNATURE ? pdf_widget_is_signed(ctx, widget) != 0 : 0;

    value = type == PDF_WIDGET_TYPE_CHECKBOX || type == PDF_WIDGET_TYPE_RADIOBUTTON ? NULL : pdf_field_value(ctx, obj);
    v->value = strdup(value ? value : "");

    if (type == PDF_WIDGET_TYPE_CHECKBOX || type == PDF_WIDGET_TYPE_RADIOBUTTON) {
        as = pdf_dict_gets(ctx, obj, "AS");
        v->checked = as != NULL && pdf_is_name(ctx, as) && strcmp(pdf_to_name(ctx, as), "Off") != 0;
        on_state = NULL;
        {
            pdf_obj *name = pdf_button_field_on_state(ctx, obj);
            if (name != NULL && pdf_is_name(ctx, name)) on_state = pdf_to_name(ctx, name);
        }
        v->on_state = strdup(on_state ? on_state : "");
        if (v->checked && as != NULL && pdf_is_name(ctx, as)) {
            free(v->value);
            v->value = strdup(pdf_to_name(ctx, as));
        }
    }

    {
        pdf_obj *tu = pdf_dict_gets(ctx, obj, "TU");
        const char *tooltip = tu != NULL ? pdf_to_text_string(ctx, tu) : NULL;
        v->tooltip = strdup(tooltip ? tooltip : "");
    }

    v->default_value = default_of(ctx, obj);

    v->scripts[0] = script_of(ctx, obj, "K");
    v->scripts[1] = script_of(ctx, obj, "F");
    v->scripts[2] = script_of(ctx, obj, "V");
    v->scripts[3] = script_of(ctx, obj, "C");

    if (type == PDF_WIDGET_TYPE_COMBOBOX || type == PDF_WIDGET_TYPE_LISTBOX) {
        const char **items;
        count = pdf_choice_widget_options(ctx, widget, 0, NULL);
        items = (const char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
        if (items == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        pdf_choice_widget_options(ctx, widget, 0, items);
        v->noptions = count;
        v->labels = copy_strings(items, count);
        free(items);
        items = (const char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
        if (items == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        pdf_choice_widget_options(ctx, widget, 1, items);
        v->exports = copy_strings(items, count);
        free(items);

        count = pdf_choice_widget_value(ctx, widget, NULL);
        items = (const char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
        if (items == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        pdf_choice_widget_value(ctx, widget, items);
        v->nselected = count;
        v->selected = copy_strings(items, count);
        free(items);
        if (v->labels == NULL || v->exports == NULL || v->selected == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
    }
}

// Converts the values of one widget into the Java array's slots, starting at `base`.
static void form_store(JNIEnv *env, const FormValues *v, jobjectArray out, int base) {
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jclass boolean_class = (*env)->FindClass(env, "java/lang/Boolean");
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jmethodID int_of = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jmethodID bool_of = (*env)->GetStaticMethodID(env, boolean_class, "valueOf", "(Z)Ljava/lang/Boolean;");
    jobject value;
    jfloatArray floats;
    jobjectArray array;
    int i;

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->id);
    (*env)->SetObjectArrayElement(env, out, base + FORM_ID, value);
    (*env)->DeleteLocalRef(env, value);
    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->type);
    (*env)->SetObjectArrayElement(env, out, base + FORM_TYPE, value);
    (*env)->DeleteLocalRef(env, value);

    floats = (*env)->NewFloatArray(env, 4);
    if (floats != NULL) (*env)->SetFloatArrayRegion(env, floats, 0, 4, v->rect);
    (*env)->SetObjectArrayElement(env, out, base + FORM_RECT, floats);
    (*env)->DeleteLocalRef(env, floats);

    {
        jbyteArray name = bytes_out(env, v->name);
        (*env)->SetObjectArrayElement(env, out, base + FORM_NAME, name);
        (*env)->DeleteLocalRef(env, name);
        jbyteArray stored = bytes_out(env, v->value);
        (*env)->SetObjectArrayElement(env, out, base + FORM_VALUE, stored);
        (*env)->DeleteLocalRef(env, stored);
        jbyteArray tooltip = bytes_out(env, v->tooltip);
        (*env)->SetObjectArrayElement(env, out, base + FORM_TOOLTIP, tooltip);
        (*env)->DeleteLocalRef(env, tooltip);
        jbyteArray on_state = bytes_out(env, v->on_state);
        (*env)->SetObjectArrayElement(env, out, base + FORM_ON_STATE, on_state);
        (*env)->DeleteLocalRef(env, on_state);
    }

    array = (*env)->NewObjectArray(env, v->noptions, object_class, NULL);
    for (i = 0; i < v->noptions; i++) {
        jbyteArray label = bytes_out(env, v->labels[i]);
        (*env)->SetObjectArrayElement(env, array, i, label);
        (*env)->DeleteLocalRef(env, label);
    }
    (*env)->SetObjectArrayElement(env, out, base + FORM_OPTIONS, array);
    (*env)->DeleteLocalRef(env, array);

    array = (*env)->NewObjectArray(env, v->noptions, object_class, NULL);
    for (i = 0; i < v->noptions; i++) {
        jbyteArray export_value = bytes_out(env, v->exports[i]);
        (*env)->SetObjectArrayElement(env, array, i, export_value);
        (*env)->DeleteLocalRef(env, export_value);
    }
    (*env)->SetObjectArrayElement(env, out, base + FORM_EXPORTS, array);
    (*env)->DeleteLocalRef(env, array);

    array = (*env)->NewObjectArray(env, v->nselected, object_class, NULL);
    for (i = 0; i < v->nselected; i++) {
        jbyteArray selected = bytes_out(env, v->selected[i]);
        (*env)->SetObjectArrayElement(env, array, i, selected);
        (*env)->DeleteLocalRef(env, selected);
    }
    (*env)->SetObjectArrayElement(env, out, base + FORM_SELECTED, array);
    (*env)->DeleteLocalRef(env, array);

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->flags);
    (*env)->SetObjectArrayElement(env, out, base + FORM_FLAGS, value);
    (*env)->DeleteLocalRef(env, value);
    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->max_length);
    (*env)->SetObjectArrayElement(env, out, base + FORM_MAX_LEN, value);
    (*env)->DeleteLocalRef(env, value);

    array = (*env)->NewObjectArray(env, 4, object_class, NULL);
    for (i = 0; i < 4; i++) {
        if (v->scripts[i] != NULL) {
            jbyteArray script = bytes_out(env, v->scripts[i]);
            (*env)->SetObjectArrayElement(env, array, i, script);
            (*env)->DeleteLocalRef(env, script);
        }
    }
    (*env)->SetObjectArrayElement(env, out, base + FORM_SCRIPTS, array);
    (*env)->DeleteLocalRef(env, array);

    value = (*env)->CallStaticObjectMethod(env, boolean_class, bool_of, (jboolean)v->checked);
    (*env)->SetObjectArrayElement(env, out, base + FORM_CHECKED, value);
    (*env)->DeleteLocalRef(env, value);
    value = (*env)->CallStaticObjectMethod(env, boolean_class, bool_of, (jboolean)v->signed_field);
    (*env)->SetObjectArrayElement(env, out, base + FORM_SIGNED, value);
    (*env)->DeleteLocalRef(env, value);
    value = (*env)->CallStaticObjectMethod(env, boolean_class, bool_of, (jboolean)v->has_appearance);
    (*env)->SetObjectArrayElement(env, out, base + FORM_HAS_AP, value);
    (*env)->DeleteLocalRef(env, value);
    {
        jbyteArray default_value = bytes_out(env, v->default_value);
        (*env)->SetObjectArrayElement(env, out, base + FORM_DEFAULT, default_value);
        (*env)->DeleteLocalRef(env, default_value);
    }

    (*env)->DeleteLocalRef(env, integer_class);
    (*env)->DeleteLocalRef(env, boolean_class);
    (*env)->DeleteLocalRef(env, object_class);
}

// Copies a Java Object[] of byte arrays into C strings the caller frees. Null when memory ran out.
static char **strings_in(JNIEnv *env, jobjectArray array, int *count) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    char **out = (char **)calloc((size_t)(n > 0 ? n : 1), sizeof(char *));
    jsize i;
    *count = (int)n;
    if (out == NULL) return NULL;
    for (i = 0; i < n; i++) {
        jbyteArray item = (jbyteArray)(*env)->GetObjectArrayElement(env, array, i);
        out[i] = text_in(env, item);
        (*env)->DeleteLocalRef(env, item);
        if (out[i] == NULL) {
            strings_free(out, (int)i);
            return NULL;
        }
    }
    return out;
}

// ---------------------------------------------------------------------------------------------------------------------

// Every widget on page `index`, FORM_STRIDE values each, in the order the page lists them. A widget MuPDF cannot read leaves its
// slots null, and the Kotlin side skips it.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_widgets(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    FormValues *values = NULL;
    int count = 0;
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result;

    memset(&p, 0, sizeof(p));
    fz_var(values);
    fz_var(count);
    fz_try(ctx) {
        int i = 0;
        pdf_annot *widget;
        form_page_open(ctx, r, index, &p);
        count = form_count(ctx, &p);
        values = (FormValues *)calloc((size_t)(count > 0 ? count : 1), sizeof(FormValues));
        if (values == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (widget = pdf_first_widget(ctx, p.pdf); widget != NULL && i < count; widget = pdf_next_widget(ctx, widget)) {
            fz_try(ctx) {
                form_read(ctx, &p, widget, &values[i]);
            }
            fz_catch(ctx) {
                fz_report_error(ctx);
                form_values_free(&values[i]);
                values[i].id = 0;
            }
            i++;
        }
    }
    fz_always(ctx) {
        form_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        form_remember_error(r);
    }

    result = (*env)->NewObjectArray(env, count * FORM_STRIDE, object_class, NULL);
    {
        int i;
        for (i = 0; i < count && values != NULL; i++) {
            // A failed allocation leaves the exception pending, and no JNI call but a release may follow it (M2-004); the C
            // copies are still released.
            if (values[i].id != 0 && result != NULL && !(*env)->ExceptionCheck(env)) {
                form_store(env, &values[i], result, i * FORM_STRIDE);
            }
            form_values_free(&values[i]);
        }
    }
    free(values);
    return result;
}

// Sets the text of text widget `id` on page `index`, and regenerates its appearance. The value is stored as given: the Kotlin side
// has checked it. False when the widget is gone, MuPDF refuses, or the text uses a script the appearance cannot draw (A4e-D1); the
// reason is kept for the error message.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_setText(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jbyteArray text) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    char *value = text_in(env, text);
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *widget;
        if (value == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        form_page_open(ctx, r, index, &p);
        widget = form_find(ctx, &p, id);
        if (widget == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not on page %d", id, index);
        // Refused before anything is written: a value whose appearance cannot be drawn would show the old text in every other reader.
        if (!os_standard_font_drawable(value)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "this text uses a script the form cannot draw yet");
        ok = pdf_set_annot_field_value(ctx, p.doc, widget, value, 1) ? JNI_TRUE : JNI_FALSE;
        pdf_update_page(ctx, p.pdf);
    }
    fz_always(ctx) {
        form_page_close(ctx, &p);
        free(value);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Sets the selected values of choice widget `id` on page `index`: one value for a combo box, any number for a list box.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_setChoice(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jobjectArray values) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    int n = 0;
    char **chosen = strings_in(env, values, &n);
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *widget;
        if (chosen == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        form_page_open(ctx, r, index, &p);
        widget = form_find(ctx, &p, id);
        if (widget == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not on page %d", id, index);
        if (pdf_widget_type(ctx, widget) != PDF_WIDGET_TYPE_COMBOBOX && pdf_widget_type(ctx, widget) != PDF_WIDGET_TYPE_LISTBOX) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not a choice", id);
        }
        pdf_choice_widget_set_value(ctx, widget, n, (const char **)chosen);
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        form_page_close(ctx, &p);
        strings_free(chosen, n);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Ticks (`checked` true) or clears a check box or radio button. Ticking a radio button clears the others in its group, as MuPDF
// does for a click. Nothing changes when the widget is already in that state.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_setChecked(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jboolean checked) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *widget;
        pdf_obj *as;
        int on;
        form_page_open(ctx, r, index, &p);
        widget = form_find(ctx, &p, id);
        if (widget == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not on page %d", id, index);
        if (pdf_widget_type(ctx, widget) != PDF_WIDGET_TYPE_CHECKBOX && pdf_widget_type(ctx, widget) != PDF_WIDGET_TYPE_RADIOBUTTON) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not a check box or radio button", id);
        }
        as = pdf_dict_gets(ctx, pdf_annot_obj(ctx, widget), "AS");
        on = as != NULL && pdf_is_name(ctx, as) && strcmp(pdf_to_name(ctx, as), "Off") != 0;
        if ((on != 0) != (checked != JNI_FALSE)) {
            pdf_toggle_widget(ctx, widget);
        }
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        form_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// The names of the fields in the form's calculation order (`/CO`), in that order, as UTF-8 byte arrays.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_calculationOrder(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = NULL;
    int count = 0;
    char **names = NULL;
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result;

    fz_var(doc);
    fz_var(count);
    // Allocated inside the try and read after a throw (the names so far are kept), so it must not live in a register.
    fz_var(names);
    fz_try(ctx) {
        pdf_obj *order;
        int i;
        doc = pdf_document_from_fz_document(ctx, r->doc);
        if (doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
        order = pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/AcroForm/CO");
        count = pdf_array_len(ctx, order);
        names = (char **)calloc((size_t)(count > 0 ? count : 1), sizeof(char *));
        if (names == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (i = 0; i < count; i++) {
            names[i] = name_of(ctx, pdf_resolve_indirect(ctx, pdf_array_get(ctx, order, i)));
        }
    }
    fz_catch(ctx) {
        // The names read before the failure are kept; the rest are empty, and the Kotlin side skips an empty name.
        form_remember_error(r);
    }
    result = (*env)->NewObjectArray(env, count, object_class, NULL);
    {
        int i;
        for (i = 0; i < count && names != NULL && result != NULL; i++) {
            jbyteArray name = bytes_out(env, names[i]);
            (*env)->SetObjectArrayElement(env, result, i, name);
            (*env)->DeleteLocalRef(env, name);
        }
    }
    strings_free(names, count);
    return result;
}

// True when the form is a dynamic XFA form (A12a-017): its catalogue's AcroForm carries an `XFA` entry and either the catalogue says
// the pages must be drawn from the XFA (`NeedsRendering` true) or the AcroForm lists no fields. Such a form is laid out by Adobe's XFA
// engine, which this app does not run, so its fields cannot be filled here. A static ("hybrid") XFA form keeps a full AcroForm beside
// its XFA and fills like any other form, so it is not reported. Reads only; a document MuPDF cannot read reports false.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_dynamicXfa(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    jboolean dynamic = JNI_FALSE;

    fz_var(dynamic);
    fz_try(ctx) {
        pdf_document *doc = pdf_document_from_fz_document(ctx, r->doc);
        if (doc != NULL) {
            pdf_obj *root = pdf_dict_gets(ctx, pdf_trailer(ctx, doc), "Root");
            pdf_obj *acroform = pdf_dict_gets(ctx, root, "AcroForm");
            pdf_obj *xfa = pdf_dict_gets(ctx, acroform, "XFA");
            if (xfa != NULL && !pdf_is_null(ctx, xfa)) {
                int needs_rendering = pdf_to_bool(ctx, pdf_dict_gets(ctx, root, "NeedsRendering"));
                int fields = pdf_array_len(ctx, pdf_dict_gets(ctx, acroform, "Fields"));
                if (needs_rendering || fields == 0) dynamic = JNI_TRUE;
            }
        }
    }
    fz_catch(ctx) {
        form_remember_error(r);
        dynamic = JNI_FALSE;
    }
    return dynamic;
}

// Clears every field of the form to its default value and regenerates the appearances of every page (FR-FRM-003, reset form).
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_reset(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = NULL;
    jboolean ok = JNI_FALSE;

    fz_var(doc);
    fz_var(ok);
    fz_try(ctx) {
        int i, pages;
        doc = pdf_document_from_fz_document(ctx, r->doc);
        if (doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
        pdf_reset_form(ctx, doc, NULL, 0);
        pages = pdf_count_pages(ctx, doc);
        for (i = 0; i < pages; i++) {
            fz_page *page = NULL;
            fz_var(page);
            fz_try(ctx) {
                page = fz_load_page(ctx, r->doc, i);
                pdf_update_page(ctx, pdf_page_from_fz_page(ctx, page));
            }
            fz_always(ctx) {
                if (page != NULL) fz_drop_page(ctx, page);
            }
            fz_catch(ctx) {
                fz_rethrow(ctx);
            }
        }
        ok = JNI_TRUE;
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Whether a bake of widgets and annotations finished: the form is gone from the catalogue and no page lists an annotation but a link,
// which is what pdf_bake_document leaves when it ran to the end.
static int bake_finished(fz_context *ctx, pdf_document *doc) {
    int pages = pdf_count_pages(ctx, doc);
    if (pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/AcroForm") != NULL) return 0;
    for (int i = 0; i < pages; i++) {
        pdf_obj *annots = pdf_dict_get(ctx, pdf_lookup_page_obj(ctx, doc, i), PDF_NAME(Annots));
        int n = pdf_array_len(ctx, annots);
        for (int k = 0; k < n; k++) {
            if (!pdf_name_eq(ctx, pdf_dict_get(ctx, pdf_array_get(ctx, annots, k), PDF_NAME(Subtype)), PDF_NAME(Link))) return 0;
        }
    }
    return 1;
}

// Writes the document, with every widget and annotation baked into its page content, as a complete file at `path`. The open document
// is changed by this call: the caller reopens it before using it again. Fails, with nothing written, when the bake did not finish.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_flattenTo(
    JNIEnv *env, jclass clazz, jlong handle, jstring path) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    char *file = os_utf8_of(env, path);  // standard UTF-8, as MuPDF opens it (see jni_text.h)
    jboolean ok = JNI_FALSE;

    fz_var(ok);
    fz_try(ctx) {
        pdf_document *doc = pdf_document_from_fz_document(ctx, r->doc);
        pdf_write_options opts = pdf_default_write_options;
        if (doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
        if (file == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        pdf_bake_document(ctx, doc, 1, 1);
        // pdf_bake_document reports no failure: it abandons its work and returns. A bake that stopped part-way leaves the form, or
        // annotations other than links, behind; that file was written and reported flattened, with its fields still live (R05-003).
        if (!bake_finished(ctx, doc)) fz_throw(ctx, FZ_ERROR_GENERIC, "the form could not be flattened");
        opts.do_incremental = 0;
        // The fields and annotations the bake drew into the pages are no longer referenced; collected, they are not written, so the
        // flattened file does not still carry every field's value and script in objects no page uses. New streams are compressed.
        opts.do_garbage = 1;
        opts.do_compress = 1;
        pdf_save_document(ctx, doc, file, &opts);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        free(file);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// ---------------------------------------------------------------------------------------------------------------------
// The corpus generators. A blank document is written to `path`, with `pages` pages of the given size.

JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_newDocument(
    JNIEnv *env, jclass clazz, jstring path, jint pages, jfloat widthPt, jfloat heightPt) {
    (void)clazz;
    fz_context *ctx = fz_new_context(NULL, NULL, FZ_STORE_DEFAULT);
    char *file = os_utf8_of(env, path);  // standard UTF-8, as MuPDF opens it (see jni_text.h)
    jboolean ok = JNI_FALSE;
    pdf_document *doc = NULL;

    if (ctx == NULL) {
        free(file);
        return JNI_FALSE;
    }
    fz_var(doc);
    fz_try(ctx) {
        int i;
        if (file == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        if (pages < 1 || !(widthPt > 0.0f) || !(heightPt > 0.0f)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a document has pages of a size");
        doc = pdf_create_document(ctx);
        for (i = 0; i < pages; i++) {
            pdf_obj *resources = NULL;
            pdf_obj *page = NULL;
            fz_var(resources);
            fz_var(page);
            fz_try(ctx) {
                resources = pdf_new_dict(ctx, doc, 1);
                page = pdf_add_page(ctx, doc, fz_make_rect(0, 0, widthPt, heightPt), 0, resources, NULL);
                pdf_insert_page(ctx, doc, -1, page);
            }
            fz_always(ctx) {
                pdf_drop_obj(ctx, resources);
                pdf_drop_obj(ctx, page);
            }
            fz_catch(ctx) {
                fz_rethrow(ctx);
            }
        }
        pdf_write_options opts = pdf_default_write_options;
        pdf_save_document(ctx, doc, file, &opts);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        if (doc != NULL) pdf_drop_document(ctx, doc);
        free(file);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        ok = JNI_FALSE;
    }
    fz_drop_context(ctx);
    return ok;
}

// The root AcroForm dictionary of `doc`, made with a Helvetica resource and a default appearance when the document has none.
static pdf_obj *ensure_acroform(fz_context *ctx, pdf_document *doc) {
    pdf_obj *root = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, pdf_trailer(ctx, doc), "Root"));
    pdf_obj *acroform;
    pdf_obj *resources;
    pdf_obj *font;
    pdf_obj *helvetica;
    if (root == NULL) fz_throw(ctx, FZ_ERROR_FORMAT, "the document has no catalogue");
    if (pdf_dict_gets(ctx, root, "AcroForm") == NULL) {
        pdf_dict_puts_drop(ctx, root, "AcroForm", pdf_new_dict(ctx, doc, 4));
    }
    acroform = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, root, "AcroForm"));
    if (pdf_dict_gets(ctx, acroform, "Fields") == NULL) {
        pdf_dict_puts_drop(ctx, acroform, "Fields", pdf_new_array(ctx, doc, 4));
    }
    if (pdf_dict_gets(ctx, acroform, "DA") == NULL) {
        pdf_dict_puts_drop(ctx, acroform, "DA", pdf_new_text_string(ctx, "/Helv 0 Tf 0 g"));
    }
    if (pdf_dict_gets(ctx, acroform, "DR") == NULL) {
        pdf_dict_puts_drop(ctx, acroform, "DR", pdf_new_dict(ctx, doc, 2));
    }
    resources = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, acroform, "DR"));
    if (pdf_dict_gets(ctx, resources, "Font") == NULL) {
        pdf_dict_puts_drop(ctx, resources, "Font", pdf_new_dict(ctx, doc, 2));
    }
    font = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, resources, "Font"));
    if (pdf_dict_gets(ctx, font, "Helv") == NULL) {
        // Made in place, as put_script's action is: the font resource owns the new object from the start, so an entry that fails
        // to go in part-way leaves nothing unowned (M2-019).
        pdf_dict_puts_drop(ctx, font, "Helv", pdf_add_new_dict(ctx, doc, 4));
        helvetica = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, font, "Helv"));
        pdf_dict_puts_drop(ctx, helvetica, "Type", pdf_new_name(ctx, "Font"));
        pdf_dict_puts_drop(ctx, helvetica, "Subtype", pdf_new_name(ctx, "Type1"));
        pdf_dict_puts_drop(ctx, helvetica, "BaseFont", pdf_new_name(ctx, "Helvetica"));
        pdf_dict_puts_drop(ctx, helvetica, "Encoding", pdf_new_name(ctx, "WinAnsiEncoding"));
    }
    return acroform;
}

// Puts the script `js` under `key` (K, F, V or C) of the widget's additional-actions dictionary, as a JavaScript action.
static void put_script(fz_context *ctx, pdf_document *doc, pdf_obj *obj, const char *key, const char *js) {
    pdf_obj *aa;
    pdf_obj *action;
    if (pdf_dict_gets(ctx, obj, "AA") == NULL) pdf_dict_puts_drop(ctx, obj, "AA", pdf_new_dict(ctx, doc, 4));
    aa = pdf_dict_gets(ctx, obj, "AA");
    // Made in place: the action is the dictionary's from the start, so a failure part-way leaves nothing unowned.
    pdf_dict_puts_drop(ctx, aa, key, pdf_new_dict(ctx, doc, 2));
    action = pdf_dict_gets(ctx, aa, key);
    pdf_dict_puts_drop(ctx, action, "S", pdf_new_name(ctx, "JavaScript"));
    pdf_dict_puts_drop(ctx, action, "JS", pdf_new_text_string(ctx, js));
}

// Gives a button widget an on-state appearance (`on`, and Off), so MuPDF has the state names it draws from. The two streams are empty:
// MuPDF synthesises the box and the tick when it regenerates the appearance.
static void seed_button_appearance(fz_context *ctx, pdf_document *doc, pdf_obj *obj, const char *on) {
    fz_buffer *empty = NULL;
    pdf_obj *yes = NULL;
    pdf_obj *off = NULL;
    fz_var(empty);
    fz_var(yes);
    fz_var(off);
    fz_try(ctx) {
        empty = fz_new_buffer(ctx, 0);
        yes = pdf_add_stream(ctx, doc, empty, NULL, 0);
        off = pdf_add_stream(ctx, doc, empty, NULL, 0);
        // Made in place, as put_script's action is: each dictionary is owned by the one that holds it from the start.
        pdf_obj *ap = pdf_dict_put_dict(ctx, obj, PDF_NAME(AP), 1);
        pdf_obj *normal = pdf_dict_put_dict(ctx, ap, PDF_NAME(N), 2);
        pdf_dict_puts(ctx, normal, on, yes);
        pdf_dict_puts(ctx, normal, "Off", off);
        pdf_dict_puts_drop(ctx, obj, "AS", pdf_new_name(ctx, "Off"));
    }
    fz_always(ctx) {
        if (empty != NULL) fz_drop_buffer(ctx, empty);
        pdf_drop_obj(ctx, yes);
        pdf_drop_obj(ctx, off);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
}

// Adds a widget of `kind` to page `index`, named `name`, with its rectangle (page-local points), flags, choice options, value,
// maximum length, tooltip, four scripts (K, F, V, C; empty for none) and, for a button, its on-state name. The widget is listed in
// the form's fields, and its appearance is regenerated. Returns the widget's object number, or 0 when MuPDF refuses.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_createWidget(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint kind, jbyteArray name, jfloatArray rect, jint flags,
    jobjectArray options, jbyteArray value, jint maxLength, jbyteArray tooltip, jobjectArray scripts, jbyteArray onState) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    char *field_name = text_in(env, name);
    char *value_text = text_in(env, value);
    char *tip = text_in(env, tooltip);
    char *on_text = text_in(env, onState);
    int option_count = 0;
    int script_count = 0;
    char **option_text = strings_in(env, options, &option_count);
    char **script_text = strings_in(env, scripts, &script_count);
    jfloat box[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    // The reference pdf_create_annot hands back is the caller's to drop (MuPDF 1.18 on), on every path (M2-001).
    pdf_annot *annot = NULL;
    int id = 0;

    memset(&p, 0, sizeof(p));
    if (rect != NULL && (*env)->GetArrayLength(env, rect) == 4) (*env)->GetFloatArrayRegion(env, rect, 0, 4, box);
    fz_var(id);
    fz_var(annot);
    fz_try(ctx) {
        static const char *const keys[4] = {"K", "F", "V", "C"};
        pdf_obj *obj;
        pdf_obj *fields;
        pdf_obj *acroform;
        const char *ft = "Tx";
        int ff = flags;
        int i;
        fz_rect page_box;
        if (field_name == NULL || value_text == NULL || tip == NULL || on_text == NULL || option_text == NULL || script_text == NULL) {
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        }
        if (script_count != 0 && script_count != 4) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a widget has four scripts or none");
        switch (kind) {
        case KIND_TEXT:
            ft = "Tx";
            break;
        case KIND_CHECKBOX:
        case KIND_RADIO:
        case KIND_BUTTON:
            ft = "Btn";
            break;
        case KIND_COMBO:
        case KIND_LIST:
            ft = "Ch";
            break;
        case KIND_SIGNATURE:
            ft = "Sig";
            break;
        default:
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "a widget kind the generator does not make");
        }
        if (kind == KIND_RADIO) ff |= 1 << 15;
        if (kind == KIND_BUTTON) ff |= 1 << 16;
        if (kind == KIND_COMBO) ff |= 1 << 17;

        form_page_open(ctx, r, index, &p);
        acroform = ensure_acroform(ctx, p.doc);
        annot = pdf_create_annot(ctx, p.pdf, PDF_ANNOT_WIDGET);
        obj = pdf_annot_obj(ctx, annot);

        pdf_dict_puts_drop(ctx, obj, "FT", pdf_new_name(ctx, ft));
        pdf_dict_puts_drop(ctx, obj, "T", pdf_new_text_string(ctx, field_name));
        pdf_dict_puts_drop(ctx, obj, "Ff", pdf_new_int(ctx, ff));
        if (kind == KIND_TEXT || kind == KIND_COMBO || kind == KIND_LIST) {
            pdf_dict_puts_drop(ctx, obj, "DA", pdf_new_text_string(ctx, "/Helv 10 Tf 0 g"));
        }
        if ((kind == KIND_TEXT || kind == KIND_COMBO) && value_text[0] != '\0') {
            pdf_dict_puts_drop(ctx, obj, "V", pdf_new_text_string(ctx, value_text));
        }
        if (kind == KIND_TEXT && maxLength > 0) pdf_dict_puts_drop(ctx, obj, "MaxLen", pdf_new_int(ctx, maxLength));
        if (tip[0] != '\0') pdf_dict_puts_drop(ctx, obj, "TU", pdf_new_text_string(ctx, tip));
        if ((kind == KIND_COMBO || kind == KIND_LIST) && option_count > 0) {
            // Made in place, so the array is owned by the widget even when a push fails.
            pdf_obj *opt = pdf_dict_put_array(ctx, obj, PDF_NAME(Opt), option_count);
            for (i = 0; i < option_count; i++) pdf_array_push_drop(ctx, opt, pdf_new_text_string(ctx, option_text[i]));
        }
        if (script_count == 4) {
            for (i = 0; i < 4; i++) {
                if (script_text[i][0] != '\0') put_script(ctx, p.doc, obj, keys[i], script_text[i]);
            }
        }
        if (kind == KIND_CHECKBOX || kind == KIND_RADIO) {
            seed_button_appearance(ctx, p.doc, obj, on_text[0] != '\0' ? on_text : "Yes");
        }

        page_box.x0 = box[0] + p.origin.x;
        page_box.y0 = box[1] + p.origin.y;
        page_box.x1 = box[2] + p.origin.x;
        page_box.y1 = box[3] + p.origin.y;
        pdf_set_annot_rect(ctx, annot, page_box);

        fields = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, acroform, "Fields"));
        pdf_array_push(ctx, fields, pdf_annot_obj(ctx, annot));
        pdf_update_page(ctx, p.pdf);
        id = pdf_to_num(ctx, obj);
    }
    fz_always(ctx) {
        pdf_drop_annot(ctx, annot);
        form_page_close(ctx, &p);
        free(field_name);
        free(value_text);
        free(tip);
        free(on_text);
        strings_free(option_text, option_count);
        strings_free(script_text, script_count);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        id = 0;
    }
    return (jint)id;
}

// ---------------------------------------------------------------------------------------------------------------------
// The field designer (M4 4.2, FR-FRM-006 to FR-FRM-008): radio groups, the properties and deletion of a field, the tab and
// calculation order, and the rectangles and lines a page draws, which the detector reads for the boxes and underlines of a paper form.
//
// A radio group is one field dictionary (Btn with the radio flag) whose kids are its option widgets; its id is the number of that
// dictionary. A widget that is a kid keeps its field entries on the group, so every option shows the same name, tooltip, flags,
// default value and scripts. The on-state of each option is its own.

// The kind bits of /Ff that createWidget sets (radio, push button, combo box). A change of properties keeps them as they are.
#define FORM_KIND_BITS ((1 << 15) | (1 << 16) | (1 << 17))

// The dictionary that holds a widget's field entries: its group when it is a radio option, otherwise the widget itself.
static pdf_obj *field_holder(fz_context *ctx, pdf_obj *widget_obj) {
    pdf_obj *parent = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, widget_obj, "Parent"));
    return parent != NULL ? parent : widget_obj;
}

// The AcroForm dictionary of `doc`, or NULL when the document has none.
static pdf_obj *acroform_of(fz_context *ctx, pdf_document *doc) {
    pdf_obj *root = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, pdf_trailer(ctx, doc), "Root"));
    return root == NULL ? NULL : pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, root, "AcroForm"));
}

// Takes every entry of `array` that refers to object `num` out of it.
static void unlist(fz_context *ctx, pdf_obj *array, int num) {
    int i;
    if (array == NULL) return;
    for (i = pdf_array_len(ctx, array) - 1; i >= 0; i--) {
        if (pdf_to_num(ctx, pdf_array_get(ctx, array, i)) == num) pdf_array_delete(ctx, array, i);
    }
}

// Copies a Java int[] into a C array the caller frees. Null when memory ran out; `count` is set to the array's length.
static int *ints_in(JNIEnv *env, jintArray array, int *count) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    int *out = (int *)malloc(sizeof(int) * (size_t)(n > 0 ? n : 1));
    *count = (int)n;
    if (out == NULL) return NULL;
    if (n > 0) (*env)->GetIntArrayRegion(env, array, 0, n, (jint *)out);
    return out;
}

// Creates a radio group named `name` on page `index`, with one option widget per box in `rects` (four floats each, page-local
// points) and the on-state name of each in `onStates`. The group's flags are `flags` with the radio bit set. Returns the group's
// object number, or 0 when MuPDF refuses.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_createRadioGroup(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jbyteArray name, jint flags, jbyteArray tooltip, jfloatArray rects,
    jobjectArray onStates) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    char *field_name = text_in(env, name);
    char *tip = text_in(env, tooltip);
    int state_count = 0;
    char **states = strings_in(env, onStates, &state_count);
    jsize box_count = rects == NULL ? 0 : (*env)->GetArrayLength(env, rects);
    float *boxes = (float *)malloc(sizeof(float) * (size_t)(box_count > 0 ? box_count : 1));
    pdf_obj *group = NULL;
    pdf_obj *kids = NULL;
    // The option being made: pdf_create_annot's reference is the caller's, dropped once the option is placed or on a throw (M2-001).
    pdf_annot *option = NULL;
    int id = 0;

    memset(&p, 0, sizeof(p));
    if (boxes != NULL && box_count > 0) (*env)->GetFloatArrayRegion(env, rects, 0, box_count, (jfloat *)boxes);
    fz_var(group);
    fz_var(kids);
    fz_var(option);
    fz_var(id);
    fz_try(ctx) {
        pdf_obj *acroform;
        pdf_obj *fields;
        int i;
        if (field_name == NULL || tip == NULL || states == NULL || boxes == NULL) {
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        }
        if (box_count < 4 || box_count % 4 != 0 || state_count != box_count / 4) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "a radio group has one box and one on-state for each option");
        }
        form_page_open(ctx, r, index, &p);
        acroform = ensure_acroform(ctx, p.doc);
        fields = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, acroform, "Fields"));
        group = pdf_add_new_dict(ctx, p.doc, 8);
        pdf_dict_puts_drop(ctx, group, "FT", pdf_new_name(ctx, "Btn"));
        pdf_dict_puts_drop(ctx, group, "T", pdf_new_text_string(ctx, field_name));
        pdf_dict_puts_drop(ctx, group, "Ff", pdf_new_int(ctx, (flags & ~FORM_KIND_BITS) | (1 << 15)));
        if (tip[0] != '\0') pdf_dict_puts_drop(ctx, group, "TU", pdf_new_text_string(ctx, tip));
        kids = pdf_new_array(ctx, p.doc, state_count > 0 ? state_count : 1);
        pdf_dict_puts(ctx, group, "Kids", kids);
        for (i = 0; i < state_count; i++) {
            pdf_obj *obj;
            fz_rect page_box;
            option = pdf_create_annot(ctx, p.pdf, PDF_ANNOT_WIDGET);
            obj = pdf_annot_obj(ctx, option);
            page_box.x0 = boxes[4 * i + 0] + p.origin.x;
            page_box.y0 = boxes[4 * i + 1] + p.origin.y;
            page_box.x1 = boxes[4 * i + 2] + p.origin.x;
            page_box.y1 = boxes[4 * i + 3] + p.origin.y;
            pdf_dict_puts(ctx, obj, "Parent", group);
            seed_button_appearance(ctx, p.doc, obj, states[i][0] != '\0' ? states[i] : "Yes");
            pdf_set_annot_rect(ctx, option, page_box);
            pdf_array_push(ctx, kids, obj);
            pdf_drop_annot(ctx, option);
            option = NULL;
        }
        pdf_array_push(ctx, fields, group);
        pdf_update_page(ctx, p.pdf);
        id = pdf_to_num(ctx, group);
    }
    fz_always(ctx) {
        pdf_drop_annot(ctx, option);
        form_page_close(ctx, &p);
        if (kids != NULL) pdf_drop_obj(ctx, kids);
        if (group != NULL) pdf_drop_obj(ctx, group);
        free(field_name);
        free(tip);
        strings_free(states, state_count);
        free(boxes);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        id = 0;
    }
    return (jint)id;
}

// Sets the properties of field `id` on page `index`: its rectangle (the widget's own box), name, flags (without the kind bits),
// tooltip, default value, maximum length, choice options, and the four scripts (K, F, V, C; empty for none). The entries go on the
// field's group when the widget is a radio option. False when the widget is gone or MuPDF refuses.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_updateField(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jbyteArray name, jfloatArray rect, jint flags, jbyteArray tooltip,
    jbyteArray defaultValue, jint maxLength, jobjectArray options, jobjectArray scripts) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    char *field_name = text_in(env, name);
    char *tip = text_in(env, tooltip);
    char *default_text = text_in(env, defaultValue);
    int option_count = 0;
    int script_count = 0;
    char **option_text = strings_in(env, options, &option_count);
    char **script_text = strings_in(env, scripts, &script_count);
    jfloat box[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    if (rect != NULL && (*env)->GetArrayLength(env, rect) == 4) (*env)->GetFloatArrayRegion(env, rect, 0, 4, box);
    fz_var(ok);
    fz_try(ctx) {
        static const char *const keys[4] = {"K", "F", "V", "C"};
        pdf_annot *widget;
        pdf_obj *obj;
        pdf_obj *holder;
        fz_rect page_box;
        int old_kind;
        int i;
        if (field_name == NULL || tip == NULL || default_text == NULL || option_text == NULL || script_text == NULL) {
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        }
        if (script_count != 0 && script_count != 4) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a field has four scripts or none");
        form_page_open(ctx, r, index, &p);
        widget = form_find(ctx, &p, id);
        if (widget == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not on page %d", id, index);
        obj = pdf_annot_obj(ctx, widget);
        holder = field_holder(ctx, obj);
        old_kind = pdf_field_flags(ctx, obj) & FORM_KIND_BITS;
        page_box.x0 = box[0] + p.origin.x;
        page_box.y0 = box[1] + p.origin.y;
        page_box.x1 = box[2] + p.origin.x;
        page_box.y1 = box[3] + p.origin.y;
        pdf_set_annot_rect(ctx, widget, page_box);

        pdf_dict_puts_drop(ctx, holder, "T", pdf_new_text_string(ctx, field_name));
        pdf_dict_puts_drop(ctx, holder, "Ff", pdf_new_int(ctx, (flags & ~FORM_KIND_BITS) | old_kind));
        if (tip[0] != '\0') {
            pdf_dict_puts_drop(ctx, holder, "TU", pdf_new_text_string(ctx, tip));
        } else {
            pdf_dict_dels(ctx, holder, "TU");
        }
        if (default_text[0] != '\0') {
            pdf_dict_puts_drop(ctx, holder, "DV", pdf_new_text_string(ctx, default_text));
        } else {
            pdf_dict_dels(ctx, holder, "DV");
        }
        if (maxLength > 0 && pdf_widget_type(ctx, widget) == PDF_WIDGET_TYPE_TEXT) {
            pdf_dict_puts_drop(ctx, holder, "MaxLen", pdf_new_int(ctx, maxLength));
        } else {
            pdf_dict_dels(ctx, holder, "MaxLen");
        }
        pdf_dict_dels(ctx, holder, "Opt");
        if (option_count > 0) {
            // Made in place, so the array is owned by the field even when a push fails.
            pdf_obj *opt = pdf_dict_put_array(ctx, holder, PDF_NAME(Opt), option_count);
            for (i = 0; i < option_count; i++) pdf_array_push_drop(ctx, opt, pdf_new_text_string(ctx, option_text[i]));
        }
        pdf_dict_dels(ctx, holder, "AA");
        if (script_count == 4) {
            for (i = 0; i < 4; i++) {
                if (script_text[i][0] != '\0') put_script(ctx, p.doc, holder, keys[i], script_text[i]);
            }
        }
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        form_page_close(ctx, &p);
        free(field_name);
        free(tip);
        free(default_text);
        strings_free(option_text, option_count);
        strings_free(script_text, script_count);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Deletes field `id` on page `index`: its widget leaves the page, and the field leaves the form's fields and calculation order. A
// radio option leaves its group, and the group leaves the form when its last option goes. False when the widget is gone.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_deleteField(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *widget;
        pdf_obj *obj;
        pdf_obj *group;
        pdf_obj *acroform;
        int group_num = 0;
        int target;
        form_page_open(ctx, r, index, &p);
        widget = form_find(ctx, &p, id);
        if (widget == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "widget %d is not on page %d", id, index);
        obj = pdf_annot_obj(ctx, widget);
        group = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, obj, "Parent"));
        acroform = acroform_of(ctx, p.doc);
        target = id;
        if (group != NULL) {
            pdf_obj *kids = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, group, "Kids"));
            group_num = pdf_to_num(ctx, pdf_dict_gets(ctx, obj, "Parent"));
            unlist(ctx, kids, id);
            target = pdf_array_len(ctx, kids) > 0 ? 0 : group_num;
        }
        if (acroform != NULL && target > 0) {
            unlist(ctx, pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, acroform, "Fields")), target);
            unlist(ctx, pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, acroform, "CO")), target);
        }
        pdf_delete_annot(ctx, p.pdf, widget);
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        form_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Puts the widgets of page `index` in the order `ids` gives, then the others in their existing order, and records that the page
// is taken in annotation order (`/Tabs /A`). False when the page has no annotations or MuPDF refuses.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_setTabOrder(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jintArray ids) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    int id_count = 0;
    int *wanted = ints_in(env, ids, &id_count);
    unsigned char *taken = NULL;
    // The new list, owned here until it is handed to the page: a push that throws part-way no longer leaks it (M2-005).
    pdf_obj *order = NULL;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    fz_var(ok);
    fz_var(taken);
    fz_var(order);
    fz_try(ctx) {
        pdf_obj *page_obj;
        pdf_obj *annots;
        pdf_obj *handed;
        int count;
        int i;
        int j;
        if (wanted == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        form_page_open(ctx, r, index, &p);
        page_obj = pdf_lookup_page_obj(ctx, p.doc, index);
        annots = pdf_resolve_indirect(ctx, pdf_dict_gets(ctx, page_obj, "Annots"));
        if (annots == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "page %d has no annotations to order", index);
        count = pdf_array_len(ctx, annots);
        taken = (unsigned char *)calloc((size_t)(count > 0 ? count : 1), 1);
        if (taken == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        order = pdf_new_array(ctx, p.doc, count > 0 ? count : 1);
        for (i = 0; i < id_count; i++) {
            for (j = 0; j < count; j++) {
                pdf_obj *item = pdf_array_get(ctx, annots, j);
                if (!taken[j] && item != NULL && pdf_to_num(ctx, item) == wanted[i]) {
                    pdf_array_push(ctx, order, item);
                    taken[j] = 1;
                    break;
                }
            }
        }
        for (j = 0; j < count; j++) {
            pdf_obj *item = pdf_array_get(ctx, annots, j);
            if (!taken[j] && item != NULL) pdf_array_push(ctx, order, item);
        }
        free(taken);
        taken = NULL;
        // pdf_dict_puts_drop releases the list even when it throws, so it is handed over before the call.
        handed = order;
        order = NULL;
        pdf_dict_puts_drop(ctx, page_obj, "Annots", handed);
        pdf_dict_puts_drop(ctx, page_obj, "Tabs", pdf_new_name(ctx, "A"));
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, order);
        form_page_close(ctx, &p);
        free(taken);
        free(wanted);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// The object number of the field widget `num` belongs to: the widget itself when it carries the field's name (a field and its one
// widget merged in one dictionary), otherwise the nearest parent that does, which is the group of a radio option or the field of a
// widget kid. /CO lists fields, not widgets (ISO 32000-1, 12.7.2), and the field is where /V and the calculate script live. 0 when
// `num` is not an object of `doc` or no field holds it.
static int field_number_of(fz_context *ctx, pdf_document *doc, int num) {
    pdf_obj *ref = NULL;
    int field = 0;
    fz_var(ref);
    fz_var(field);
    if (num <= 0 || num >= pdf_xref_len(ctx, doc)) return 0;
    fz_try(ctx) {
        pdf_obj *holder;
        int depth;
        ref = pdf_new_indirect(ctx, doc, num, 0);
        holder = ref;
        for (depth = 0; depth < 16 && holder != NULL && pdf_is_dict(ctx, holder); depth++) {
            if (pdf_dict_gets(ctx, holder, "T") != NULL) {
                // A field is an indirect object; a direct one has no number to list.
                if (pdf_is_indirect(ctx, holder) && pdf_dict_gets_inheritable(ctx, holder, "FT") != NULL) {
                    field = pdf_to_num(ctx, holder);
                }
                break;
            }
            holder = pdf_dict_gets(ctx, holder, "Parent");
        }
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, ref);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        field = 0;
    }
    return field;
}

// Sets the calculation order (`/CO`) of the form to the fields of the widgets `ids`, in that order. Each id is turned into its
// field's object (see field_number_of), a field is listed once however many of its widgets are given, and an id that is no field
// is left out. An empty list removes the array, so the calculations run in the order the fields appear. False when MuPDF refuses.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_setCalculationOrder(
    JNIEnv *env, jclass clazz, jlong handle, jintArray ids) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    pdf_document *doc = NULL;
    int id_count = 0;
    int *wanted = ints_in(env, ids, &id_count);
    pdf_obj *order = NULL;
    jboolean ok = JNI_FALSE;

    fz_var(doc);
    fz_var(order);
    fz_var(ok);
    fz_try(ctx) {
        pdf_obj *acroform;
        int i;
        int listed = 0;
        doc = pdf_document_from_fz_document(ctx, r->doc);
        if (doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
        if (wanted == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        acroform = ensure_acroform(ctx, doc);
        // The fields, in order and without repeats, written over `wanted` (a field is never ahead of the id it came from).
        for (i = 0; i < id_count; i++) {
            int field = field_number_of(ctx, doc, wanted[i]);
            int j;
            int seen = 0;
            if (field == 0) continue;
            for (j = 0; j < listed; j++) {
                if (wanted[j] == field) seen = 1;
            }
            if (!seen) wanted[listed++] = field;
        }
        if (listed == 0) {
            pdf_dict_dels(ctx, acroform, "CO");
        } else {
            order = pdf_new_array(ctx, doc, listed);
            for (i = 0; i < listed; i++) {
                pdf_array_push_drop(ctx, order, pdf_new_indirect(ctx, doc, wanted[i], 0));
            }
            pdf_dict_puts(ctx, acroform, "CO", order);
        }
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        pdf_drop_obj(ctx, order);
        free(wanted);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// The rectangles and lines a page draws in its content (not its annotations): five floats each, the kind (0 for a rectangle, 1 for
// an axis-aligned line, which includes a thin filled rectangle), then left, top, right and bottom in points from the top-left corner.

typedef struct {
    fz_point points[8];
    int npoints;
    int subpaths;
    int curves;
    int overflow;
    fz_matrix ctm;
} BoxShape;

typedef struct {
    fz_device base;
    float ox;
    float oy;
    float *items;
    int count;
    int capacity;
    int failed;
} BoxDevice;

static void shape_add(BoxShape *s, float x, float y) {
    if (s->npoints < 8) {
        s->points[s->npoints] = fz_transform_point(fz_make_point(x, y), s->ctm);
        s->npoints++;
    } else {
        s->overflow = 1;
    }
}

static void shape_moveto(fz_context *ctx, void *arg, float x, float y) {
    BoxShape *s = (BoxShape *)arg;
    (void)ctx;
    s->subpaths++;
    shape_add(s, x, y);
}

static void shape_lineto(fz_context *ctx, void *arg, float x, float y) {
    (void)ctx;
    shape_add((BoxShape *)arg, x, y);
}

static void shape_curveto(fz_context *ctx, void *arg, float x1, float y1, float x2, float y2, float x3, float y3) {
    BoxShape *s = (BoxShape *)arg;
    (void)ctx;
    (void)x1;
    (void)y1;
    (void)x2;
    (void)y2;
    (void)x3;
    (void)y3;
    s->curves = 1;
}

static void shape_closepath(fz_context *ctx, void *arg) {
    (void)ctx;
    (void)arg;
}

static const fz_path_walker shape_walker = {shape_moveto, shape_lineto, shape_curveto, shape_closepath, NULL, NULL, NULL, NULL};

// Classifies a walked path: 1 for an axis-aligned rectangle, 2 for an axis-aligned line (or a rectangle with no height or no width),
// and 0 for anything else. The bounds of a rectangle or a line are written to `out`.
static int shape_classify(const BoxShape *s, fz_rect *out) {
    int n = s->npoints;
    int i;
    int j;
    float x0;
    float y0;
    float x1;
    float y1;
    int straight;
    if (s->overflow || s->curves || s->subpaths != 1 || n < 2) return 0;
    if (n == 5 && s->points[4].x == s->points[0].x && s->points[4].y == s->points[0].y) n = 4;
    if (n != 2 && n != 4) return 0;
    x0 = s->points[0].x;
    y0 = s->points[0].y;
    x1 = x0;
    y1 = y0;
    for (i = 1; i < n; i++) {
        if (s->points[i].x < x0) x0 = s->points[i].x;
        if (s->points[i].y < y0) y0 = s->points[i].y;
        if (s->points[i].x > x1) x1 = s->points[i].x;
        if (s->points[i].y > y1) y1 = s->points[i].y;
    }
    out->x0 = x0;
    out->y0 = y0;
    out->x1 = x1;
    out->y1 = y1;
    if (n == 2) {
        straight = s->points[0].x == s->points[1].x || s->points[0].y == s->points[1].y;
        return straight ? 2 : 0;
    }
    for (i = 0; i < n; i++) {
        int on_x = s->points[i].x == x0 || s->points[i].x == x1;
        int on_y = s->points[i].y == y0 || s->points[i].y == y1;
        if (!on_x || !on_y) return 0;
        for (j = 0; j < i; j++) {
            if (s->points[i].x == s->points[j].x && s->points[i].y == s->points[j].y) return 0;
        }
    }
    if (x1 - x0 < 0.01f || y1 - y0 < 0.01f) return 2;
    return 1;
}

// Adds the path, walked through `ctm`, to the device's list when it is a rectangle or a line.
static void box_add(BoxDevice *d, fz_context *ctx, const fz_path *path, fz_matrix ctm) {
    BoxShape shape;
    fz_rect box;
    int kind;
    if (d->failed) return;
    memset(&shape, 0, sizeof(shape));
    shape.ctm = ctm;
    fz_walk_path(ctx, path, &shape_walker, &shape);
    kind = shape_classify(&shape, &box);
    if (kind == 0) return;
    if (d->count == d->capacity) {
        int capacity = d->capacity > 0 ? d->capacity * 2 : 64;
        float *grown = (float *)realloc(d->items, sizeof(float) * 5 * (size_t)capacity);
        if (grown == NULL) {
            d->failed = 1;
            return;
        }
        d->items = grown;
        d->capacity = capacity;
    }
    d->items[5 * d->count + 0] = (float)(kind - 1);
    d->items[5 * d->count + 1] = box.x0 - d->ox;
    d->items[5 * d->count + 2] = box.y0 - d->oy;
    d->items[5 * d->count + 3] = box.x1 - d->ox;
    d->items[5 * d->count + 4] = box.y1 - d->oy;
    d->count++;
}

static void box_fill_path(fz_context *ctx, fz_device *dev, const fz_path *path, int even_odd, fz_matrix ctm,
    fz_colorspace *colorspace, const float *color, float alpha, fz_color_params color_params) {
    (void)even_odd;
    (void)colorspace;
    (void)color;
    (void)alpha;
    (void)color_params;
    box_add((BoxDevice *)dev, ctx, path, ctm);
}

static void box_stroke_path(fz_context *ctx, fz_device *dev, const fz_path *path, const fz_stroke_state *stroke, fz_matrix ctm,
    fz_colorspace *colorspace, const float *color, float alpha, fz_color_params color_params) {
    (void)stroke;
    (void)colorspace;
    (void)color;
    (void)alpha;
    (void)color_params;
    box_add((BoxDevice *)dev, ctx, path, ctm);
}

JNIEXPORT jfloatArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfForms_drawnBoxes(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    FormPage p;
    BoxDevice *dev = NULL;
    int count = 0;
    float *items = NULL;
    jfloatArray result;

    memset(&p, 0, sizeof(p));
    fz_var(dev);
    fz_var(count);
    fz_var(items);
    fz_try(ctx) {
        form_page_open(ctx, r, index, &p);
        dev = fz_new_derived_device(ctx, BoxDevice);
        dev->base.fill_path = box_fill_path;
        dev->base.stroke_path = box_stroke_path;
        dev->ox = p.origin.x;
        dev->oy = p.origin.y;
        fz_run_page_contents(ctx, p.page, &dev->base, fz_identity, NULL);
        fz_close_device(ctx, &dev->base);
        count = dev->failed ? 0 : dev->count;
        items = dev->items;
        dev->items = NULL;
    }
    fz_always(ctx) {
        if (dev != NULL) {
            free(dev->items);
            dev->items = NULL;
            fz_drop_device(ctx, &dev->base);
        }
        form_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        form_remember_error(r);
        count = 0;
    }
    result = (*env)->NewFloatArray(env, 5 * count);
    if (result != NULL && count > 0 && items != NULL) (*env)->SetFloatArrayRegion(env, result, 0, 5 * count, items);
    free(items);
    return result;
}
