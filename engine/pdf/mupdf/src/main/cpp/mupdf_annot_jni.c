// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the annotation layer (M3 3.3, FR-ANN-001 to FR-ANN-006): standard PDF annotations written through MuPDF's
// own annotation API, and saved incrementally, so the bytes the file had before the save are still the file's first bytes.
//
// Geometry crosses this boundary in points from the page's top-left corner, as the reader's does. A write states the whole
// annotation at once (rectangle, colour, opacity, geometry, text), and only the properties its subtype can carry are applied,
// so a write never trips MuPDF's subtype checks. Annotations are addressed by the number of their PDF object, which a save
// does not change. Every function is called from the document's actor, one at a time, like the reader's.

#include <jni.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#include "incremental_save.h"
#include "jni_text.h"
#include "mupdf_reader.h"

// The values of one annotation in the array `annotations` returns, in this order. The Kotlin side reads the same indices.
enum {
    ANNOT_ID = 0,      // Integer: the object number of the annotation
    ANNOT_TYPE,        // Integer: the pdf_annot_type of the annotation
    ANNOT_RECT,        // float[4]: left, top, right, bottom
    ANNOT_COLOR,       // float[n]: the stroke colour (the text colour of a free text), n = 0 for none
    ANNOT_OPACITY,     // Float
    ANNOT_CONTENTS,    // byte[]: the text, UTF-8
    ANNOT_QUADS,       // float[8 * k]: each quad as upper-left, upper-right, lower-left, lower-right
    ANNOT_POINTS,      // float[2 * m]: the ink points, the polygon vertices, or the two ends of a line
    ANNOT_STROKES,     // int[]: the number of points in each ink stroke
    ANNOT_BORDER,      // Float: the border width
    ANNOT_INTERIOR,    // float[n]: the fill colour of a shape, n = 0 for none
    ANNOT_LINE_END,    // Integer: the line ending style at the end of a line
    ANNOT_FONT_SIZE,   // Float: the font size of a free text annotation
    ANNOT_LINE_START,  // Integer: the line ending style at the start of a line
    ANNOT_CLOUDY,      // Integer: 1 when the border is drawn as a cloud (the /BE cloudy effect)
    ANNOT_CALLOUT,     // float[2 * k]: a callout's leader points, k = 0 for none
    ANNOT_AUTHOR,      // byte[]: the author (/T), UTF-8
    ANNOT_IN_REPLY_TO, // Integer: the object number of the annotation this one replies to, 0 for none
    ANNOT_STATE,       // Integer: the review state, by its index in the Kotlin enum (0 is none)
    ANNOT_LINK_URI,    // byte[]: the URI a link opens, UTF-8, empty for none
    ANNOT_LINK_PAGE,   // Integer: the page a link jumps to, -1 for none
    ANNOT_STAMP_NAME,  // byte[]: the name of a standard stamp, empty for none
    ANNOT_ATTACHMENT_NAME, // byte[]: the file name of a file attachment, UTF-8
    ANNOT_ATTACHMENT_TYPE, // byte[]: the media type of a file attachment, UTF-8
    ANNOT_ATTACHMENT_BYTES, // byte[]: the bytes of a file attachment, empty when none are read
    ANNOT_DASHED,      // Integer: 1 when the border is dashed (a /BS border style of /D), for the kinds with a border line
    ANNOT_STRIDE       // the number of values per annotation
};

// The dash array a dashed border is written with, in points: three on, two off (/BS << /S /D /D [3 2] >>).
#define BORDER_DASH_ON 3.0f
#define BORDER_DASH_OFF 2.0f

// The review state names the PDF specification's Review state model uses, indexed as the Kotlin ReviewStatus enum is. Index 0 is
// none, which has no /State entry.
static const char *const REVIEW_STATES[] = { NULL, "Accepted", "Rejected", "Cancelled", "Completed" };
#define REVIEW_STATE_COUNT 5

// The page an annotation call works on, with the origin its geometry is measured from.
typedef struct {
    pdf_document *doc;
    fz_page *page;
    pdf_page *pdf;
    fz_point origin;
    // Set by annotationsWithoutAttachments: a file attachment's bytes are not read (attachmentOf reads one on demand).
    int skip_attachment_bytes;
} AnnotPage;

// What one annotation reads as. Built inside a try block, turned into Java values after it.
typedef struct {
    int id;
    int type;
    int ncolor;
    int ninterior;
    int nquads;
    int npoints;
    int nstrokes;
    int line_end;
    float rect[4];
    float color[4];
    float interior[4];
    float opacity;
    float border;
    float font_size;
    char *contents;
    float *quads;
    float *points;
    int *strokes;
    // The review values (FR-ANN-007 to FR-ANN-013), read by annot_read_review.
    int line_start;
    int cloudy;
    int dashed;
    int ncallout;
    int in_reply_to;
    int state;
    int link_page;
    float *callout;
    char *author;
    char *link_uri;
    char *stamp_name;
    char *attachment_name;
    char *attachment_type;
    unsigned char *attachment_bytes;
    int attachment_length;
} AnnotValues;

// What one write states. The arrays are copies owned by the write; annot_write_free releases them.
typedef struct {
    int type;
    float rect[4];
    int ncolor;
    float color[4];
    float opacity;
    float border;
    int ninterior;
    float interior[4];
    char *contents;
    int nquads;
    float *quads;
    int npoints;
    float *points;
    int nstrokes;
    int *strokes;
    int line_end;
    float font_size;
    int image_length;
    unsigned char *image;
} AnnotWrite;

// What the review part of one write states (applyReview). The strings are NUL-terminated copies; review_write_free releases them.
typedef struct {
    int line_start;
    int cloudy;
    int dashed;
    int ncallout;
    float *callout;
    char *author;
    int in_reply_to;
    int state;
    char *link_uri;
    int link_page;
    char *stamp_name;
    char *attachment_name;
    char *attachment_type;
    int attachment_length;
    unsigned char *attachment_bytes;
} ReviewWrite;

// Keeps the caught error's message and marks the error handled (fz_catch does not, and the next throw would log the old
// error as unhandled).
static void annot_remember_error(PdfReader *r) {
    const char *message = fz_convert_error(r->ctx, NULL);
    strncpy(r->error, message ? message : "unknown error", sizeof(r->error) - 1);
    r->error[sizeof(r->error) - 1] = '\0';
}

// Loads page `index` for annotation work. Throws when the document is not a PDF or the page does not exist.
static void annot_page_open(fz_context *ctx, PdfReader *r, int index, AnnotPage *p) {
    fz_rect bounds;
    p->doc = pdf_document_from_fz_document(ctx, r->doc);
    if (p->doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
    p->page = fz_load_page(ctx, r->doc, index);
    p->pdf = pdf_page_from_fz_page(ctx, p->page);
    bounds = fz_bound_page(ctx, p->page);
    p->origin.x = bounds.x0;
    p->origin.y = bounds.y0;
}

static void annot_page_close(fz_context *ctx, AnnotPage *p) {
    fz_drop_page(ctx, p->page);
    p->page = NULL;
    p->pdf = NULL;
    p->doc = NULL;
}

static float local_x(const AnnotPage *p, float x) { return x - p->origin.x; }
static float local_y(const AnnotPage *p, float y) { return y - p->origin.y; }

static void rect_to_local(const AnnotPage *p, fz_rect r, float out[4]) {
    out[0] = local_x(p, r.x0);
    out[1] = local_y(p, r.y0);
    out[2] = local_x(p, r.x1);
    out[3] = local_y(p, r.y1);
}

static fz_rect rect_to_page(const AnnotPage *p, const float box[4]) {
    fz_rect r;
    r.x0 = box[0] + p->origin.x;
    r.y0 = box[1] + p->origin.y;
    r.x1 = box[2] + p->origin.x;
    r.y1 = box[3] + p->origin.y;
    return r;
}

static fz_point point_to_page(const AnnotPage *p, float x, float y) {
    fz_point q;
    q.x = x + p->origin.x;
    q.y = y + p->origin.y;
    return q;
}

static fz_point point_to_local(const AnnotPage *p, fz_point q) {
    fz_point l;
    l.x = q.x - p->origin.x;
    l.y = q.y - p->origin.y;
    return l;
}

// The annotation with object number `id` on the page, or NULL when the page has none.
static pdf_annot *annot_find(fz_context *ctx, AnnotPage *p, int id) {
    pdf_annot *annot;
    for (annot = pdf_first_annot(ctx, p->pdf); annot != NULL; annot = pdf_next_annot(ctx, annot)) {
        if (pdf_to_num(ctx, pdf_annot_obj(ctx, annot)) == id) return annot;
    }
    return NULL;
}

// MuPDF makes no pdf_annot for a link: pdf_load_annots leaves /Link entries out of the page's annotation list (a link is an
// fz_link to it), so pdf_first_annot never meets one. A link the app made could then be neither stated, listed nor removed: the
// link tool's every write failed with "annotation N is not on page P" (DU1). A link is handled through its dictionary instead.

static int is_link_entry(fz_context *ctx, pdf_obj *entry) {
    return pdf_name_eq(ctx, pdf_dict_get(ctx, entry, PDF_NAME(Subtype)), PDF_NAME(Link));
}

// The link with object number `id` on the page, as the page's /Annots holds it (a reference), or NULL.
static pdf_obj *link_find(fz_context *ctx, AnnotPage *p, int id) {
    pdf_obj *annots = pdf_dict_get(ctx, p->pdf->obj, PDF_NAME(Annots));
    int n = pdf_array_len(ctx, annots), i;
    if (id <= 0) return NULL;
    for (i = 0; i < n; i++) {
        pdf_obj *entry = pdf_array_get(ctx, annots, i);
        if (pdf_to_num(ctx, entry) == id && is_link_entry(ctx, entry)) return entry;
    }
    return NULL;
}

// A link's rectangle in page space, from its /Rect in default user space.
static fz_rect link_rect_of(fz_context *ctx, AnnotPage *p, pdf_obj *link) {
    fz_matrix ctm;
    pdf_page_transform(ctx, p->pdf, NULL, &ctm);
    return fz_transform_rect(pdf_dict_get_rect(ctx, link, PDF_NAME(Rect)), ctm);
}

static void link_rect_set(fz_context *ctx, AnnotPage *p, pdf_obj *link, fz_rect rect) {
    fz_matrix ctm;
    pdf_page_transform(ctx, p->pdf, NULL, &ctm);
    pdf_dict_put_rect(ctx, link, PDF_NAME(Rect), fz_transform_rect(rect, fz_invert_matrix(ctm)));
}

// States the geometry part of a write to a link (apply's part for one): its rectangle, its colour (/C, the colour of the border
// review_apply gives it), its contents, and the modification date.
static void link_apply(fz_context *ctx, AnnotPage *p, pdf_obj *link, const AnnotWrite *w) {
    int i;
    if (w->type != (int)PDF_ANNOT_LINK) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation type does not match the write");
    link_rect_set(ctx, p, link, rect_to_page(p, w->rect));
    if (w->ncolor == 1 || w->ncolor == 3 || w->ncolor == 4) {
        pdf_obj *color = pdf_dict_put_array(ctx, link, PDF_NAME(C), w->ncolor);
        for (i = 0; i < w->ncolor; i++) pdf_array_push_real(ctx, color, w->color[i]);
    } else {
        pdf_dict_del(ctx, link, PDF_NAME(C));
    }
    if (w->contents != NULL && w->contents[0] != '\0') {
        pdf_dict_put_text_string(ctx, link, PDF_NAME(Contents), w->contents);
    } else {
        pdf_dict_del(ctx, link, PDF_NAME(Contents));
    }
    pdf_dict_put_date(ctx, link, PDF_NAME(M), (int64_t)time(NULL));
}

// The annotations the page lists: every /Annots entry but popups and form fields, links included.
static int annot_count(fz_context *ctx, AnnotPage *p) {
    pdf_obj *annots = pdf_dict_get(ctx, p->pdf->obj, PDF_NAME(Annots));
    int n = pdf_array_len(ctx, annots), i, count = 0;
    for (i = 0; i < n; i++) {
        pdf_obj *subtype = pdf_dict_get(ctx, pdf_array_get(ctx, annots, i), PDF_NAME(Subtype));
        if (!pdf_is_dict(ctx, pdf_array_get(ctx, annots, i))) continue;
        if (pdf_name_eq(ctx, subtype, PDF_NAME(Popup)) || pdf_name_eq(ctx, subtype, PDF_NAME(Widget))) continue;
        count++;
    }
    return count;
}

static int is_markup_quad(enum pdf_annot_type type) {
    return type == PDF_ANNOT_HIGHLIGHT || type == PDF_ANNOT_UNDERLINE || type == PDF_ANNOT_SQUIGGLY ||
        type == PDF_ANNOT_STRIKE_OUT;
}

// The types that have a border and a fill colour: the shapes, and the ink (which has a border but no fill).
static int is_shape(enum pdf_annot_type type) {
    return type == PDF_ANNOT_SQUARE || type == PDF_ANNOT_CIRCLE || type == PDF_ANNOT_LINE ||
        type == PDF_ANNOT_POLYGON || type == PDF_ANNOT_POLY_LINE;
}

static int has_fill(enum pdf_annot_type type) {
    return is_shape(type);
}

static int has_border(enum pdf_annot_type type) {
    return is_shape(type) || type == PDF_ANNOT_INK;
}

// The types the app creates. Anything else is refused, so the app never writes a subtype it cannot describe.
static int is_creatable(int type) {
    switch (type) {
    case PDF_ANNOT_TEXT:
    case PDF_ANNOT_FREE_TEXT:
    case PDF_ANNOT_LINE:
    case PDF_ANNOT_SQUARE:
    case PDF_ANNOT_CIRCLE:
    case PDF_ANNOT_POLYGON:
    case PDF_ANNOT_POLY_LINE:
    case PDF_ANNOT_HIGHLIGHT:
    case PDF_ANNOT_UNDERLINE:
    case PDF_ANNOT_SQUIGGLY:
    case PDF_ANNOT_STRIKE_OUT:
    case PDF_ANNOT_INK:
    case PDF_ANNOT_STAMP:
    case PDF_ANNOT_LINK:
    case PDF_ANNOT_FILE_ATTACHMENT:
        return 1;
    default:
        return 0;
    }
}

// The annotation's rectangle in page space. MuPDF's own getter answers only for the subtypes whose rectangle the user sets
// (rect_subtypes in MuPDF); for ink, lines, markups and polygons it throws, because their /Rect is computed from other
// geometry. Those are read straight from the /Rect entry, through the page's transform.
static fz_rect annot_rect_of(fz_context *ctx, AnnotPage *p, pdf_annot *annot) {
    fz_matrix ctm;
    fz_rect box;
    pdf_obj *stored;
    if (pdf_annot_has_rect(ctx, annot)) return pdf_annot_rect(ctx, annot);
    box.x0 = box.y0 = box.x1 = box.y1 = 0;
    stored = pdf_dict_gets(ctx, pdf_annot_obj(ctx, annot), "Rect");
    if (stored != NULL && pdf_is_array(ctx, stored)) box = pdf_to_rect(ctx, stored);
    pdf_page_transform(ctx, p->pdf, NULL, &ctm);
    return fz_transform_rect(box, ctm);
}

// Stores the rectangle in /Rect for the subtypes whose rectangle MuPDF does not let the caller set (see annot_rect_of), and
// through MuPDF's own setter for the rest. The page transform is undone, because /Rect is in default user space.
static void annot_rect_set(fz_context *ctx, AnnotPage *p, pdf_annot *annot, fz_rect rect) {
    fz_matrix ctm, inverse;
    fz_rect user;
    if (pdf_annot_has_rect(ctx, annot)) {
        pdf_set_annot_rect(ctx, annot, rect);
        return;
    }
    pdf_page_transform(ctx, p->pdf, NULL, &ctm);
    inverse = fz_invert_matrix(ctm);
    user = fz_transform_rect(rect, inverse);
    pdf_dict_puts_drop(ctx, pdf_annot_obj(ctx, annot), "Rect", pdf_new_rect(ctx, p->doc, user));
    pdf_dirty_annot(ctx, annot);
}

// Reads every property the annotation's subtype carries into `v`, in page-local points. Throws if MuPDF cannot read it.
// Reads a link's target into `v`: the address of a URI action, or the page of a GoTo action's destination (-1 for none).
static void link_target_read(fz_context *ctx, AnnotPage *p, pdf_obj *obj, AnnotValues *v) {
    pdf_obj *action = pdf_dict_gets(ctx, obj, "A");
    const char *text;
    v->link_page = -1;
    if (action != NULL && pdf_is_dict(ctx, action)) {
        pdf_obj *uri = pdf_dict_gets(ctx, action, "URI");
        pdf_obj *dest = pdf_dict_gets(ctx, action, "D");
        if (uri != NULL) {
            text = pdf_to_text_string(ctx, uri);
            v->link_uri = strdup(text ? text : "");
            if (v->link_uri == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        }
        if (dest != NULL && pdf_is_array(ctx, dest)) {
            pdf_obj *page = pdf_array_get(ctx, dest, 0);
            if (page != NULL) v->link_page = pdf_lookup_page_number(ctx, p->doc, page);
        }
    }
}

// Reads a link (link_find) into `v`: its rectangle, colour (/C), contents and target. A link has no author, review state or
// appearance of its own.
static void link_read(fz_context *ctx, AnnotPage *p, pdf_obj *link, AnnotValues *v) {
    pdf_obj *color = pdf_dict_get(ctx, link, PDF_NAME(C));
    const char *text;
    int n = pdf_array_len(ctx, color), i;

    memset(v, 0, sizeof(*v));
    v->id = pdf_to_num(ctx, link);
    v->type = (int)PDF_ANNOT_LINK;
    v->link_page = -1;
    rect_to_local(p, link_rect_of(ctx, p, link), v->rect);
    v->opacity = 1.0f;
    if (n == 1 || n == 3 || n == 4) {
        for (i = 0; i < n; i++) v->color[i] = pdf_array_get_real(ctx, color, i);
        v->ncolor = n;
    }
    text = pdf_dict_get_text_string(ctx, link, PDF_NAME(Contents));
    v->contents = strdup(text ? text : "");
    v->author = strdup("");
    if (v->contents == NULL || v->author == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
    link_target_read(ctx, p, link, v);
}

// Reads the review values of `annot` into `v`: the line start, the cloud, the callout, the author, the reply and its state, the
// link's target, the stamp's name and the file a voice comment carries (FR-ANN-007 to FR-ANN-013). Each value is read on its own,
// and the caller keeps the annotation when one cannot be read, so an odd property never hides the annotation itself.
static void annot_read_review(fz_context *ctx, AnnotPage *p, pdf_annot *annot, AnnotValues *v) {
    enum pdf_annot_type type = pdf_annot_type(ctx, annot);
    pdf_obj *obj = pdf_annot_obj(ctx, annot);
    pdf_obj *value;
    const char *text;

    v->link_page = -1;
    if (type == PDF_ANNOT_LINE) v->line_start = (int)pdf_annot_line_start_style(ctx, annot);
    if (pdf_annot_has_border_effect(ctx, annot)) {
        v->cloudy = pdf_annot_border_effect(ctx, annot) == PDF_BORDER_EFFECT_CLOUDY ? 1 : 0;
    }
    if (has_border(type) && pdf_annot_has_border(ctx, annot)) {
        v->dashed = pdf_annot_border_style(ctx, annot) == PDF_BORDER_STYLE_DASHED ? 1 : 0;
    }
    if (type == PDF_ANNOT_FREE_TEXT) {
        fz_point callout[3];
        int n = 0, i;
        pdf_annot_callout_line(ctx, annot, callout, &n);
        if (n >= 2 && n <= 3) {
            v->callout = (float *)malloc(sizeof(float) * 2 * (size_t)n);
            if (v->callout == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
            for (i = 0; i < n; i++) {
                fz_point q = point_to_local(p, callout[i]);
                v->callout[2 * i] = q.x;
                v->callout[2 * i + 1] = q.y;
            }
            v->ncallout = n;
        }
    }

    text = pdf_annot_author(ctx, annot);
    v->author = strdup(text ? text : "");
    if (v->author == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");

    // A reply names its parent by a reference, whose object number pdf_to_num gives.
    value = pdf_dict_gets(ctx, obj, "IRT");
    v->in_reply_to = value != NULL ? pdf_to_num(ctx, value) : 0;

    value = pdf_dict_gets(ctx, obj, "State");
    if (value != NULL) {
        const char *name = pdf_to_name(ctx, value);
        int s;
        for (s = 1; s < REVIEW_STATE_COUNT; s++) {
            if (strcmp(name, REVIEW_STATES[s]) == 0) v->state = s;
        }
    }

    if (type == PDF_ANNOT_LINK) link_target_read(ctx, p, obj, v);

    if (type == PDF_ANNOT_STAMP) {
        text = pdf_annot_icon_name(ctx, annot);
        v->stamp_name = strdup(text ? text : "");
        if (v->stamp_name == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
    }

    if (type == PDF_ANNOT_FILE_ATTACHMENT && pdf_annot_has_filespec(ctx, annot)) {
        pdf_obj *fs = pdf_annot_filespec(ctx, annot);
        pdf_filespec_params params;
        fz_buffer *contents = NULL;
        fz_var(contents);
        memset(&params, 0, sizeof(params));
        fz_try(ctx) {
            unsigned char *data = NULL;
            size_t size;
            pdf_get_filespec_params(ctx, fs, &params);
            v->attachment_name = strdup(params.filename ? params.filename : "");
            v->attachment_type = strdup(params.mimetype ? params.mimetype : "");
            if (!p->skip_attachment_bytes) {
                contents = pdf_load_embedded_file_contents(ctx, fs);
                size = fz_buffer_storage(ctx, contents, &data);
                v->attachment_bytes = (unsigned char *)malloc(size > 0 ? size : (size_t)1);
                if (v->attachment_bytes == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                if (size > 0) memcpy(v->attachment_bytes, data, size);
                v->attachment_length = (int)size;
            }
        }
        fz_always(ctx) {
            fz_drop_buffer(ctx, contents);
        }
        fz_catch(ctx) {
            // The audio is left out, and the comment stays with its place and text.
            fz_report_error(ctx);
            v->attachment_length = 0;
        }
    }
}

static void annot_read(fz_context *ctx, AnnotPage *p, pdf_annot *annot, AnnotValues *v) {
    enum pdf_annot_type type = pdf_annot_type(ctx, annot);
    const char *text;
    int n = 0, i;
    float color[4] = {0, 0, 0, 0};

    memset(v, 0, sizeof(*v));
    v->id = pdf_to_num(ctx, pdf_annot_obj(ctx, annot));
    v->type = (int)type;
    rect_to_local(p, annot_rect_of(ctx, p, annot), v->rect);
    v->opacity = pdf_annot_opacity(ctx, annot);

    if (type == PDF_ANNOT_FREE_TEXT) {
        const char *font = NULL;
        pdf_annot_default_appearance(ctx, annot, &font, &v->font_size, &n, color);
    } else {
        pdf_annot_color(ctx, annot, &n, color);
    }
    if (n < 0 || n > 4) n = 0;
    v->ncolor = n;
    memcpy(v->color, color, sizeof(color));

    text = pdf_annot_contents(ctx, annot);
    v->contents = strdup(text ? text : "");
    if (v->contents == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");

    if (has_border(type)) v->border = pdf_annot_border_width(ctx, annot);
    if (has_fill(type)) {
        n = 0;
        pdf_annot_interior_color(ctx, annot, &n, color);
        if (n < 0 || n > 4) n = 0;
        v->ninterior = n;
        memcpy(v->interior, color, sizeof(color));
    }

    if (is_markup_quad(type)) {
        int count = pdf_annot_quad_point_count(ctx, annot);
        v->quads = (float *)malloc(sizeof(float) * 8 * (size_t)(count > 0 ? count : 1));
        if (v->quads == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (i = 0; i < count; i++) {
            fz_quad q = pdf_annot_quad_point(ctx, annot, i);
            fz_point corners[4] = {q.ul, q.ur, q.ll, q.lr};
            int c;
            for (c = 0; c < 4; c++) {
                fz_point l = point_to_local(p, corners[c]);
                v->quads[8 * i + 2 * c] = l.x;
                v->quads[8 * i + 2 * c + 1] = l.y;
            }
        }
        v->nquads = count;
    }

    if (type == PDF_ANNOT_INK) {
        int strokes = pdf_annot_ink_list_count(ctx, annot);
        int total = 0, k, s, at = 0;
        for (s = 0; s < strokes; s++) total += pdf_annot_ink_list_stroke_count(ctx, annot, s);
        v->points = (float *)malloc(sizeof(float) * 2 * (size_t)(total > 0 ? total : 1));
        v->strokes = (int *)malloc(sizeof(int) * (size_t)(strokes > 0 ? strokes : 1));
        if (v->points == NULL || v->strokes == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (s = 0; s < strokes; s++) {
            int count = pdf_annot_ink_list_stroke_count(ctx, annot, s);
            v->strokes[s] = count;
            for (k = 0; k < count; k++) {
                fz_point q = point_to_local(p, pdf_annot_ink_list_stroke_vertex(ctx, annot, s, k));
                v->points[2 * at] = q.x;
                v->points[2 * at + 1] = q.y;
                at++;
            }
        }
        v->npoints = total;
        v->nstrokes = strokes;
    } else if (type == PDF_ANNOT_POLYGON || type == PDF_ANNOT_POLY_LINE) {
        int count = pdf_annot_vertex_count(ctx, annot);
        v->points = (float *)malloc(sizeof(float) * 2 * (size_t)(count > 0 ? count : 1));
        if (v->points == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        for (i = 0; i < count; i++) {
            fz_point q = point_to_local(p, pdf_annot_vertex(ctx, annot, i));
            v->points[2 * i] = q.x;
            v->points[2 * i + 1] = q.y;
        }
        v->npoints = count;
    } else if (type == PDF_ANNOT_LINE) {
        fz_point a, b;
        pdf_annot_line(ctx, annot, &a, &b);
        v->points = (float *)malloc(sizeof(float) * 4);
        if (v->points == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        a = point_to_local(p, a);
        b = point_to_local(p, b);
        v->points[0] = a.x;
        v->points[1] = a.y;
        v->points[2] = b.x;
        v->points[3] = b.y;
        v->npoints = 2;
        v->line_end = (int)pdf_annot_line_end_style(ctx, annot);
    }

    // The review values are read apart from the rest, in their own try: a value MuPDF cannot read leaves its default, and the
    // annotation is still listed.
    fz_try(ctx) {
        annot_read_review(ctx, p, annot, v);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
    }
}

static void annot_values_free(AnnotValues *v) {
    free(v->contents);
    free(v->quads);
    free(v->points);
    free(v->strokes);
    free(v->callout);
    free(v->author);
    free(v->link_uri);
    free(v->stamp_name);
    free(v->attachment_name);
    free(v->attachment_type);
    free(v->attachment_bytes);
    memset(v, 0, sizeof(*v));
}

// Copies a Java float array into a new buffer; `count` is its length. Null when the array is null or memory ran out.
static float *floats_of(JNIEnv *env, jfloatArray array, int *count) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    float *buffer = (float *)malloc(sizeof(float) * (size_t)(n > 0 ? n : 1));
    *count = (int)n;
    if (buffer != NULL && n > 0) (*env)->GetFloatArrayRegion(env, array, 0, n, buffer);
    return buffer;
}

static int *ints_of(JNIEnv *env, jintArray array, int *count) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    int *buffer = (int *)malloc(sizeof(int) * (size_t)(n > 0 ? n : 1));
    *count = (int)n;
    if (buffer != NULL && n > 0) (*env)->GetIntArrayRegion(env, array, 0, n, buffer);
    return buffer;
}

// The UTF-8 bytes of a Java byte array as a NUL-terminated string; null for an empty or missing array.
static char *text_of(JNIEnv *env, jbyteArray array) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    char *text = (char *)malloc((size_t)n + 1);
    if (text == NULL) return NULL;
    if (n > 0) (*env)->GetByteArrayRegion(env, array, 0, n, (jbyte *)text);
    text[n] = '\0';
    return text;
}

static void annot_write_free(AnnotWrite *w) {
    free(w->contents);
    free(w->quads);
    free(w->points);
    free(w->strokes);
    free(w->image);
    memset(w, 0, sizeof(*w));
}

// Copies a Java byte array into a new buffer; `length` is its size. Null when memory ran out.
static unsigned char *bytes_of(JNIEnv *env, jbyteArray array, int *length) {
    jsize n = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    unsigned char *buffer = (unsigned char *)malloc((size_t)(n > 0 ? n : 1));
    *length = (int)n;
    if (buffer != NULL && n > 0) (*env)->GetByteArrayRegion(env, array, 0, n, (jbyte *)buffer);
    return buffer;
}

// Applies the write to `annot`. Only the properties of the annotation's subtype are set; the rectangle comes last, so an ink
// or polygon sets its geometry first and the rectangle is the one the app computed for it.
static void annot_apply(fz_context *ctx, AnnotPage *p, pdf_annot *annot, const AnnotWrite *w) {
    enum pdf_annot_type type = pdf_annot_type(ctx, annot);
    if ((int)type != w->type) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation type does not match the write");
    // A free-text comment is drawn with the standard Helvetica (/Helv below). Text in a script it has no glyphs for would be stored
    // while its appearance showed missing glyphs, so it is refused before anything changes, as a form field's is (A4e-D1). The
    // caller removes a comment it has just created when the write is refused.
    if (type == PDF_ANNOT_FREE_TEXT && w->contents != NULL && !os_standard_font_drawable(w->contents)) {
        fz_throw(ctx, FZ_ERROR_ARGUMENT, "this text uses a script a comment cannot draw yet");
    }

    pdf_set_annot_contents(ctx, annot, w->contents ? w->contents : "");
    pdf_set_annot_opacity(ctx, annot, w->opacity);
    if (type != PDF_ANNOT_FREE_TEXT && type != PDF_ANNOT_STAMP && w->ncolor > 0) {
        pdf_set_annot_color(ctx, annot, w->ncolor, w->color);
    }
    if (type == PDF_ANNOT_STAMP && w->image_length > 0) {
        // The picture becomes the stamp's appearance; MuPDF draws it into the page's appearance stream on the next update.
        fz_buffer *encoded = fz_new_buffer_from_copied_data(ctx, w->image, (size_t)w->image_length);
        fz_image *picture = NULL;
        fz_var(picture);
        fz_try(ctx) {
            picture = fz_new_image_from_buffer(ctx, encoded);
            pdf_set_annot_stamp_image(ctx, annot, picture);
        }
        fz_always(ctx) {
            fz_drop_image(ctx, picture);
            fz_drop_buffer(ctx, encoded);
        }
        fz_catch(ctx) {
            fz_rethrow(ctx);
        }
    }

    if (has_border(type)) pdf_set_annot_border_width(ctx, annot, w->border);
    if (has_fill(type)) pdf_set_annot_interior_color(ctx, annot, w->ninterior, w->interior);

    if (is_markup_quad(type)) {
        fz_quad *quads = (fz_quad *)fz_malloc(ctx, sizeof(fz_quad) * (size_t)(w->nquads > 0 ? w->nquads : 1));
        int i;
        fz_try(ctx) {
            for (i = 0; i < w->nquads; i++) {
                fz_point corners[4];
                int c;
                for (c = 0; c < 4; c++) {
                    corners[c] = point_to_page(p, w->quads[8 * i + 2 * c], w->quads[8 * i + 2 * c + 1]);
                }
                quads[i].ul = corners[0];
                quads[i].ur = corners[1];
                quads[i].ll = corners[2];
                quads[i].lr = corners[3];
            }
            pdf_set_annot_quad_points(ctx, annot, w->nquads, quads);
        }
        fz_always(ctx) {
            fz_free(ctx, quads);
        }
        fz_catch(ctx) {
            fz_rethrow(ctx);
        }
    }

    if (type == PDF_ANNOT_INK) {
        fz_point *points = (fz_point *)fz_malloc(ctx, sizeof(fz_point) * (size_t)(w->npoints > 0 ? w->npoints : 1));
        int i, total = 0;
        fz_try(ctx) {
            // Each count is checked on its own as it is added: a negative count (or one past the points) could otherwise still
            // sum to the total, and MuPDF would read the points past their end for the stroke that claims too many (M2-002).
            for (i = 0; i < w->nstrokes; i++) {
                if (w->strokes[i] < 0 || w->strokes[i] > w->npoints - total) {
                    fz_throw(ctx, FZ_ERROR_ARGUMENT, "an ink stroke claims more points than the ink has");
                }
                total += w->strokes[i];
            }
            if (total != w->npoints) fz_throw(ctx, FZ_ERROR_ARGUMENT, "ink strokes do not add up to its points");
            for (i = 0; i < w->npoints; i++) points[i] = point_to_page(p, w->points[2 * i], w->points[2 * i + 1]);
            pdf_set_annot_ink_list(ctx, annot, w->nstrokes, w->strokes, points);
        }
        fz_always(ctx) {
            fz_free(ctx, points);
        }
        fz_catch(ctx) {
            fz_rethrow(ctx);
        }
    } else if (type == PDF_ANNOT_POLYGON || type == PDF_ANNOT_POLY_LINE) {
        fz_point *vertices = (fz_point *)fz_malloc(ctx, sizeof(fz_point) * (size_t)(w->npoints > 0 ? w->npoints : 1));
        int i;
        fz_try(ctx) {
            for (i = 0; i < w->npoints; i++) vertices[i] = point_to_page(p, w->points[2 * i], w->points[2 * i + 1]);
            pdf_set_annot_vertices(ctx, annot, w->npoints, vertices);
        }
        fz_always(ctx) {
            fz_free(ctx, vertices);
        }
        fz_catch(ctx) {
            fz_rethrow(ctx);
        }
    } else if (type == PDF_ANNOT_LINE) {
        if (w->npoints != 2) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a line has two ends");
        pdf_set_annot_line(ctx, annot,
            point_to_page(p, w->points[0], w->points[1]),
            point_to_page(p, w->points[2], w->points[3]));
        pdf_set_annot_line_start_style(ctx, annot, PDF_ANNOT_LE_NONE);
        pdf_set_annot_line_end_style(ctx, annot, (enum pdf_line_ending)w->line_end);
    }

    if (type == PDF_ANNOT_FREE_TEXT) {
        pdf_set_annot_default_appearance(ctx, annot, "Helv", w->font_size, w->ncolor, w->color);
    }
    if (type == PDF_ANNOT_TEXT) pdf_set_annot_icon_name(ctx, annot, "Note");

    // Every write is a change, so it is dated now (A7b-X01): without /M a reader's comments list shows no date for the comment.
    pdf_set_annot_modification_date(ctx, annot, (int64_t)time(NULL));
    annot_rect_set(ctx, p, annot, rect_to_page(p, w->rect));
}

// A Java byte array holding `length` bytes of `data`, stored at `index` of `out`.
static void store_bytes(JNIEnv *env, jobjectArray out, int index, const void *data, size_t length) {
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    // Out of Java memory (a voice comment's attachment of hundreds of megabytes): the exception is pending, and ART aborts the process
    // on a region write to a NULL array, so the slot is left null (R05-008).
    if (bytes == NULL) return;
    if (length > 0) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)data);
    (*env)->SetObjectArrayElement(env, out, index, bytes);
    (*env)->DeleteLocalRef(env, bytes);
}

// Builds the Java values of one annotation into `out` from `base`. Boxed values and arrays are released as they are stored.
static void annot_store(JNIEnv *env, const AnnotValues *v, jobjectArray out, int base) {
    jclass integer_class = (*env)->FindClass(env, "java/lang/Integer");
    jclass float_class = (*env)->FindClass(env, "java/lang/Float");
    jmethodID int_of = (*env)->GetStaticMethodID(env, integer_class, "valueOf", "(I)Ljava/lang/Integer;");
    jmethodID float_of = (*env)->GetStaticMethodID(env, float_class, "valueOf", "(F)Ljava/lang/Float;");
    jobject value;
    jfloatArray floats;
    jintArray ints;
    jbyteArray bytes;
    size_t length;

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->id);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_ID, value);
    (*env)->DeleteLocalRef(env, value);
    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->type);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_TYPE, value);
    (*env)->DeleteLocalRef(env, value);

    floats = (*env)->NewFloatArray(env, 4);
    if (floats != NULL) (*env)->SetFloatArrayRegion(env, floats, 0, 4, v->rect);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_RECT, floats);
    (*env)->DeleteLocalRef(env, floats);

    floats = (*env)->NewFloatArray(env, v->ncolor);
    if (floats != NULL && v->ncolor > 0) (*env)->SetFloatArrayRegion(env, floats, 0, v->ncolor, v->color);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_COLOR, floats);
    (*env)->DeleteLocalRef(env, floats);

    value = (*env)->CallStaticObjectMethod(env, float_class, float_of, (jfloat)v->opacity);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_OPACITY, value);
    (*env)->DeleteLocalRef(env, value);

    length = strlen(v->contents);
    bytes = (*env)->NewByteArray(env, (jsize)length);
    if (bytes != NULL && length > 0) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)v->contents);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_CONTENTS, bytes);
    (*env)->DeleteLocalRef(env, bytes);

    floats = (*env)->NewFloatArray(env, 8 * v->nquads);
    if (floats != NULL && v->nquads > 0) (*env)->SetFloatArrayRegion(env, floats, 0, 8 * v->nquads, v->quads);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_QUADS, floats);
    (*env)->DeleteLocalRef(env, floats);

    floats = (*env)->NewFloatArray(env, 2 * v->npoints);
    if (floats != NULL && v->npoints > 0) (*env)->SetFloatArrayRegion(env, floats, 0, 2 * v->npoints, v->points);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_POINTS, floats);
    (*env)->DeleteLocalRef(env, floats);

    ints = (*env)->NewIntArray(env, v->nstrokes);
    if (ints != NULL && v->nstrokes > 0) (*env)->SetIntArrayRegion(env, ints, 0, v->nstrokes, v->strokes);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_STROKES, ints);
    (*env)->DeleteLocalRef(env, ints);

    value = (*env)->CallStaticObjectMethod(env, float_class, float_of, (jfloat)v->border);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_BORDER, value);
    (*env)->DeleteLocalRef(env, value);

    floats = (*env)->NewFloatArray(env, v->ninterior);
    if (floats != NULL && v->ninterior > 0) (*env)->SetFloatArrayRegion(env, floats, 0, v->ninterior, v->interior);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_INTERIOR, floats);
    (*env)->DeleteLocalRef(env, floats);

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->line_end);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_LINE_END, value);
    (*env)->DeleteLocalRef(env, value);

    value = (*env)->CallStaticObjectMethod(env, float_class, float_of, (jfloat)v->font_size);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_FONT_SIZE, value);
    (*env)->DeleteLocalRef(env, value);

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->line_start);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_LINE_START, value);
    (*env)->DeleteLocalRef(env, value);

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->cloudy);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_CLOUDY, value);
    (*env)->DeleteLocalRef(env, value);

    floats = (*env)->NewFloatArray(env, 2 * v->ncallout);
    if (floats != NULL && v->ncallout > 0) (*env)->SetFloatArrayRegion(env, floats, 0, 2 * v->ncallout, v->callout);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_CALLOUT, floats);
    (*env)->DeleteLocalRef(env, floats);

    store_bytes(env, out, base + ANNOT_AUTHOR, v->author ? v->author : "", strlen(v->author ? v->author : ""));

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->in_reply_to);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_IN_REPLY_TO, value);
    (*env)->DeleteLocalRef(env, value);

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->state);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_STATE, value);
    (*env)->DeleteLocalRef(env, value);

    store_bytes(env, out, base + ANNOT_LINK_URI, v->link_uri ? v->link_uri : "", strlen(v->link_uri ? v->link_uri : ""));

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->link_page);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_LINK_PAGE, value);
    (*env)->DeleteLocalRef(env, value);

    store_bytes(env, out, base + ANNOT_STAMP_NAME, v->stamp_name ? v->stamp_name : "", strlen(v->stamp_name ? v->stamp_name : ""));
    store_bytes(env, out, base + ANNOT_ATTACHMENT_NAME, v->attachment_name ? v->attachment_name : "",
        strlen(v->attachment_name ? v->attachment_name : ""));
    store_bytes(env, out, base + ANNOT_ATTACHMENT_TYPE, v->attachment_type ? v->attachment_type : "",
        strlen(v->attachment_type ? v->attachment_type : ""));
    store_bytes(env, out, base + ANNOT_ATTACHMENT_BYTES, v->attachment_bytes ? v->attachment_bytes : (const unsigned char *)"",
        v->attachment_bytes && v->attachment_length > 0 ? (size_t)v->attachment_length : 0);

    value = (*env)->CallStaticObjectMethod(env, integer_class, int_of, (jint)v->dashed);
    (*env)->SetObjectArrayElement(env, out, base + ANNOT_DASHED, value);
    (*env)->DeleteLocalRef(env, value);

    (*env)->DeleteLocalRef(env, integer_class);
    (*env)->DeleteLocalRef(env, float_class);
}

// ---------------------------------------------------------------------------------------------------------------------

static jobjectArray annotations_of(JNIEnv *env, jlong handle, jint index, int with_attachment_bytes);

// Every annotation on page `index`, ANNOT_STRIDE objects each, in the order the page lists them. An annotation that MuPDF
// cannot read leaves its slots null, and the Kotlin side skips it; it is never written, so it is not lost.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_annotations(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    return annotations_of(env, handle, index, 1);
}

// The same list, with ANNOT_ATTACHMENT_BYTES left empty for every file attachment (its name and media type are still read): a
// voice comment's audio is no longer copied into the Java heap each time a page is listed (R05-014). attachmentOf reads one.
JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_annotationsWithoutAttachments(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    return annotations_of(env, handle, index, 0);
}

// The bytes of the file attachment annotation `id` on page `index`; an empty array when it carries none, null when it is not on
// the page or cannot be read (the reason in lastError).
JNIEXPORT jbyteArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_attachmentOf(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    fz_buffer *contents = NULL;
    jbyteArray result = NULL;
    int failed = 0;

    memset(&p, 0, sizeof(p));
    fz_var(contents);
    fz_var(result);
    fz_var(failed);
    fz_try(ctx) {
        pdf_annot *annot;
        annot_page_open(ctx, r, index, &p);
        annot = annot_find(ctx, &p, id);
        if (annot == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not on page %d", id, index);
        unsigned char *data = NULL;
        size_t size = 0;
        if (pdf_annot_type(ctx, annot) == PDF_ANNOT_FILE_ATTACHMENT && pdf_annot_has_filespec(ctx, annot)) {
            contents = pdf_load_embedded_file_contents(ctx, pdf_annot_filespec(ctx, annot));
            size = fz_buffer_storage(ctx, contents, &data);
        }
        if (size > (size_t)INT32_MAX) fz_throw(ctx, FZ_ERROR_LIMIT, "the attachment is too large for one array");
        result = (*env)->NewByteArray(env, (jsize)size);
        // Out of Java memory the exception is pending and NULL is returned; no region write is made to a NULL array.
        if (result != NULL && size > 0) (*env)->SetByteArrayRegion(env, result, 0, (jsize)size, (const jbyte *)data);
    }
    fz_always(ctx) {
        fz_drop_buffer(ctx, contents);
        annot_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        failed = 1;
    }
    return failed ? NULL : result;
}

static jobjectArray annotations_of(JNIEnv *env, jlong handle, jint index, int with_attachment_bytes) {
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    AnnotValues *values = NULL;
    int count = 0;
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result;

    memset(&p, 0, sizeof(p));
    p.skip_attachment_bytes = with_attachment_bytes ? 0 : 1;
    fz_var(values);
    fz_var(count);
    fz_try(ctx) {
        int i = 0, entry, entries;
        pdf_obj *annots;
        annot_page_open(ctx, r, index, &p);
        count = annot_count(ctx, &p);
        values = (AnnotValues *)calloc((size_t)(count > 0 ? count : 1), sizeof(AnnotValues));
        if (values == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        // In the order of the page's /Annots, as annot_count counts them: links (link_read) among the others.
        annots = pdf_dict_get(ctx, p.pdf->obj, PDF_NAME(Annots));
        entries = pdf_array_len(ctx, annots);
        for (entry = 0; entry < entries && i < count; entry++) {
            pdf_obj *item = pdf_array_get(ctx, annots, entry);
            pdf_obj *subtype = pdf_dict_get(ctx, item, PDF_NAME(Subtype));
            if (!pdf_is_dict(ctx, item)) continue;
            if (pdf_name_eq(ctx, subtype, PDF_NAME(Popup)) || pdf_name_eq(ctx, subtype, PDF_NAME(Widget))) continue;
            fz_try(ctx) {
                if (is_link_entry(ctx, item)) {
                    link_read(ctx, &p, item, &values[i]);
                } else {
                    // A direct (unnumbered) entry has no id the app could name it by, and is left out, as before.
                    pdf_annot *annot = pdf_to_num(ctx, item) > 0 ? annot_find(ctx, &p, pdf_to_num(ctx, item)) : NULL;
                    if (annot != NULL) annot_read(ctx, &p, annot, &values[i]);
                }
            }
            fz_catch(ctx) {
                fz_report_error(ctx);
                annot_values_free(&values[i]);
                values[i].id = 0;
            }
            i++;
        }
    }
    fz_always(ctx) {
        annot_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        // Keep what was read: the entries not reached are zeroed by calloc and skipped below.
        annot_remember_error(r);
    }

    result = (*env)->NewObjectArray(env, count * ANNOT_STRIDE, object_class, NULL);
    {
        int i;
        for (i = 0; i < count && values != NULL; i++) {
            // A failed allocation leaves the exception pending, and no JNI call but a release may follow it (M2-004); the C
            // copies are still released.
            if (values[i].id != 0 && result != NULL && !(*env)->ExceptionCheck(env)) {
                annot_store(env, &values[i], result, i * ANNOT_STRIDE);
            }
            annot_values_free(&values[i]);
        }
    }
    free(values);
    return result;
}

// A new annotation of `type` on page `index`, with no properties yet: the app states them with `apply`. Returns its object
// number, or 0 when MuPDF refuses the type or the page.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_create(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint type) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    // pdf_create_annot hands back a reference the caller owns (MuPDF 1.18 on); it is dropped below, before the page it
    // points at is, so neither the annotation nor its object outlives the call (M2-001).
    pdf_annot *annot = NULL;
    int id = 0;

    memset(&p, 0, sizeof(p));
    fz_var(id);
    fz_var(annot);
    fz_try(ctx) {
        if (!is_creatable(type)) fz_throw(ctx, FZ_ERROR_ARGUMENT, "this annotation type is not created by the app");
        annot_page_open(ctx, r, index, &p);
        annot = pdf_create_annot(ctx, p.pdf, (enum pdf_annot_type)type);
        // A new comment is dated when it is made (A7b-X01); its later writes move the modification date (annot_apply). Only a
        // markup annotation has a /CreationDate (PDF 32000 12.5.6.2): MuPDF throws for any other subtype, which made every new
        // link fail to be created (DU1). pdf_annot_has_author answers for exactly the markup subtypes.
        int64_t now = (int64_t)time(NULL);
        if (pdf_annot_has_author(ctx, annot)) pdf_set_annot_creation_date(ctx, annot, now);
        pdf_set_annot_modification_date(ctx, annot, now);
        id = pdf_to_num(ctx, pdf_annot_obj(ctx, annot));
    }
    fz_always(ctx) {
        pdf_drop_annot(ctx, annot);
        annot_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        id = 0;
    }
    return (jint)id;
}

// States the whole of annotation `id` on page `index`, then synthesises its appearance. `contents` is UTF-8. The arrays are
// the subtype's geometry in page-local points: quads (8 floats a quad), points (2 floats a point, the strokes' points in
// order), strokes (points per ink stroke). Returns false when MuPDF refuses the write; the document is then unchanged for
// the properties that were not yet applied, and the app reads the page again.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_apply(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jint type, jfloatArray rect, jfloatArray color,
    jfloat opacity, jfloat border, jfloatArray interior, jbyteArray contents, jfloatArray quads, jfloatArray points,
    jintArray strokes, jint lineEnd, jfloat fontSize, jbyteArray image) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    AnnotWrite w;
    float *rect_copy, *color_copy, *interior_copy;
    int nrect = 0, ncolor = 0, ninterior = 0, nquads = 0, npoints = 0, nstrokes = 0;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    memset(&w, 0, sizeof(w));
    rect_copy = floats_of(env, rect, &nrect);
    color_copy = floats_of(env, color, &ncolor);
    interior_copy = floats_of(env, interior, &ninterior);
    // The geometry copies belong to the write from here on, so annot_write_free is the one place that frees them. They were
    // also freed by name after it, a double free that Android's allocator aborts on: every ink stroke closed the app (D5-009).
    w.quads = floats_of(env, quads, &nquads);
    w.points = floats_of(env, points, &npoints);
    w.strokes = ints_of(env, strokes, &nstrokes);
    w.contents = text_of(env, contents);
    w.image = bytes_of(env, image, &w.image_length);

    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *annot;
        int i;
        if (rect_copy == NULL || color_copy == NULL || interior_copy == NULL || w.quads == NULL ||
            w.points == NULL || w.strokes == NULL || w.contents == NULL || w.image == NULL) {
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        }
        if (nrect != 4) fz_throw(ctx, FZ_ERROR_ARGUMENT, "a rectangle has four values");
        w.type = type;
        for (i = 0; i < 4; i++) w.rect[i] = rect_copy[i];
        w.ncolor = ncolor > 4 ? 4 : ncolor;
        for (i = 0; i < w.ncolor; i++) w.color[i] = color_copy[i];
        w.opacity = opacity;
        w.border = border;
        w.ninterior = ninterior > 4 ? 4 : ninterior;
        for (i = 0; i < w.ninterior; i++) w.interior[i] = interior_copy[i];
        w.nquads = nquads / 8;
        w.npoints = npoints / 2;
        w.nstrokes = nstrokes;
        w.line_end = lineEnd;
        w.font_size = fontSize;

        annot_page_open(ctx, r, index, &p);
        annot = annot_find(ctx, &p, id);
        if (annot != NULL) {
            annot_apply(ctx, &p, annot, &w);
        } else {
            pdf_obj *link = link_find(ctx, &p, id);
            if (link == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not on page %d", id, index);
            link_apply(ctx, &p, link, &w);
        }
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        annot_page_close(ctx, &p);
        annot_write_free(&w);
        free(rect_copy);
        free(color_copy);
        free(interior_copy);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Frees the copies a review write holds (a NULL is ignored, so a write built part-way is released too).
static void review_write_free(ReviewWrite *w) {
    free(w->callout);
    free(w->author);
    free(w->link_uri);
    free(w->stamp_name);
    free(w->attachment_name);
    free(w->attachment_type);
    free(w->attachment_bytes);
    memset(w, 0, sizeof(*w));
}

// The review part of a write to a link (its dictionary, link_find): its target, a URI or a page, and its border.
static void link_review_apply(fz_context *ctx, pdf_document *doc, pdf_obj *obj, const ReviewWrite *w) {
    if (w->link_uri != NULL && w->link_uri[0] != '\0') {
        pdf_obj *action = pdf_new_dict(ctx, doc, 2);
        pdf_dict_puts_drop(ctx, action, "S", pdf_new_name(ctx, "URI"));
        pdf_dict_puts_drop(ctx, action, "URI", pdf_new_string(ctx, w->link_uri, strlen(w->link_uri)));
        pdf_dict_puts_drop(ctx, obj, "A", action);
    } else if (w->link_page >= 0) {
        pdf_obj *page = pdf_lookup_page_obj(ctx, doc, w->link_page);
        pdf_obj *dest;
        pdf_obj *action;
        if (page == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "page %d is not in the document", w->link_page);
        dest = pdf_new_array(ctx, doc, 2);
        action = pdf_new_dict(ctx, doc, 2);
        pdf_array_push(ctx, dest, page);
        pdf_array_push_drop(ctx, dest, pdf_new_name(ctx, "Fit"));
        pdf_dict_puts_drop(ctx, action, "S", pdf_new_name(ctx, "GoTo"));
        pdf_dict_puts_drop(ctx, action, "D", dest);
        pdf_dict_puts_drop(ctx, obj, "A", action);
    }

    {
        // A link has no appearance of its own, so its box is drawn from its border: a one point rule in the link's colour, which
        // PDF readers draw round the link's rectangle. /Border is [horizontal radius, vertical radius, width].
        pdf_obj *border = pdf_new_array(ctx, doc, 3);
        pdf_array_push_drop(ctx, border, pdf_new_int(ctx, 0));
        pdf_array_push_drop(ctx, border, pdf_new_int(ctx, 0));
        pdf_array_push_drop(ctx, border, pdf_new_int(ctx, 1));
        pdf_dict_puts_drop(ctx, obj, "Border", border);
    }
}

// Applies the review part of a write to `annot`, after apply has set the rest. Only the properties the subtype carries are set,
// as apply does, so a write never trips MuPDF's subtype checks. A file attachment's bytes are embedded once, when the annotation
// has none yet: a later move or edit of the comment does not embed the audio again.
static void review_apply(fz_context *ctx, AnnotPage *p, pdf_document *doc, pdf_annot *annot, const ReviewWrite *w) {
    enum pdf_annot_type type = pdf_annot_type(ctx, annot);
    pdf_obj *obj = pdf_annot_obj(ctx, annot);

    if (type == PDF_ANNOT_LINE) {
        pdf_set_annot_line_start_style(ctx, annot, (enum pdf_line_ending)w->line_start);
    }
    if (pdf_annot_has_border_effect(ctx, annot)) {
        pdf_set_annot_border_effect(ctx, annot, w->cloudy ? PDF_BORDER_EFFECT_CLOUDY : PDF_BORDER_EFFECT_NONE);
        if (w->cloudy) pdf_set_annot_border_effect_intensity(ctx, annot, 1.0f);
    }
    // A dashed border is the /D border style with the dash array [3 2]. A solid one keeps the style it has, unless it was dashed:
    // then it becomes /S again and loses its dash array, which MuPDF would otherwise still draw.
    if (has_border(type) && pdf_annot_has_border(ctx, annot)) {
        if (w->dashed) {
            pdf_set_annot_border_style(ctx, annot, PDF_BORDER_STYLE_DASHED);
            pdf_clear_annot_border_dash(ctx, annot);
            pdf_add_annot_border_dash_item(ctx, annot, BORDER_DASH_ON);
            pdf_add_annot_border_dash_item(ctx, annot, BORDER_DASH_OFF);
        } else if (pdf_annot_border_style(ctx, annot) == PDF_BORDER_STYLE_DASHED ||
            pdf_annot_border_dash_count(ctx, annot) > 0) {
            pdf_set_annot_border_style(ctx, annot, PDF_BORDER_STYLE_SOLID);
            pdf_clear_annot_border_dash(ctx, annot);
        }
    }
    if (type == PDF_ANNOT_FREE_TEXT && w->ncallout >= 2) {
        fz_point callout[3];
        int i, n = w->ncallout > 3 ? 3 : w->ncallout;
        for (i = 0; i < n; i++) callout[i] = point_to_page(p, w->callout[2 * i], w->callout[2 * i + 1]);
        pdf_set_annot_intent(ctx, annot, PDF_ANNOT_IT_FREETEXT_CALLOUT);
        pdf_set_annot_callout_line(ctx, annot, callout, n);
    }
    pdf_set_annot_author(ctx, annot, w->author ? w->author : "");

    // A reply names its parent by an indirect reference to it; a comment that is not a reply has none.
    if (w->in_reply_to > 0) {
        // A number past the end of the file's objects would write a reference to nothing, which readers drop with the reply.
        if (w->in_reply_to >= pdf_xref_len(ctx, doc)) {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not in the document", w->in_reply_to);
        }
        pdf_dict_puts_drop(ctx, obj, "IRT", pdf_new_indirect(ctx, doc, w->in_reply_to, 0));
    } else {
        pdf_dict_dels(ctx, obj, "IRT");
    }
    if (w->state > 0 && w->state < REVIEW_STATE_COUNT) {
        pdf_dict_puts_drop(ctx, obj, "State", pdf_new_name(ctx, REVIEW_STATES[w->state]));
        pdf_dict_puts_drop(ctx, obj, "StateModel", pdf_new_name(ctx, "Review"));
    } else {
        pdf_dict_dels(ctx, obj, "State");
        pdf_dict_dels(ctx, obj, "StateModel");
    }

    if (type == PDF_ANNOT_LINK) link_review_apply(ctx, doc, obj, w);

    if (type == PDF_ANNOT_STAMP && w->stamp_name != NULL && w->stamp_name[0] != '\0') {
        pdf_set_annot_icon_name(ctx, annot, w->stamp_name);
    }

    if (type == PDF_ANNOT_FILE_ATTACHMENT) {
        pdf_set_annot_icon_name(ctx, annot, "Paperclip");
        // Whether the annotation already carries a file is whether it has an /FS entry. pdf_annot_has_filespec answers whether
        // the subtype may have one, which a file attachment always may, so the audio was never embedded at all (DU1).
        if (w->attachment_bytes != NULL && w->attachment_length > 0 && pdf_dict_get(ctx, obj, PDF_NAME(FS)) == NULL) {
            fz_buffer *contents = fz_new_buffer_from_copied_data(ctx, w->attachment_bytes, (size_t)w->attachment_length);
            pdf_obj *fs = NULL;
            fz_var(fs);
            fz_try(ctx) {
                fs = pdf_add_embedded_file(ctx, doc,
                    w->attachment_name && w->attachment_name[0] ? w->attachment_name : "comment",
                    w->attachment_type && w->attachment_type[0] ? w->attachment_type : "application/octet-stream",
                    contents, (int64_t)time(NULL), (int64_t)time(NULL), 1);
                pdf_set_annot_filespec(ctx, annot, fs);
            }
            fz_always(ctx) {
                pdf_drop_obj(ctx, fs);
                fz_drop_buffer(ctx, contents);
            }
            fz_catch(ctx) {
                fz_rethrow(ctx);
            }
        }
    }
}

// Throws the refusals review_apply makes, before anything is changed: the annotation's type, a reply to an object the file does not
// have, and a link to a page the file does not have. The caller runs it before the geometry is stated, so a review that would be
// refused leaves the annotation where it was (A7b-X02). It changes nothing.
static void review_check(fz_context *ctx, pdf_document *doc, int actual, int type, int in_reply_to, const char *link_uri,
    int link_page) {
    if (actual != type) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation type does not match the review write");
    if (in_reply_to > 0 && in_reply_to >= pdf_xref_len(ctx, doc)) {
        fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not in the document", in_reply_to);
    }
    if (type == PDF_ANNOT_LINK && (link_uri == NULL || link_uri[0] == '\0') && link_page >= pdf_count_pages(ctx, doc)) {
        fz_throw(ctx, FZ_ERROR_ARGUMENT, "page %d is not in the document", link_page);
    }
}

// States the review part of annotation `id` on page `index`, after apply. Returns false when MuPDF refuses the write; the document
// is then unchanged for the review properties not yet applied, and the app reads the page again.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_applyReview(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jint type, jint lineStart, jboolean cloudy, jboolean dashed,
    jfloatArray callout, jbyteArray author, jint inReplyTo, jint state, jbyteArray linkUri, jint linkPage,
    jbyteArray stampName, jbyteArray attachmentName, jbyteArray attachmentType, jbyteArray attachmentBytes) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    ReviewWrite w;
    int ncallout = 0;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    memset(&w, 0, sizeof(w));
    w.callout = floats_of(env, callout, &ncallout);
    w.ncallout = ncallout / 2;
    w.line_start = lineStart;
    w.cloudy = cloudy ? 1 : 0;
    w.dashed = dashed ? 1 : 0;
    w.author = text_of(env, author);
    w.in_reply_to = inReplyTo;
    w.state = state;
    w.link_uri = text_of(env, linkUri);
    w.link_page = linkPage;
    w.stamp_name = text_of(env, stampName);
    w.attachment_name = text_of(env, attachmentName);
    w.attachment_type = text_of(env, attachmentType);
    w.attachment_bytes = bytes_of(env, attachmentBytes, &w.attachment_length);

    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *annot;
        if (w.callout == NULL || w.author == NULL || w.link_uri == NULL || w.stamp_name == NULL ||
            w.attachment_name == NULL || w.attachment_type == NULL || w.attachment_bytes == NULL) {
            fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        }
        annot_page_open(ctx, r, index, &p);
        annot = annot_find(ctx, &p, id);
        if (annot != NULL) {
            if ((int)pdf_annot_type(ctx, annot) != type) {
                fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation type does not match the review write");
            }
            review_apply(ctx, &p, p.doc, annot, &w);
        } else {
            pdf_obj *link = link_find(ctx, &p, id);
            if (link == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not on page %d", id, index);
            if (type != (int)PDF_ANNOT_LINK) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation type does not match the review write");
            link_review_apply(ctx, p.doc, link, &w);
        }
        pdf_update_page(ctx, p.pdf);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        annot_page_close(ctx, &p);
        review_write_free(&w);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Whether applyReview would accept the review part of annotation `id` on page `index`, with this type, reply and link. It changes
// nothing: the caller asks before it states the geometry, so a review MuPDF refuses leaves the annotation where it was (A7b-X02).
// False, with the reason in lastError(), when the annotation is not on the page or the review would be refused.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_checkReview(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id, jint type, jint inReplyTo, jbyteArray linkUri, jint linkPage) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    char *link = NULL;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    link = text_of(env, linkUri);

    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *annot;
        int actual;
        if (link == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        annot_page_open(ctx, r, index, &p);
        annot = annot_find(ctx, &p, id);
        if (annot != NULL) {
            actual = (int)pdf_annot_type(ctx, annot);
        } else if (link_find(ctx, &p, id) != NULL) {
            actual = (int)PDF_ANNOT_LINK;
        } else {
            fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not on page %d", id, index);
        }
        review_check(ctx, p.doc, actual, type, inReplyTo, link, linkPage);
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        annot_page_close(ctx, &p);
        free(link);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// Removes annotation `id` from page `index`. False when the page has no such annotation or MuPDF refuses.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_remove(
    JNIEnv *env, jclass clazz, jlong handle, jint index, jint id) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    AnnotPage p;
    jboolean ok = JNI_FALSE;

    memset(&p, 0, sizeof(p));
    fz_var(ok);
    fz_try(ctx) {
        pdf_annot *annot;
        annot_page_open(ctx, r, index, &p);
        annot = annot_find(ctx, &p, id);
        if (annot != NULL) {
            pdf_delete_annot(ctx, p.pdf, annot);
        } else {
            // A link (link_find) is taken out of the page's /Annots; the page's copy of the array is written, as MuPDF's own
            // delete does, so an array another page shares keeps its entries.
            pdf_obj *annots = pdf_dict_get(ctx, p.pdf->obj, PDF_NAME(Annots));
            int n = pdf_array_len(ctx, annots), i, at = -1;
            for (i = 0; i < n && at < 0; i++) {
                pdf_obj *entry = pdf_array_get(ctx, annots, i);
                if (id > 0 && pdf_to_num(ctx, entry) == id && is_link_entry(ctx, entry)) at = i;
            }
            if (at < 0) fz_throw(ctx, FZ_ERROR_ARGUMENT, "annotation %d is not on page %d", id, index);
            if (pdf_is_indirect(ctx, annots)) {
                annots = pdf_copy_array(ctx, annots);
                pdf_dict_put_drop(ctx, p.pdf->obj, PDF_NAME(Annots), annots);
            }
            pdf_array_delete(ctx, annots, at);
        }
        ok = JNI_TRUE;
    }
    fz_always(ctx) {
        annot_page_close(ctx, &p);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

// The annotations of the page object `page` that MuPDF's bake flattens: every entry of its /Annots except links and form fields,
// which pdf_bake_document leaves where they are (it is asked for annotations and not widgets).
static int page_flattenable_count(fz_context *ctx, pdf_obj *page) {
    pdf_obj *annots = pdf_dict_gets(ctx, page, "Annots");
    int n = pdf_array_len(ctx, annots), i, count = 0;
    for (i = 0; i < n; i++) {
        const char *subtype = pdf_to_name(ctx, pdf_dict_gets(ctx, pdf_array_get(ctx, annots, i), "Subtype"));
        if (strcmp(subtype, "Link") != 0 && strcmp(subtype, "Widget") != 0) count++;
    }
    return count;
}

static int document_flattenable_count(fz_context *ctx, pdf_document *doc) {
    int pages = pdf_count_pages(ctx, doc), i, count = 0;
    for (i = 0; i < pages; i++) count += page_flattenable_count(ctx, pdf_lookup_page_obj(ctx, doc, i));
    return count;
}

// Flattens every annotation of the document (FR-ANN-012, "flatten annotations only"): MuPDF's pdf_bake_document draws each
// annotation's appearance into its page's content and takes the annotation out of the page's /Annots. Links and form fields stay.
// MuPDF reports no failure from the bake itself (it abandons the operation and returns), so the annotations are counted before
// and after: any left means the bake did not finish. Returns how many were flattened, 0 when there were none, or -1 when MuPDF
// refused or stopped part-way; the error is then in lastError, and the app reads the pages again.
JNIEXPORT jint JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_flatten(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    int flattened = -1;

    fz_var(flattened);
    fz_try(ctx) {
        pdf_document *doc = pdf_document_from_fz_document(ctx, r->doc);
        int before, after;
        if (doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
        before = document_flattenable_count(ctx, doc);
        if (before == 0) {
            flattened = 0;
        } else {
            pdf_bake_document(ctx, doc, 1, 0);
            after = document_flattenable_count(ctx, doc);
            if (after != 0) {
                fz_throw(ctx, FZ_ERROR_GENERIC, "%d of %d annotations could not be flattened", after, before);
            }
            flattened = before;
        }
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        flattened = -1;
    }
    return (jint)flattened;
}

// Writes the document's changes into the file it was opened from, appended after the bytes it already has. MuPDF's incremental
// save checks those bytes first, so the original stays a prefix of the file. False when there was nothing to write or MuPDF
// refused; the error is then in lastError.
JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_saveIncremental(
    JNIEnv *env, jclass clazz, jlong handle, jstring path) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    char *file = os_utf8_of(env, path);  // standard UTF-8, as MuPDF and rename() take it (see jni_text.h)
    jboolean ok = JNI_FALSE;
    char *temp = NULL;

    fz_var(ok);
    fz_var(temp);
    fz_try(ctx) {
        pdf_document *doc = pdf_document_from_fz_document(ctx, r->doc);
        pdf_write_options opts = pdf_default_write_options;
        if (doc == NULL) fz_throw(ctx, FZ_ERROR_ARGUMENT, "not a PDF document");
        if (file == NULL) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
        if (!pdf_has_unsaved_changes(ctx, doc)) {
            ok = JNI_FALSE;
        } else if (pdf_was_repaired(ctx, doc)) {
            // MuPDF cannot append to a file it had to repair, so the whole document is written beside it and moved over it.
            // The open document keeps reading the old file through its open descriptor, and every later save of it takes this
            // path again, since it stays repaired. Encryption is kept as it was (PDF_ENCRYPT_KEEP is the default).
            size_t length = strlen(file) + sizeof(".rewrite");
            temp = (char *)fz_malloc(ctx, length);
            snprintf(temp, length, "%s.rewrite", file);
            opts.do_incremental = 0;
            pdf_save_document(ctx, doc, temp, &opts);
            if (rename(temp, file) != 0) fz_throw(ctx, FZ_ERROR_SYSTEM, "could not replace the file with its rewrite");
            ok = JNI_TRUE;
        } else {
            opts.do_incremental = 1;
            pdf_save_document(ctx, doc, file, &opts);
            os_after_incremental_save(ctx, doc);
            ok = JNI_TRUE;
        }
    }
    fz_always(ctx) {
        free(file);
        if (temp != NULL) {
            // A rewrite that did not reach the rename is removed, so a failed save leaves nothing beside the file.
            if (!ok) remove(temp);
            fz_free(ctx, temp);
        }
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        ok = JNI_FALSE;
    }
    return ok;
}

JNIEXPORT jboolean JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_hasUnsavedChanges(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    jboolean dirty = JNI_FALSE;

    fz_var(dirty);
    fz_try(ctx) {
        pdf_document *doc = pdf_document_from_fz_document(ctx, r->doc);
        if (doc != NULL) dirty = pdf_has_unsaved_changes(ctx, doc) ? JNI_TRUE : JNI_FALSE;
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        dirty = JNI_FALSE;
    }
    return dirty;
}

// ---------------------------------------------------------------------------------------------------------------------
// The characters of a page with their structured-text quads (not just their boxes), so a text markup follows the text on a
// rotated or skewed line. Two objects: the code points (int[]) and the quads (float[8] a character). A line ends with the code
// point 10 and an empty quad. Empty when the page cannot be read.

typedef struct {
    int *codes;
    float *quads;
    int count;
    int capacity;
} CharBuffer;

static int char_buffer_push(CharBuffer *b, int code, const float quad[8]) {
    if (b->count == b->capacity) {
        int next = b->capacity > 0 ? b->capacity * 2 : 512;
        int *grown_codes = (int *)realloc(b->codes, sizeof(int) * (size_t)next);
        float *grown_quads;
        if (grown_codes == NULL) return 0;
        b->codes = grown_codes;
        grown_quads = (float *)realloc(b->quads, sizeof(float) * 8 * (size_t)next);
        if (grown_quads == NULL) return 0;
        b->quads = grown_quads;
        b->capacity = next;
    }
    b->codes[b->count] = code;
    memcpy(b->quads + 8 * b->count, quad, sizeof(float) * 8);
    b->count++;
    return 1;
}

JNIEXPORT jobjectArray JNICALL Java_app_openscanner_engine_pdf_mupdf_NativePdfAnnotator_textQuads(
    JNIEnv *env, jclass clazz, jlong handle, jint index) {
    (void)clazz;
    PdfReader *r = (PdfReader *)(intptr_t)handle;
    fz_context *ctx = r->ctx;
    fz_page *page = NULL;
    fz_stext_page *text = NULL;
    fz_point origin;
    CharBuffer buffer;
    float empty[8] = {0, 0, 0, 0, 0, 0, 0, 0};
    jclass object_class = (*env)->FindClass(env, "java/lang/Object");
    jobjectArray result;

    memset(&buffer, 0, sizeof(buffer));
    memset(&origin, 0, sizeof(origin));
    fz_var(page);
    fz_var(text);
    // Grown (realloc'd) inside the try and freed after it: without fz_var a throw could leave a stale copy of its pointers in
    // registers, and the block realloc had already moved would be freed a second time (M2-003).
    fz_var(buffer);
    fz_try(ctx) {
        fz_rect bounds;
        fz_stext_options options;
        page = fz_load_page(ctx, r->doc, index);
        bounds = fz_bound_page(ctx, page);
        origin.x = bounds.x0;
        origin.y = bounds.y0;
        // MuPDF's defaults, as the reader's pageText uses, so a markup is made on the same characters a search finds.
        fz_init_stext_options(ctx, &options);
        text = fz_new_stext_page_from_page(ctx, page, &options);
        {
            fz_stext_block *block;
            for (block = text->first_block; block; block = block->next) {
                fz_stext_line *line;
                if (block->type != FZ_STEXT_BLOCK_TEXT) continue;
                for (line = block->u.t.first_line; line; line = line->next) {
                    fz_stext_char *ch;
                    for (ch = line->first_char; ch; ch = ch->next) {
                        float q[8];
                        fz_point corners[4] = {ch->quad.ul, ch->quad.ur, ch->quad.ll, ch->quad.lr};
                        int c;
                        for (c = 0; c < 4; c++) {
                            q[2 * c] = corners[c].x - origin.x;
                            q[2 * c + 1] = corners[c].y - origin.y;
                        }
                        if (!char_buffer_push(&buffer, ch->c, q)) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                    }
                    if (!char_buffer_push(&buffer, 10, empty)) fz_throw(ctx, FZ_ERROR_SYSTEM, "out of memory");
                }
            }
        }
    }
    fz_always(ctx) {
        fz_drop_stext_page(ctx, text);
        fz_drop_page(ctx, page);
    }
    fz_catch(ctx) {
        annot_remember_error(r);
        buffer.count = 0;
    }
    result = (*env)->NewObjectArray(env, 2, object_class, NULL);
    if (result != NULL) {
        jintArray codes = (*env)->NewIntArray(env, buffer.count);
        jfloatArray quads = (*env)->NewFloatArray(env, 8 * buffer.count);
        // Out of Java memory either array is NULL with the exception pending, and a region write to it would abort the process.
        if (buffer.count > 0 && codes != NULL && quads != NULL) {
            (*env)->SetIntArrayRegion(env, codes, 0, buffer.count, buffer.codes);
            (*env)->SetFloatArrayRegion(env, quads, 0, 8 * buffer.count, buffer.quads);
        }
        (*env)->SetObjectArrayElement(env, result, 0, codes);
        (*env)->SetObjectArrayElement(env, result, 1, quads);
        (*env)->DeleteLocalRef(env, codes);
        (*env)->DeleteLocalRef(env, quads);
    }
    free(buffer.codes);
    free(buffer.quads);
    return result;
}
