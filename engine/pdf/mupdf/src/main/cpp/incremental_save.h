// SPDX-License-Identifier: AGPL-3.0-or-later
//
// What every incremental save of a document that stays open does after MuPDF's pdf_save_document returns.

#ifndef OS_PDF_INCREMENTAL_SAVE_H
#define OS_PDF_INCREMENTAL_SAVE_H

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// MuPDF's incremental save keeps the first doc->file_size bytes of the file, truncates the file there and appends the changes
// made since the last save; it marks those changes saved but leaves file_size at the size the file had when it was opened. A
// second save of the same open document therefore cut off the first save's update and wrote only the newer changes, with a /Prev
// pointing past the end of the file: every change the first save had written was lost (DU1: annotate, save, annotate again, save,
// and the first annotations were gone on the next open). The document's file is the saved file now, so its size is taken again.
// Called only after a save to the file the document reads from succeeded.
static inline void os_after_incremental_save(fz_context *ctx, pdf_document *doc) {
    if (doc == NULL || doc->file == NULL) return;
    fz_seek(ctx, doc->file, 0, SEEK_END);
    doc->file_size = fz_tell(ctx, doc->file);
}

#endif  // OS_PDF_INCREMENTAL_SAVE_H
