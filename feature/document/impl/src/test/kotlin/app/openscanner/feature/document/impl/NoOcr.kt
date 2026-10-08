// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import java.io.File

/** An OCR job with no recogniser and nothing recorded: what a document screen test needs when text is not the subject. */
internal fun noOcr(): OcrJob {
    val dispatchers = TestDispatchers(eager = true)
    return OcrJob(
        recognizers = RecognizerRegistry(emptyList()),
        fileStore = FileStore(File("."), File("."), dispatchers),
        save = { OsResult.success(Unit) },
        dispatchers = dispatchers,
    )
}
