// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.SourceMode
import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The identity-photo job from a page of the library to a file a portal accepts (M1 1.20-02, FR-EDT-020).
 *
 * It does the work the screen cannot do for itself: take the picture of a page as the person framed it (no document filter, no
 * auto-straightening), cut it to the preset, put the background behind it, fit the file to the preset's kilobytes, lay out the
 * print sheet, and file the results - as files the person can share, and as a document in the library.
 */
class IdPhotoMaker(
    private val repository: DocumentRepository,
    private val renderer: PageRenderer,
    private val codec: PixelCodec,
    private val exporter: IdPhotoExporter,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
    private val processing: ProcessingRequester = ProcessingRequester.None,
) {
    /** The picture to frame: its pixels, and a JPEG of it the screen can show. */
    class Source(val image: PixelImage, val displayPath: String)

    /** What a run made. */
    class Made(
        val preset: IdPhotoPreset,
        val photo: PixelImage,
        val photoJpeg: ByteArray,
        /** The photograph as a file the person can share. */
        val photoFile: File,
        /** The JPEG quality the file was made at. */
        val quality: Int,
        /** True when the file is within the preset's kilobytes. */
        val fits: Boolean,
        /** True when the file is smaller than the preset's minimum. */
        val belowMinimum: Boolean,
        val sheetJpeg: ByteArray?,
        val sheetFile: File?,
        /** How many copies are on the sheet. */
        val copies: Int,
        val backgroundReplaced: Boolean,
        val backgroundFailure: BackgroundReplacer.Failure?,
    )

    /** The whole picture of [pageId], turned as the page is turned, with no filter, clean-up or crop. */
    suspend fun load(pageId: PageId): OsResult<Source> = withContext(dispatchers.io) {
        val page = repository.page(pageId) ?: return@withContext OsResult.failure(OsError.NotFound)
        val plain = page.recipe.copy(
            // The whole picture, not the page the detector found in it: a portrait has no page to crop to.
            quad = Quad.FULL,
            straighten = 0f,
            filter = FilterRef(FilterIds.ORIGINAL),
            adjust = Recipe().adjust,
            ops = emptyList(),
            unknownOps = emptyList(),
            pageSize = Recipe().pageSize,
        )
        val rendered = renderer.render(page.copy(recipe = plain)).getOrNull()
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_unreadable"))
        val bytes = runCatching { File(rendered.path).readBytes() }.getOrNull()
            ?: return@withContext OsResult.failure(OsError.NotFound)
        val image = codec.decode(bytes) ?: return@withContext OsResult.failure(OsError.Failed("idphoto_unreadable"))
        OsResult.success(Source(image, rendered.path))
    }

    /** Cuts [crop] out of [source] for [preset], with [background], and makes the file and, if asked, the sheet. */
    suspend fun make(
        source: PixelImage,
        crop: CropRect,
        preset: IdPhotoPreset,
        background: BackgroundChoice,
        sheet: PrintSheet.Sheet?,
    ): OsResult<Made> = withContext(dispatchers.io) {
        val rendered = IdPhotoRenderer.render(source, crop, preset, background)
        val exported = exporter.export(rendered.image, preset)
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_encode"))
        val photoFile = fileStore.sharedFile("${preset.id}.jpg")
        fileStore.writeAtomically(photoFile, exported.jpeg).getOrNull()
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_write"))

        var sheetJpeg: ByteArray? = null
        var sheetFile: File? = null
        var copies = 0
        if (sheet != null) {
            val layout = PrintSheet.layout(preset, sheet)
            if (layout != null) {
                val printed = PrintSheet.render(rendered.image, layout)
                val jpeg = codec.encode(printed, SHEET_QUALITY)
                if (jpeg != null) {
                    val file = fileStore.sharedFile("${preset.id}-${sheet.name.lowercase()}.jpg")
                    if (fileStore.writeAtomically(file, jpeg).getOrNull() != null) {
                        sheetJpeg = jpeg
                        sheetFile = file
                        copies = layout.count
                    }
                }
            }
        }
        OsResult.success(
            Made(
                preset = preset,
                photo = rendered.image,
                photoJpeg = exported.jpeg,
                photoFile = photoFile,
                quality = exported.quality,
                fits = exported.fits,
                belowMinimum = exported.belowMinimum,
                sheetJpeg = sheetJpeg,
                sheetFile = sheetFile,
                copies = copies,
                backgroundReplaced = rendered.backgroundReplaced,
                backgroundFailure = rendered.backgroundFailure,
            ),
        )
    }

    /** Files [made] as a document in the library: the photograph, then the sheet. The pages keep their pixels exactly. */
    suspend fun saveToLibrary(made: Made, title: String): OsResult<DocumentId> = withContext(dispatchers.io) {
        val document = repository.create(
            title = title,
            sourceMode = SourceMode.PHOTO,
            docType = DocumentType.PHOTO,
            isDraft = false,
        )
        val pictures = listOfNotNull(
            Triple(made.photoJpeg, made.photo.width, made.photo.height),
            made.sheetJpeg?.let { jpeg -> codec.decode(jpeg)?.let { Triple(jpeg, it.width, it.height) } },
        )
        for ((jpeg, width, height) in pictures) {
            val page = repository.addPageFromBytes(document.id, jpeg, width, height).getOrNull()
            if (page == null) {
                repository.purge(document.id)
                return@withContext OsResult.failure(OsError.Failed("idphoto_write"))
            }
            // The pixels are exactly what the portal wants: no document filter, no straightening, no turning.
            repository.updateRecipe(
                page.id,
                page.recipe.copy(filter = FilterRef(FilterIds.ORIGINAL), orientationChecked = true),
            )
        }
        processing.request(document.id)
        OsResult.success(document.id)
    }

    private companion object {
        const val SHEET_QUALITY = 92
    }
}
