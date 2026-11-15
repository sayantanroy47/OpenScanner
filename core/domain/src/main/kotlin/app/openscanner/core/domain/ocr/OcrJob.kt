// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.model.Recipe
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrFrameMapping
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRegion
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrText
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.ocr.UnreadScript
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Recognising a page's text, and keeping the result (ARD 9, FR-OCR-001).
 *
 * The job's discipline is that a page is recognised **once** per engine, per language and per render.
 * All three matter:
 *
 * - a new engine or version changes what the text would be, so the recorded one is not reused;
 * - a new language changes it too, and a user who adds Spanish wants the pages re-read;
 * - a new *render* changes it most of all, because OCR reads the render and the render changes when the
 *   crop does. Reusing a result across crops would attach a page's text to the wrong part of it.
 *
 * The result is written to `ocr.json` and the row records the path and the statistics, so a library list
 * never reads a page's worth of words (ARD 7.3).
 */
class OcrJob(
    private val recognizers: RecognizerRegistry,
    private val fileStore: FileStore,
    private val save: OcrSaver,
    private val dispatchers: AppDispatchers,
    /** The languages to try, most preferred first. Empty means the engine's own default. */
    private val languageTags: () -> List<String> = { emptyList() },
    /**
     * Whether text recognition is switched on in Settings. Off, no reading runs at all - from the capture, the backfill, or a
     * page's own sheet - and the text already recorded stays where it is.
     */
    private val enabled: suspend () -> Boolean = { true },
    /**
     * The picture to read instead of the render, for a page whose look destroys text (Black & White, R4 OCRSRC); null, or a
     * null answer, reads the render. The page's text is still of its render: it is stamped and kept against the render's file.
     */
    private val readingPicture: OcrReadingPicture? = null,
) {
    /** One lock per page, so passes and corrections for the same page are written one after another. */
    private val pageLocks = ConcurrentHashMap<String, Mutex>()

    /** True when this build has no recogniser, which the UI reports as "text recognition unavailable". */
    val isAvailable: Boolean get() = !recognizers.isEmpty

    /** True when text recognition is switched on, which the backfill asks before it looks for pages to read. */
    suspend fun isEnabled(): Boolean = enabled()

    /**
     * Recognises [page] from its render, or returns the recorded result when it is still current.
     *
     * Passes for one page run one at a time. A request that arrives while the page is being read waits for that pass,
     * then finds the result it recorded and returns it, so a page that is asked for twice is read once.
     *
     * @param force re-runs even when a result exists; the page details sheet's "recognise again" uses it.
     */
    suspend fun recognize(page: Page, force: Boolean = false): OsResult<OcrPageResult> =
        withContext(dispatchers.io) {
            if (!isEnabled()) return@withContext whileOff(page)
            val recognizer = recognizers.active()
                ?: return@withContext OsResult.failure(OsError.Failed("ocr_unavailable"))

            val renderPath = page.renderPath ?: page.originalPath
            val render = File(renderPath)
            if (!render.isFile) {
                return@withContext OsResult.failure(OsError.NotFound)
            }
            pageLock(page).withLock {
                recognizeLocked(page, recognizer, render, force)
            }
        }

    /** The body of [recognize], run while the page's lock is held. */
    private suspend fun recognizeLocked(
        page: Page,
        recognizer: TextRecognizer,
        render: File,
        force: Boolean,
    ): OsResult<OcrPageResult> {
        val languages = languageTags()

        val recorded = if (force) null else readRecorded(page)
        // A result is of the render it was read from: when the crop, the turn or the filter changed since, the
        // render is newer than the text and the text no longer describes it.
        val current =
            recorded != null && fileStore.ocrFile(page.documentId, page.id).lastModified() >= render.lastModified()
        if (recorded != null && current &&
            recorded.engine == recognizer.engine &&
            recorded.engineVersion == recognizer.engineVersion &&
            (languages.isEmpty() || recorded.languageTag in languages) &&
            !needsAnotherTry(recorded, languages)
        ) {
            return OsResult.success(recorded)
        }

        // A person's correction outranks a fresh pass. Anything else would silently discard work
        // the user did by hand, which is the one thing an OCR re-run must never do.
        if (recorded != null && recorded.userEdited && !force) {
            return OsResult.success(recorded)
        }

        val bytes = pictureToRead(page, render) ?: runCatching { render.readBytes() }.getOrElse { throwable ->
            return OsResult.failure(OsError.Failed("error_page_unreadable", throwable))
        }
        val outcome = recognizer.recognize(
            OcrRequest(jpeg = bytes, pageId = page.id.value, languageTags = languages),
        )

        val result = when (outcome) {
            is OcrOutcome.Recognised -> {
                outcome.result
            }

            OcrOutcome.NoText -> {
                OcrPageResult.empty(
                    pageId = page.id.value,
                    languageTag = languages.firstOrNull().orEmpty(),
                    engine = recognizer.engine,
                    engineVersion = recognizer.engineVersion,
                )
            }

            is OcrOutcome.Failed -> {
                OsLog.w("Ocr", "page not read: ${outcome.reasonKey}")
                return OsResult.failure(
                    OsError.Engine(recognizer.engine, outcome.reasonKey, outcome.cause),
                )
            }
        }

        // The pass took a while, and a correction may have been saved for this page meanwhile. A correction is newer than
        // the pass that was reading the page, so it is kept and the pass's text is dropped. Not for a forced pass: that is the
        // person asking for the correction to be read again, and keeping it made "Recognise again" do nothing on a corrected page.
        if (!force) readRecorded(page)?.takeIf { it.userEdited }?.let { return OsResult.success(it) }
        persist(page, result)
        return OsResult.success(result)
    }

    /**
     * The tone picture of a page whose render is bilevel, or null to read the render. A picture that fails to draw is not a failed
     * read: the render is still there to read.
     */
    private suspend fun pictureToRead(page: Page, render: File): ByteArray? {
        val source = readingPicture ?: return null
        return try {
            source.bytesFor(page, render)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w("Ocr", "tone picture not drawn: ${failure.javaClass.simpleName}")
            null
        }
    }

    private fun pageLock(page: Page): Mutex = pageLocks.computeIfAbsent(page.id.value) { Mutex() }

    /**
     * What a page gets while recognition is off: the text recorded for it, whatever engine made it, or none. None is
     * reported as the engine being unavailable, which the pipeline treats as a page with no text rather than a failure.
     */
    private suspend fun whileOff(page: Page): OsResult<OcrPageResult> =
        readRecorded(page)?.let { OsResult.success(it) } ?: OsResult.failure(OsError.Failed("ocr_unavailable"))

    /**
     * Reads a page's recorded result, or null when there is none or it is unreadable.
     *
     * A result that is not a correction is of the render it was read from, so when the render has been changed since
     * (a crop, a turn) it is treated as no result: exported or searched text must not be pinned to boxes that were
     * read from a different picture. A correction is the person's own words, so it is kept whatever the render. When the
     * render is newer, its boxes are carried over to the new picture if the change was a crop or a turn ([placedOn], A3-010);
     * a word whose box cannot be placed has no place, not a wrong one, so the text stays searchable and exportable, and no
     * layer or highlight is drawn over the wrong part of the new picture.
     */
    suspend fun readRecorded(page: Page): OcrPageResult? = withContext(dispatchers.io) {
        val file = fileStore.ocrFile(page.documentId, page.id)
        if (!file.isFile) return@withContext null
        val text = runCatching { file.readText() }.getOrNull() ?: return@withContext null
        val recorded = OcrDocumentCodec.decode(text) ?: return@withContext null
        val render = File(page.renderPath ?: page.originalPath)
        val stale = file.lastModified() < render.lastModified()
        when {
            !stale -> recorded
            !recorded.userEdited -> null
            else -> placedOn(recorded, page.recipe)
        }
    }

    /**
     * A correction whose render is newer, with its boxes placed on the picture [recipe] now renders (A3-010).
     *
     * The boxes were placed on the picture the correction was saved from, which [OcrPageResult.frame] names. When that frame and
     * the current one are both known, each corner goes through the mapping between them, and a word whose centre falls off
     * the new picture loses its box. Otherwise (no frame recorded, or a straightening or edit since) the words lose their boxes,
     * as they always did.
     */
    private fun placedOn(recorded: OcrPageResult, recipe: Recipe): OcrPageResult {
        val to = OcrFrames.of(recipe)
        val map = recorded.frame?.let { from -> to?.let { OcrFrameMapping.between(from, it) } }
        if (map == null) {
            return recorded.copy(
                lines = recorded.lines.map { line -> line.copy(words = line.words.map { it.copy(corners = emptyList()) }) },
            )
        }
        return recorded.copy(
            frame = to,
            lines = recorded.lines.map { line ->
                line.copy(words = line.words.map { word -> word.copy(corners = placeCorners(word.corners, map)) })
            },
        )
    }

    /** A box's corners on the new picture, or none when a corner cannot be placed or the box's centre is off the picture. */
    private fun placeCorners(corners: List<Point>, toNewPicture: (Point) -> Point?): List<Point> {
        if (corners.isEmpty()) return corners
        val mapped = corners.map { toNewPicture(it) ?: return emptyList() }
        val centreX = mapped.sumOf { it.x.toDouble() } / mapped.size
        val centreY = mapped.sumOf { it.y.toDouble() } / mapped.size
        return if (centreX in 0.0..1.0 && centreY in 0.0..1.0) mapped else emptyList()
    }

    /**
     * The stamp of a page's recorded text: when its file last changed and how long it is. A reader that keeps something worked
     * out from the text (a page's grade) can key it on this stamp, so the kept value is current exactly while the text is. A
     * page with no text has the stamp of a file that is not there.
     */
    suspend fun resultStamp(page: Page): Pair<Long, Long> = withContext(dispatchers.io) {
        val file = fileStore.ocrFile(page.documentId, page.id)
        file.lastModified() to file.length()
    }

    /**
     * Reads one part of a page again (M1 1.21-02), for the proofreading screen's "read this again": the recogniser is asked for
     * [region] only, and what it finds is returned **without being recorded**. The words come back placed on the whole page.
     */
    suspend fun readRegion(page: Page, region: OcrRegion): OsResult<OcrPageResult> = withContext(dispatchers.io) {
        if (!isEnabled()) return@withContext OsResult.failure(OsError.Failed("ocr_unavailable"))
        val recognizer = recognizers.active()
            ?: return@withContext OsResult.failure(OsError.Failed("ocr_unavailable"))
        val render = File(page.renderPath ?: page.originalPath)
        if (!render.isFile) return@withContext OsResult.failure(OsError.NotFound)
        // The region is a fraction of the page, so it is the same part of the tone picture as of the render.
        val bytes = pictureToRead(page, render) ?: runCatching { render.readBytes() }.getOrNull()
            ?: return@withContext OsResult.failure(OsError.NotFound)
        val outcome = recognizer.recognize(
            OcrRequest(jpeg = bytes, pageId = page.id.value, languageTags = languageTags(), region = region),
        )
        when (outcome) {
            is OcrOutcome.Recognised -> OsResult.success(outcome.result)

            OcrOutcome.NoText -> OsResult.success(
                OcrPageResult.empty(
                    pageId = page.id.value,
                    languageTag = languageTags().firstOrNull().orEmpty(),
                    engine = recognizer.engine,
                    engineVersion = recognizer.engineVersion,
                ),
            )

            is OcrOutcome.Failed -> OsResult.failure(
                OsError.Engine(recognizer.engine, outcome.reasonKey, outcome.cause),
            )
        }
    }

    /** The version of the engine that would read a page now, or null when this build has none. Backfill compares against it. */
    val engineVersion: String? get() = recognizers.active()?.engineVersion

    /** The languages a page is read in: the ones the person chose, or empty for the engine's default. */
    fun languages(): List<String> = languageTags()

    /** A page's text, in reading order, or an empty string when it has none. */
    suspend fun textOf(page: Page): String = readRecorded(page)?.let { OcrText.of(it) }.orEmpty()

    /**
     * What [page]'s recorded reading says about its script (round 4, O2): set when the page is in a script the recogniser did not
     * read, so a screen says it needs another language instead of "no text". Null for a page with text, with no text, or not read.
     *
     * Cheap enough for a whole document: such a record has no lines, so only a file under [UNREAD_RECORD_BYTES] is decoded, and a
     * page with text is never read for this.
     */
    suspend fun unreadScriptOf(page: Page): UnreadScript? = withContext(dispatchers.io) {
        val file = fileStore.ocrFile(page.documentId, page.id)
        if (!file.isFile || file.length() > UNREAD_RECORD_BYTES) return@withContext null
        readRecorded(page)?.unreadScript
    }

    /**
     * The pages of [pages] whose recorded reading says they are in a script the recogniser did not read. Those that were read in
     * other languages than are asked for now (a language was added since) are read again first, so a page whose language was just
     * added comes back with its text instead of the notice. Returns the pages still unread, with what is known of their script.
     */
    suspend fun unreadScriptPages(pages: List<Page>): Map<PageId, UnreadScript> = withContext(dispatchers.io) {
        val unread = LinkedHashMap<PageId, UnreadScript>()
        for (page in pages) {
            val recorded = unreadScriptOf(page) ?: continue
            val now = if (isEnabled() && recorded.languages.toSet() != languageTags().toSet()) {
                // A read that failed leaves the page as it was recorded: unread.
                val again = recognize(page)
                if (again.isSuccess) again.getOrNull()?.unreadScript else recorded
            } else {
                recorded
            }
            if (now != null) unread[page.id] = now
        }
        unread
    }

    /**
     * True when [recorded] is a page in an unread script that was tried in other languages than [languages]: a language added since
     * may be the page's own, so the recorded "unread" is not the last word on it.
     */
    private fun needsAnotherTry(recorded: OcrPageResult, languages: List<String>): Boolean {
        val unread = recorded.unreadScript ?: return false
        return unread.languages.toSet() != languages.toSet()
    }

    /**
     * Marks a page's text as corrected.
     *
     * The flag is what stops the next pass overwriting a person's edit, so it is set by the editor and
     * never cleared by OCR itself. The write waits for a pass that is reading the same page, so the correction is
     * the last word on the page's text.
     */
    suspend fun markEdited(page: Page, result: OcrPageResult): OsResult<Unit> =
        // The boxes of a correction are on the picture the page renders now, so that picture is recorded with them (A3-010).
        // Words a person typed on a page in an unread script are that page's text now, so the page is no longer unread.
        pageLock(page).withLock {
            persist(page, result.copy(userEdited = true, frame = OcrFrames.of(page.recipe), unreadScript = null))
        }

    private suspend fun persist(page: Page, result: OcrPageResult): OsResult<Unit> =
        withContext(dispatchers.io) {
            val target = fileStore.ocrFile(page.documentId, page.id)
            val written = fileStore.writeText(target, OcrDocumentCodec.encode(result))
            written.errorOrNull()?.let { error -> return@withContext OsResult.failure<Unit>(error) }
            // The row carries the statistics a *list* needs, so a library of a thousand pages never
            // reads a thousand word lists to show a confidence badge.
            save.save(
                OcrRecord(
                    pageId = page.id.value,
                    engine = result.engine,
                    engineVersion = result.engineVersion,
                    languageTag = result.languageTag,
                    resultPath = target.absolutePath,
                    meanConfidence = result.meanConfidence,
                    userEdited = result.userEdited,
                    text = result.text,
                ),
            )
        }

    /**
     * Recognises every page of a document, in order, **and carries on past a page that fails**: one unreadable page
     * must not leave the other ninety-nine without text. The result is the count of pages read, or - when some failed -
     * the first failure, after every page has had its turn, so a retry knows there is something to retry.
     */
    suspend fun recognizeAll(
        pages: List<Page>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): OsResult<Int> = withContext(dispatchers.io) {
        var recognised = 0
        var firstFailure: OsError? = null
        pages.forEachIndexed { index, page ->
            val error = recognize(page).errorOrNull()
            if (error == null)
                recognised++
            else if (firstFailure == null)
                firstFailure = error
            onProgress(index + 1, pages.size)
        }
        firstFailure?.let { OsResult.failure<Int>(it) } ?: OsResult.success(recognised)
    }
}

/**
 * The largest recorded reading [OcrJob.unreadScriptOf] decodes. A page in an unread script keeps no lines, so its record is a few hundred
 * bytes; a record with even a few words is larger, and is never one.
 */
private const val UNREAD_RECORD_BYTES = 2048L

/** The statistics a page's OCR row carries (ARD 7.3). */
class OcrRecord(
    val pageId: String,
    val engine: String,
    val engineVersion: String,
    val languageTag: String,
    val resultPath: String,
    val meanConfidence: Float,
    val userEdited: Boolean,
    /** The page's text in reading order, which the search index is made from. */
    val text: String = "",
)

/**
 * Where an OCR record is stored.
 *
 * An interface rather than a DAO, so the job can be tested with a fake and the data layer keeps its own
 * transaction discipline. One method, one argument: the job produced a result, and storing it is not the
 * job's concern.
 */
fun interface OcrSaver {
    suspend fun save(record: OcrRecord): OsResult<Unit>
}
