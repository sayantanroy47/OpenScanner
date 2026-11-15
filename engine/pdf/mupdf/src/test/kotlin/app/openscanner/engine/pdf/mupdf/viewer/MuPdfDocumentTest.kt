// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.core.common.EngineMemory
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The document actor, against a fake of the native calls: ordering, cancellation, caching and the open failures. The real
 * MuPDF runs only on a device, where the native library is loaded.
 */
class MuPdfDocumentTest {
    /** Records every native call, and can hold a render open until its cookie is aborted. */
    private class FakeNative(
        val pages: Int = 3,
        val passwordLocked: Boolean = false,
        val openable: Boolean = true,
        val listsAvailable: Boolean = true,
        val acceptedPassword: String = "secret",
    ) : PdfNative {
        val threads: MutableSet<Thread> = Collections.synchronizedSet(HashSet())
        val inNative = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val sizeReads = mutableListOf<Int>()
        val listsMade = mutableListOf<Pair<Int, Long>>()
        val dropped = mutableListOf<Long>()
        val freedCookies = mutableListOf<Long>()
        val closed = mutableListOf<Long>()
        val aborted: MutableSet<Long> = Collections.synchronizedSet(HashSet())
        val renderStarted = CountDownLatch(1)
        var holdRenders = false

        /** Suspends (so the test's own coroutines keep running) until a render has entered the native library. */
        suspend fun awaitRenderStarted(): Boolean = withContext(Dispatchers.IO) {
            renderStarted.await(5, TimeUnit.SECONDS)
        }
        private var nextCookie = 100L
        private var nextList = 500L

        private fun <T> call(block: () -> T): T {
            threads += Thread.currentThread()
            val now = inNative.incrementAndGet()
            maxConcurrent.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                Thread.sleep(1)
                return block()
            } finally {
                inNative.decrementAndGet()
            }
        }

        /** Counted down when an open reaches the native library; [openGate], when set, holds the open there until released. */
        val openEntered = CountDownLatch(1)
        var openGate: CountDownLatch? = null

        // MuPDF hands back a handle even for a file it cannot parse; the caller asks `isOpen` and then `lastError`.
        override fun open(path: String): Long = call {
            openEntered.countDown()
            openGate?.await(5, TimeUnit.SECONDS)
            1L
        }

        /** The descriptors opened, so a test can see which source the engine read. */
        val descriptorsOpened = mutableListOf<Int>()

        override fun openDescriptor(fd: Int): Long = call {
            descriptorsOpened += fd
            1L
        }

        /** Passwords tried, in order. The document opens with [acceptedPassword] only. */
        val passwordsTried = mutableListOf<String>()

        override fun authenticate(handle: Long, password: String): Boolean = call {
            passwordsTried += password
            password == acceptedPassword
        }

        override fun isOpen(handle: Long): Boolean = call { openable }

        override fun lastError(handle: Long): String = call { "damaged" }

        override fun close(handle: Long) {
            call { closed += handle }
        }

        override fun pageCount(handle: Long): Int = call { pages }

        override fun pageSize(handle: Long, index: Int): FloatArray = call {
            sizeReads += index
            floatArrayOf(612f, 792f)
        }

        override fun needsPassword(handle: Long): Boolean = call { passwordLocked }

        override fun pageLabel(handle: Long, index: Int): String = call { "" }

        override fun outline(handle: Long): Array<Any?> = call { arrayOf() }

        override fun links(handle: Long, index: Int): Array<Any?> = call { arrayOf() }

        override fun displayList(handle: Long, index: Int): Long = call {
            if (!listsAvailable) return@call 0L
            val list = nextList++
            listsMade += index to list
            list
        }

        /** The cookie each display list was recorded under, by page. */
        val listCookies = mutableListOf<Pair<Int, Long>>()

        /** When set, a recording reports itself stopped (0), as a cancelled recording does. */
        var stopRecordings = false

        override fun displayListCancellable(handle: Long, index: Int, cookie: Long): Long = call {
            listCookies += index to cookie
            if (stopRecordings) return@call 0L
            if (!listsAvailable) return@call 0L
            val list = nextList++
            listsMade += index to list
            list
        }

        override fun dropDisplayList(handle: Long, list: Long) {
            call { dropped += list }
        }

        /** The size every list reports, as the native measure would; 0 (unknown) by default. */
        var listBytes = 0L

        override fun displayListBytes(handle: Long, list: Long): Long = listBytes

        override fun newCookie(): Long = call { nextCookie++ }

        override fun abortCookie(cookie: Long) {
            aborted += cookie
        }

        override fun freeCookie(cookie: Long) {
            call { freedCookies += cookie }
        }

        override fun renderTile(
            handle: Long,
            list: Long,
            cookie: Long,
            scale: Float,
            tileX: Int,
            tileY: Int,
            width: Int,
            height: Int,
        ): ByteArray? = call {
            renderStarted.countDown()
            if (holdRenders) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (cookie !in aborted && System.nanoTime() < deadline) Thread.sleep(1)
                return@call null
            }
            ByteArray(width * height * 4)
        }

        override fun pageText(handle: Long, index: Int): Array<Any?> = call { arrayOf() }
    }

    private lateinit var actor: java.util.concurrent.ExecutorService
    private lateinit var dispatcher: CoroutineDispatcher
    private val file = File("unused.pdf")

    @Before
    fun setUp() {
        actor = Executors.newSingleThreadExecutor()
        dispatcher = actor.asCoroutineDispatcher()
    }

    @After
    fun tearDown() {
        actor.shutdownNow()
    }

    private suspend fun open(native: FakeNative, password: String? = null): MuPdfDocument =
        MuPdfDocument.open(native, PdfSource.FilePath(file), password, dispatcher)

    private fun request(page: Int, width: Int = 4, height: Int = 4) =
        TileRequest(page = page, scale = 1f, left = 0, top = 0, width = width, height = height)

    @Test
    fun a_document_opens_with_its_page_count() = runBlocking {
        val document = open(FakeNative(pages = 7))
        assertThat(document.pageCount).isEqualTo(7)
        document.close()
    }

    @Test
    fun an_unreadable_file_is_refused_with_the_reason() = runBlocking {
        val failure = runCatching { open(FakeNative(openable = false)) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(PdfOpenException::class.java)
        assertThat((failure as PdfOpenException).reason).isEqualTo(PdfOpenFailure.UNREADABLE)
        assertThat(failure.message).isEqualTo("damaged")
    }

    @Test
    fun a_password_locked_document_says_so_and_is_closed() = runBlocking {
        val native = FakeNative(passwordLocked = true)
        val failure = runCatching { open(native) }.exceptionOrNull() as PdfOpenException
        assertThat(failure.reason).isEqualTo(PdfOpenFailure.PASSWORD_REQUIRED)
        assertThat(native.closed).hasSize(1)
    }

    @Test
    fun a_locked_document_opens_with_the_password_it_accepts() = runBlocking {
        val native = FakeNative(passwordLocked = true, acceptedPassword = "letmein")
        val document = open(native, password = "letmein")
        assertThat(document.pageCount).isEqualTo(3)
        assertThat(native.passwordsTried).containsExactly("letmein")
        assertThat(native.closed).isEmpty()
        document.close()
    }

    @Test
    fun a_locked_document_refuses_a_wrong_password_and_is_closed() = runBlocking {
        val native = FakeNative(passwordLocked = true, acceptedPassword = "letmein")
        val failure = runCatching { open(native, password = "guess") }.exceptionOrNull() as PdfOpenException
        assertThat(failure.reason).isEqualTo(PdfOpenFailure.WRONG_PASSWORD)
        assertThat(native.passwordsTried).containsExactly("guess")
        assertThat(native.closed).hasSize(1)
    }

    @Test
    fun an_empty_password_is_no_password_at_all() = runBlocking {
        val native = FakeNative(passwordLocked = true)
        val failure = runCatching { open(native, password = "") }.exceptionOrNull() as PdfOpenException
        assertThat(failure.reason).isEqualTo(PdfOpenFailure.PASSWORD_REQUIRED)
        assertThat(native.passwordsTried).isEmpty()
    }

    @Test
    fun a_password_is_not_tried_on_a_document_that_needs_none() = runBlocking {
        val native = FakeNative(passwordLocked = false)
        val document = open(native, password = "anything")
        assertThat(native.passwordsTried).isEmpty()
        document.close()
    }

    @Test
    fun a_descriptor_is_read_in_place_and_reports_its_reason_when_refused() = runBlocking {
        val native = FakeNative(openable = true)
        val document = MuPdfDocument.open(native, PdfSource.Descriptor(fd = 42), null, dispatcher)
        assertThat(native.descriptorsOpened).containsExactly(42)
        assertThat(document.pageCount).isEqualTo(3)
        document.close()

        val damaged = runCatching {
            MuPdfDocument.open(FakeNative(openable = false), PdfSource.Descriptor(fd = 7), null, dispatcher)
        }.exceptionOrNull() as PdfOpenException
        assertThat(damaged.reason).isEqualTo(PdfOpenFailure.UNREADABLE)
    }

    @Test
    fun an_open_whose_caller_gave_up_during_the_native_open_closes_the_document(): Unit = runBlocking {
        val native = FakeNative()
        val gate = CountDownLatch(1)
        native.openGate = gate
        val job = launch(Dispatchers.Default) { open(native) }
        withContext(Dispatchers.IO) { native.openEntered.await(5, TimeUnit.SECONDS) }
        job.cancel()
        gate.countDown()
        job.join()
        assertThat(native.closed).containsExactly(1L)
    }

    @Test
    fun a_document_with_no_pages_is_refused() = runBlocking {
        val failure = runCatching { open(FakeNative(pages = 0)) }.exceptionOrNull() as PdfOpenException
        assertThat(failure.reason).isEqualTo(PdfOpenFailure.NO_PAGES)
    }

    @Test
    fun every_native_call_runs_on_the_one_actor_thread() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        (0 until 20).map { index -> async { document.pageText(index % 3) } }.awaitAll()
        assertThat(native.threads).hasSize(1)
        assertThat(native.threads.single()).isNotEqualTo(Thread.currentThread())
        document.close()
    }

    @Test
    fun calls_never_overlap_inside_the_native_library() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        (0 until 30).map { index -> async { document.renderTile(request(index % 3)) } }.awaitAll()
        assertThat(native.maxConcurrent.get()).isEqualTo(1)
        document.close()
    }

    @Test
    fun a_page_size_is_read_once_and_then_remembered() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        assertThat(document.pageSize(1)).isEqualTo(PdfSize(612f, 792f))
        assertThat(document.pageSize(1)).isEqualTo(PdfSize(612f, 792f))
        assertThat(native.sizeReads).containsExactly(1)
        document.close()
    }

    @Test
    fun a_page_index_outside_the_document_is_refused() = runBlocking {
        val document = open(FakeNative(pages = 2))
        assertThat(runCatching { document.pageSize(2) }.isFailure).isTrue()
        assertThat(runCatching { document.pageText(-1) }.isFailure).isTrue()
        document.close()
    }

    @Test
    fun a_tile_is_drawn_from_the_page_display_list_and_recorded_once() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        val tile = document.renderTile(request(0, width = 8, height = 2))
        assertThat(tile).isNotNull()
        assertThat(tile!!.width).isEqualTo(8)
        assertThat(tile.rgba.size).isEqualTo(8 * 2 * 4)
        document.renderTile(request(0))
        assertThat(native.listsMade.map { it.first }).containsExactly(0)
        document.close()
    }

    @Test
    fun a_display_list_is_recorded_under_the_render_cookie_and_a_stopped_one_is_not_kept() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        document.renderTile(request(0))
        // The recording is stoppable by the render's own cookie, so a cancelled render stops it (R05-013).
        assertThat(native.listCookies.single().second).isNotEqualTo(0L)
        native.stopRecordings = true
        assertThat(document.renderTile(request(1))).isNull()
        native.stopRecordings = false
        // The stopped recording was not kept: the next tile of the page records the list again.
        assertThat(document.renderTile(request(1))).isNotNull()
        assertThat(native.listsMade.count { it.first == 1 }).isEqualTo(1)
        document.close()
    }

    @Test
    fun display_lists_beyond_the_budget_are_dropped_least_recently_used_first() = runBlocking {
        val native = FakeNative(pages = 20)
        val document = open(native)
        for (page in 0 until 20) document.renderTile(request(page))
        // The budget keeps 16 display lists; pages 0 to 3 were the least recently drawn.
        assertThat(native.dropped).hasSize(4)
        // Drawing an old page again records its list again.
        document.renderTile(request(0))
        assertThat(native.listsMade.count { it.first == 0 }).isEqualTo(2)
        document.close()
    }

    @Test
    fun heavy_display_lists_are_budgeted_by_their_bytes() = runBlocking {
        val native = FakeNative(pages = 6)
        // Each list holds a quarter of the byte budget, so four are kept, not sixteen (R06b-012).
        native.listBytes = MuPdfDocument.DISPLAY_LIST_BUDGET_BYTES / 4
        val document = open(native)
        for (page in 0 until 6) document.renderTile(request(page))
        assertThat(native.dropped).hasSize(2)
        document.close()
    }

    @Test
    fun a_list_larger_than_the_whole_budget_is_still_kept_while_it_is_drawn() = runBlocking {
        val native = FakeNative(pages = 2)
        native.listBytes = MuPdfDocument.DISPLAY_LIST_BUDGET_BYTES * 3
        val document = open(native)
        assertThat(document.renderTile(request(0))).isNotNull()
        assertThat(document.renderTile(request(0))).isNotNull()
        // Recorded once and not dropped: the oversized list was kept rather than freed under the tile.
        assertThat(native.listsMade.count { it.first == 0 }).isEqualTo(1)
        assertThat(native.dropped).isEmpty()
        document.close()
    }

    @Test
    fun a_page_that_cannot_be_drawn_gives_no_tile() = runBlocking {
        val document = open(FakeNative(listsAvailable = false))
        assertThat(document.renderTile(request(0))).isNull()
        document.close()
    }

    @Test
    fun cancelling_a_render_aborts_it_and_throws_cancellation() = runBlocking {
        val native = FakeNative().apply { holdRenders = true }
        val document = open(native)
        val job = launch { document.renderTile(request(1)) }
        // Wait until the render is inside the native library, holding the actor.
        assertThat(native.awaitRenderStarted()).isTrue()
        job.cancelAndJoin()
        assertThat(native.aborted).isNotEmpty()
        assertThat(native.freedCookies.size).isAtLeast(1)
        document.close()
    }

    @Test
    fun a_render_cancelled_while_queued_behind_another_is_never_drawn() = runBlocking {
        val native = FakeNative().apply { holdRenders = true }
        val document = open(native)
        // A held render occupies the actor; a second one queues behind it and is cancelled before the actor reaches it.
        val first: Job = launch { runCatching { document.renderTile(request(0)) } }
        assertThat(native.awaitRenderStarted()).isTrue()
        val queued: Job = launch { document.renderTile(request(1)) }
        delay(50) // let the second render reach the actor's queue before it is cancelled
        queued.cancel()
        first.cancelAndJoin()
        queued.join()
        // The queued render never recorded a display list for page 1: it was skipped before the actor ran it.
        assertThat(native.listsMade.map { it.first }).doesNotContain(1)
        document.close()
    }

    @Test
    fun after_close_the_document_refuses_work_and_releases_its_lists() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        document.renderTile(request(0))
        document.close()
        assertThat(native.dropped).hasSize(1)
        assertThat(native.closed).hasSize(1)
        assertThat(runCatching { document.pageText(0) }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        // Closing twice is harmless.
        document.close()
        assertThat(native.closed).hasSize(1)
    }

    @Test
    fun close_stops_a_render_that_is_running() = runBlocking {
        val native = FakeNative().apply { holdRenders = true }
        val document = open(native)
        val render = async { runCatching { document.renderTile(request(0)) } }
        assertThat(native.awaitRenderStarted()).isTrue()
        document.close()
        val outcome = render.await()
        // The held render is aborted and gives no tile: either it returns nothing or it is cancelled.
        assertThat(outcome.isFailure || outcome.getOrNull() == null).isTrue()
        assertThat(native.closed).hasSize(1)
    }

    @Test
    fun a_memory_trim_drops_the_display_lists_and_the_document_still_draws() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        document.renderTile(request(0))
        document.release(EngineMemory.TRIM_MODERATE)
        // The trim is queued on the actor before this call, so the lists have been dropped when it returns.
        document.pageText(0)
        assertThat(native.dropped).hasSize(1)
        assertThat(document.renderTile(request(0))).isNotNull()
        assertThat(native.listsMade.count { it.first == 0 }).isEqualTo(2)
        document.close()
    }

    @Test
    fun a_mild_trim_keeps_the_display_lists() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        document.renderTile(request(0))
        document.release(EngineMemory.TRIM_MODERATE - 1)
        document.pageText(0)
        assertThat(native.dropped).isEmpty()
        document.close()
    }

    @Test
    fun the_memory_registry_reaches_an_open_document_and_not_a_closed_one() = runBlocking {
        val native = FakeNative()
        val document = open(native)
        document.renderTile(request(0))
        EngineMemory.onTrimMemory(EngineMemory.TRIM_CRITICAL)
        document.pageText(0)
        assertThat(native.dropped).hasSize(1)

        document.renderTile(request(1))
        document.close()
        assertThat(native.dropped).hasSize(2)
        // Closed: the registry no longer holds it, and a later trim neither reaches it nor fails.
        EngineMemory.onTrimMemory(EngineMemory.TRIM_CRITICAL)
        assertThat(native.dropped).hasSize(2)
    }

    @Test
    fun the_label_falls_back_to_the_page_number() = runBlocking {
        val document = open(FakeNative())
        assertThat(document.pageLabel(2)).isEqualTo("3")
        document.close()
    }
}
