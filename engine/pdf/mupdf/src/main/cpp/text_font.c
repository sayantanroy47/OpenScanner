// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The shared text font of the PDF engine (M1 1.11-03, M3 5.2).
//
// A Type 0 font over a glyphless TrueType program, so every code point has a defined (empty) glyph and a defined width, and
// the ToUnicode map makes the text extract as what it says. It is made inside the document that will hold it: the writer
// makes it once per new document, and the editor makes it once per document it adds text to.

#include "text_font.h"

fz_buffer *os_buffer_of(fz_context *ctx, JNIEnv *env, jbyteArray bytes) {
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

pdf_obj *os_make_text_font(fz_context *ctx, pdf_document *doc, JNIEnv *env, jbyteArray program, jbyteArray cidToGid,
                           jbyteArray toUnicode, jintArray zeroWidth) {
    fz_buffer *program_buffer = NULL;
    fz_buffer *map_buffer = NULL;
    fz_buffer *unicode_buffer = NULL;
    pdf_obj *file = NULL, *map = NULL, *unicode = NULL, *descriptor = NULL, *cid = NULL, *font = NULL;
    jint *ranges = NULL;
    fz_var(ranges);
    fz_var(program_buffer);
    fz_var(map_buffer);
    fz_var(unicode_buffer);
    fz_var(file);
    fz_var(map);
    fz_var(unicode);
    fz_var(descriptor);
    fz_var(cid);
    fz_var(font);
    fz_try(ctx) {
        program_buffer = os_buffer_of(ctx, env, program);
        map_buffer = os_buffer_of(ctx, env, cidToGid);
        unicode_buffer = os_buffer_of(ctx, env, toUnicode);

        file = pdf_add_new_dict(ctx, doc, 2);
        pdf_dict_put_int(ctx, file, PDF_NAME(Length1), (int64_t)fz_buffer_storage(ctx, program_buffer, NULL));
        pdf_update_stream(ctx, doc, file, program_buffer, 0);

        map = pdf_add_new_dict(ctx, doc, 1);
        pdf_update_stream(ctx, doc, map, map_buffer, 0);

        unicode = pdf_add_new_dict(ctx, doc, 1);
        pdf_update_stream(ctx, doc, unicode, unicode_buffer, 0);

        descriptor = pdf_add_new_dict(ctx, doc, 10);
        pdf_dict_put(ctx, descriptor, PDF_NAME(Type), PDF_NAME(FontDescriptor));
        pdf_dict_put_name(ctx, descriptor, PDF_NAME(FontName), "OpenScannerGlyphless");
        pdf_dict_put_int(ctx, descriptor, PDF_NAME(Flags), 4);
        pdf_obj *box = pdf_dict_put_array(ctx, descriptor, PDF_NAME(FontBBox), 4);
        pdf_array_push_int(ctx, box, 0);
        pdf_array_push_int(ctx, box, 0);
        pdf_array_push_int(ctx, box, 1000);
        pdf_array_push_int(ctx, box, 1000);
        pdf_dict_put_int(ctx, descriptor, PDF_NAME(ItalicAngle), 0);
        pdf_dict_put_int(ctx, descriptor, PDF_NAME(Ascent), 1000);
        pdf_dict_put_int(ctx, descriptor, PDF_NAME(Descent), 0);
        pdf_dict_put_int(ctx, descriptor, PDF_NAME(CapHeight), 1000);
        pdf_dict_put_int(ctx, descriptor, PDF_NAME(StemV), 80);
        pdf_dict_put(ctx, descriptor, PDF_NAME(FontFile2), file);

        cid = pdf_add_new_dict(ctx, doc, 8);
        pdf_dict_put(ctx, cid, PDF_NAME(Type), PDF_NAME(Font));
        pdf_dict_put(ctx, cid, PDF_NAME(Subtype), PDF_NAME(CIDFontType2));
        pdf_dict_put_name(ctx, cid, PDF_NAME(BaseFont), "OpenScannerGlyphless");
        pdf_obj *info = pdf_dict_put_dict(ctx, cid, PDF_NAME(CIDSystemInfo), 3);
        pdf_dict_put_string(ctx, info, PDF_NAME(Registry), "Adobe", 5);
        pdf_dict_put_string(ctx, info, PDF_NAME(Ordering), "Identity", 8);
        pdf_dict_put_int(ctx, info, PDF_NAME(Supplement), 0);
        pdf_dict_put(ctx, cid, PDF_NAME(FontDescriptor), descriptor);
        pdf_dict_put_int(ctx, cid, PDF_NAME(DW), 1000);
        // Codes that advance nothing (combining marks, the second half of a surrogate pair), as /W ranges: first, last, 0.
        jsize pairs = (*env)->GetArrayLength(env, zeroWidth) / 2;
        if (pairs > 0) {
            // Copied out rather than pinned: the pushes below can throw, and a pinned array would then never be released.
            ranges = (jint *)fz_malloc(ctx, sizeof(jint) * 2 * (size_t)pairs);
            (*env)->GetIntArrayRegion(env, zeroWidth, 0, 2 * pairs, ranges);
            pdf_obj *widths = pdf_dict_put_array(ctx, cid, PDF_NAME(W), (int)pairs * 3);
            for (jsize i = 0; i < pairs; i++) {
                pdf_array_push_int(ctx, widths, ranges[2 * i]);
                pdf_array_push_int(ctx, widths, ranges[2 * i + 1]);
                pdf_array_push_int(ctx, widths, 0);
            }
        }
        pdf_dict_put(ctx, cid, PDF_NAME(CIDToGIDMap), map);

        font = pdf_add_new_dict(ctx, doc, 6);
        pdf_dict_put(ctx, font, PDF_NAME(Type), PDF_NAME(Font));
        pdf_dict_put(ctx, font, PDF_NAME(Subtype), PDF_NAME(Type0));
        pdf_dict_put_name(ctx, font, PDF_NAME(BaseFont), "OpenScannerGlyphless");
        pdf_dict_put(ctx, font, PDF_NAME(Encoding), PDF_NAME(Identity_H));
        pdf_obj *descendants = pdf_dict_put_array(ctx, font, PDF_NAME(DescendantFonts), 1);
        pdf_array_push(ctx, descendants, cid);
        pdf_dict_put(ctx, font, PDF_NAME(ToUnicode), unicode);
    }
    fz_always(ctx) {
        fz_free(ctx, ranges);
        fz_drop_buffer(ctx, program_buffer);
        fz_drop_buffer(ctx, map_buffer);
        fz_drop_buffer(ctx, unicode_buffer);
        pdf_drop_obj(ctx, file);
        pdf_drop_obj(ctx, map);
        pdf_drop_obj(ctx, unicode);
        pdf_drop_obj(ctx, descriptor);
        pdf_drop_obj(ctx, cid);
    }
    fz_catch(ctx) {
        pdf_drop_obj(ctx, font);
        fz_rethrow(ctx);
    }
    // The font is the caller's: its reference is returned, not dropped.
    return font;
}
