/* SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * The reader's handle, shared by the JNI files that serve it (mupdf_read_jni.c, mupdf_tools_jni.c, mupdf_edit_jni.c). A handle is
 * one MuPDF context and the document it opened; the Kotlin side holds it as a Long and never looks inside.
 */
#ifndef OS_MUPDF_READER_H
#define OS_MUPDF_READER_H

#include <stdio.h>

#include "mupdf/fitz.h"

typedef struct {
    fz_context *ctx;
    fz_document *doc;
    /* Set when the document was opened from a descriptor: the duplicate MuPDF reads through, closed after the document. */
    FILE *file;
    char error[256];
} PdfReader;

#endif /* OS_MUPDF_READER_H */
