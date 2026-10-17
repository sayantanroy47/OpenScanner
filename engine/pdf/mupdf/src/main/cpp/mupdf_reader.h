// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The handle the PDF reader and the annotation layer share (M3 3.1, M3 3.3). One handle is one open document: its MuPDF
// context, the document, and the message of the last error. The Kotlin side owns the handle through its document actor, so
// the functions that take it are never called from two threads at once.

#ifndef OS_PDF_MUPDF_READER_H
#define OS_PDF_MUPDF_READER_H

#include <stdio.h>

#include "mupdf/fitz.h"

typedef struct {
    fz_context *ctx;
    fz_document *doc;
    /* Set when the document was opened from a descriptor: the duplicate MuPDF reads through, closed after the document. */
    FILE *file;
    char error[256];
} PdfReader;

#endif  // OS_PDF_MUPDF_READER_H
