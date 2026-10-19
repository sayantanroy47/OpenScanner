// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The shared text font of the PDF engine (M1 1.11-03, M3 5.2): one definition, used by the writer for new documents and by
// the editor for existing ones. See text_font.c.

#ifndef OS_TEXT_FONT_H
#define OS_TEXT_FONT_H

#include <jni.h>

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

/** Copies a Java byte[] into a MuPDF buffer. The caller owns the result; a failure throws through [ctx]. */
fz_buffer *os_buffer_of(fz_context *ctx, JNIEnv *env, jbyteArray bytes);

/**
 * Makes the glyphless Type 0 font in [doc] from its parts and returns the indirect reference, owned by the caller. [zeroWidth]
 * is pairs of `first, last` codes that advance nothing. A failure throws through [ctx] after everything made so far is released.
 */
pdf_obj *os_make_text_font(fz_context *ctx, pdf_document *doc, JNIEnv *env, jbyteArray program, jbyteArray cidToGid,
                           jbyteArray toUnicode, jintArray zeroWidth);

#endif
