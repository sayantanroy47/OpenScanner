/* SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * The reader's handle, shared by the JNI files that serve it (mupdf_read_jni.c and mupdf_tools_jni.c). A handle is one MuPDF
 * context and the document it opened; the Kotlin side holds it as a Long and never looks inside.
 */
#ifndef OS_MUPDF_READER_H
#define OS_MUPDF_READER_H

#include "mupdf/fitz.h"

typedef struct {
    fz_context *ctx;
    fz_document *doc;
    char error[256];
} PdfReader;

#endif /* OS_MUPDF_READER_H */
