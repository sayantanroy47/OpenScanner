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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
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
    /** Finds the faces to frame the picture on; null when the picture is framed by hand only (A12c-315). */
    private val faceFinder: FaceFinder? = null,
) {
    /**
     * The picture to frame: its pixels, a JPEG of it the screen can show, and the faces found in it when a finder is given. [faces] is null
     * when no finder was given or it could not look, so the screen can tell those apart from a picture with no face.
     */
    class Source(val image: PixelImage, val displayPath: String, val faces: List<Face>? = null)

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
        /** The sheet's size in pixels, so that filing it needs no decode of a picture the size of a page; 0 with no sheet. */
        val sheetWidth: Int,
        val sheetHeight: Int,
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
        // The unturned variant is not the page's own render, so it does not replace that render and prune it away (A2-C02).
        val rendered = renderer.render(page.copy(recipe = plain), current = false).getOrNull()
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_unreadable"))
        val bytes = runCatching { File(rendered.path).readBytes() }.getOrNull()
            ?: return@withContext OsResult.failure(OsError.NotFound)
        // Decoded no larger than the cap, so a large photograph is never held at full size (CROSS-X8c-6).
        val decoded = codec.decode(bytes, MAX_SOURCE_EDGE)
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_unreadable"))
        val image = IdPhotoRenderer.capLongEdge(decoded, MAX_SOURCE_EDGE)
        // A finder that throws is a finder that could not look: the picture still opens and the frame is set by hand. Losing the picture
        // to a fault in the detector would take the whole photograph away (A12d-003).
        val faces = faceFinder?.let { finder ->
            try {
                finder.find(image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        // A render larger than the cap was cut down by the decode above, so the copy below is what the screen shows.
        val capped = maxOf(rendered.widthPx, rendered.heightPx) > MAX_SOURCE_EDGE
        if (!capped) return@withContext OsResult.success(Source(image, rendered.path, faces))
        // A capped copy is what the screen draws as well as what the crop cuts, so the picture shown and the crop agree. It is kept
        // beside the page, not in the share folder: it is a working copy.
        val jpeg = codec.encode(image, SOURCE_QUALITY)
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_unreadable"))
        val copy = File(fileStore.pageDir(page.documentId, page.id), "idphoto-source.jpg")
        fileStore.writeAtomically(copy, jpeg).getOrNull()
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_write"))
        OsResult.success(Source(image, copy.absolutePath, faces))
    }

    /** Cuts [crop] out of [source] for [preset], with [background], and makes the file and, if asked, the sheet. */
    /**
     * The framing preview of [source] on [background], drawn off the main thread on this maker's own dispatcher, so the screen's
     * view model never names a dispatcher of its own (a hard-coded one outlived its test and failed the next).
     */
    suspend fun preview(source: PixelImage, background: BackgroundChoice): PixelImage =
        withContext(dispatchers.default) { IdPhotoRenderer.preview(source, background) }

    suspend fun make(
        source: PixelImage,
        crop: CropRect,
        preset: IdPhotoPreset,
        background: BackgroundChoice,
        sheet: PrintSheet.Sheet?,
    ): OsResult<Made> = withContext(dispatchers.io) {
        val rendered = IdPhotoRenderer.render(source, crop, preset, background)
        // The cut and the background are the long part and cannot stop half way; a screen that has gone by then must not have
        // its files written, or overwrite the ones a newer run made.
        ensureActive()
        val exported = exporter.export(rendered.image, preset)
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_encode"))
        ensureActive()
        val photoFile = fileStore.sharedFile("${preset.id}.jpg")
        fileStore.writeAtomically(photoFile, exported.jpeg).getOrNull()
            ?: return@withContext OsResult.failure(OsError.Failed("idphoto_write"))

        var sheetJpeg: ByteArray? = null
        var sheetFile: File? = null
        var copies = 0
        var sheetWidth = 0
        var sheetHeight = 0
        if (sheet != null) {
            val layout = PrintSheet.layout(preset, sheet)
            if (layout != null) {
                val printed = PrintSheet.render(rendered.image, layout)
                // The sheet carries the preset's dpi too, so a print from the shared file comes out at the copies' true size.
                val jpeg = codec.encode(printed, SHEET_QUALITY)?.let { JpegDensity.withDpi(it, preset.dpi) }
                if (jpeg != null) {
                    val file = fileStore.sharedFile("${preset.id}-${sheet.name.lowercase()}.jpg")
                    if (fileStore.writeAtomically(file, jpeg).getOrNull() != null) {
                        sheetJpeg = jpeg
                        sheetFile = file
                        copies = layout.count
                        sheetWidth = printed.width
                        sheetHeight = printed.height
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
                sheetWidth = sheetWidth,
                sheetHeight = sheetHeight,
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
            made.sheetJpeg?.takeIf { made.sheetWidth > 0 && made.sheetHeight > 0 }
                ?.let { jpeg -> Triple(jpeg, made.sheetWidth, made.sheetHeight) },
        )
        try {
            for ((jpeg, width, height) in pictures) {
                val page = repository.addPageFromBytes(document.id, jpeg, width, height).getOrNull()
                if (page == null) {
                    repository.purge(document.id)
                    return@withContext OsResult.failure(OsError.Failed("idphoto_write"))
                }
                // The pixels are exactly what the portal wants: no document filter, no straightening, no turning. A recipe that did not
                // save would leave the default filter on the page, so that is a failed save, not a success with the wrong pixels.
                val filed = repository.updateRecipe(
                    page.id,
                    page.recipe.copy(filter = FilterRef(FilterIds.ORIGINAL), orientationChecked = true),
                )
                if (filed.getOrNull() == null) {
                    repository.purge(document.id)
                    return@withContext OsResult.failure(OsError.Failed("idphoto_write"))
                }
            }
        } catch (cancelled: CancellationException) {
            // A cancelled save still removes the half-filed picture, so no empty photo is left in the library (A12d-004).
            withContext(NonCancellable) { repository.purge(document.id) }
            throw cancelled
        } catch (_: Exception) {
            repository.purge(document.id)
            return@withContext OsResult.failure(OsError.Failed("idphoto_write"))
        }
        processing.request(document.id)
        OsResult.success(document.id)
    }

    private companion object {
        const val SHEET_QUALITY = 92

        /** The longest edge a picture is worked from. A 50-megapixel photograph kept at full size is 150 MB before a crop is cut (A12c-316). */
        const val MAX_SOURCE_EDGE = 4096
        const val SOURCE_QUALITY = 95
    }
}
