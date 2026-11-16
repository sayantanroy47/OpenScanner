// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * The recipe engine over fifty PDFs with fake step executors (phase 5.5, exit criterion: a recipe processes 50 PDFs unattended).
 * The store and the executors are fakes at the seam; the working files are real files in a temporary directory.
 */
class RecipeEngineTest {
    private lateinit var root: File
    private lateinit var sources: File
    private lateinit var store: MemoryRunStore
    private lateinit var files: DiskRecipeFiles
    private val log = mutableListOf<String>()

    private val recipe = PdfRecipe(
        name = "Fifty",
        steps = listOf(RecipeStep("a"), RecipeStep("b"), RecipeStep("c")),
    )

    @Before
    fun setUp() {
        root = createTempDirectory("recipe-engine").toFile()
        sources = File(root, "sources").apply { mkdirs() }
        store = MemoryRunStore()
        files = DiskRecipeFiles(File(root, "work"))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun engine(vararg steps: RecipeStepExecutor) = RecipeEngine(RecipeStepRegistry(steps.toList()), store, files)

    private fun cleanEngine() = engine(ScriptedStep("a", log), ScriptedStep("b", log), ScriptedStep("c", log))

    @Test
    fun `fifty documents each run every step in order, and the documents run one after another`() = runTest {
        val documents = sourceDocuments(sources, 50)

        val summary = cleanEngine().start("run-1", recipe, documents)

        assertThat(summary.finished).isTrue()
        assertThat(summary.succeeded).isEqualTo(50)
        assertThat(summary.failed).isEqualTo(0)
        assertThat(log).hasSize(150)
        documents.forEachIndexed { index, document ->
            val steps = log.subList(index * 3, index * 3 + 3)
            assertThat(steps).containsExactly("${document.documentId}:a", "${document.documentId}:b", "${document.documentId}:c").inOrder()
        }
        assertThat(files.published.map { it.first }).containsExactlyElementsIn(documents.map { it.documentId }).inOrder()
    }

    @Test
    fun `every document is published under the title it has after its steps`() = runTest {
        val documents = sourceDocuments(sources, 3)
        val renaming = ScriptedStep("a", log) { StepOutcome.Succeeded(title = "renamed ${it.documentId}") }

        engine(renaming, ScriptedStep("b", log), ScriptedStep("c", log)).start("run-titles", recipe, documents)

        assertThat(files.published).containsExactly(
            "doc0" to "renamed doc0",
            "doc1" to "renamed doc1",
            "doc2" to "renamed doc2",
        ).inOrder()
    }

    @Test
    fun `a run the worker gives up on is ended, with the documents it had not finished failed`() = runTest {
        val documents = sourceDocuments(sources, 3)
        val engine = cleanEngine()
        engine.create("run-abandon", recipe, documents)

        engine.abandon("run-abandon", RecipeEngine.REASON_STEP_FAILED)

        val persisted = store.load("run-abandon")!!
        assertThat(persisted.finished).isTrue()
        assertThat(persisted.items.map { it.state })
            .containsExactly(RecipeItemState.FAILED, RecipeItemState.FAILED, RecipeItemState.FAILED).inOrder()
        assertThat(persisted.items.map { it.reasonKey }.distinct()).containsExactly(RecipeEngine.REASON_STEP_FAILED)
        assertThat(engine.progressOf("run-abandon")).isEqualTo(3 to 3)
        // A run that was ended is not run again when it is resumed: nothing ran, and nothing runs now.
        engine.resume("run-abandon")
        assertThat(log).isEmpty()
    }

    @Test
    fun `a run continued in this process is reported as running here until it ends`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val documents = sourceDocuments(sources, 1)
        val engine = engine(
            ScriptedStep("a", log) {
                gate.await()
                StepOutcome.Succeeded()
            },
            ScriptedStep("b", log),
            ScriptedStep("c", log),
        )

        val running = async { engine.start("run-here", recipe, documents) }
        runCurrent()
        assertThat(engine.isRunningHere("run-here")).isTrue()
        assertThat(engine.isRunningHere("run-elsewhere")).isFalse()

        gate.complete(Unit)
        running.await()
        assertThat(engine.isRunningHere("run-here")).isFalse()
    }

    @Test
    fun `a run reads the store the same number of times however many documents it has`() = runTest {
        class CountingStore(private val inner: RecipeRunStore) : RecipeRunStore by inner {
            var loads = 0

            override suspend fun load(runId: String): PersistedRecipeRun? {
                loads++
                return inner.load(runId)
            }
        }
        suspend fun loadsFor(runId: String, count: Int): Int {
            val counting = CountingStore(store)
            RecipeEngine(
                RecipeStepRegistry(listOf(ScriptedStep("a", log), ScriptedStep("b", log), ScriptedStep("c", log))),
                counting,
                files,
            ).start(runId, recipe, sourceDocuments(sources, count))
            return counting.loads
        }

        val oneDocument = loadsFor("run-one-document", 1)
        val fiveDocuments = loadsFor("run-five-documents", 5)

        assertThat(fiveDocuments).isEqualTo(oneDocument)
        assertThat(fiveDocuments).isAtMost(2)
    }

    @Test
    fun `abandoning a run gives back the working copies of the documents it fails`() = runTest {
        val documents = sourceDocuments(sources, 2)
        val engine = cleanEngine()
        engine.create("run-abandon-copies", recipe, documents)
        val copies = documents.map { document ->
            files.workFile("run-abandon-copies", document.documentId).apply {
                parentFile?.mkdirs()
                writeText("a half-made copy")
            }
        }

        engine.abandon("run-abandon-copies", RecipeEngine.REASON_STEP_FAILED)

        assertThat(copies.filter { it.exists() }).isEmpty()
    }

    @Test
    fun `a step that fails ends only its own document, and the rest of the batch runs`() = runTest {
        val documents = sourceDocuments(sources, 50)
        val failing = ScriptedStep("b", log) {
            if (it.documentId == "doc7") StepOutcome.Failed("recipe_compress_failed") else StepOutcome.Succeeded()
        }

        val summary = engine(ScriptedStep("a", log), failing, ScriptedStep("c", log)).start("run-fail", recipe, documents)

        assertThat(summary.succeeded).isEqualTo(49)
        assertThat(summary.failed).isEqualTo(1)
        val failed = summary.items.single { it.state == RecipeItemState.FAILED }
        assertThat(failed.documentId).isEqualTo("doc7")
        assertThat(failed.failedStep).isEqualTo("b")
        assertThat(failed.reasonKey).isEqualTo("recipe_compress_failed")
        assertThat(failed.completedSteps).isEqualTo(1)
        assertThat(log).doesNotContain("doc7:c")
        assertThat(files.published.map { it.first }).doesNotContain("doc7")
        assertThat(files.workFile("run-fail", "doc7").exists()).isFalse()
    }

    @Test
    fun `an exception in a step fails that document with a step error, and the batch continues`() = runTest {
        val documents = sourceDocuments(sources, 5)
        val throwing = ScriptedStep("a", log) {
            if (it.documentId == "doc2") throw IllegalStateException("bad page tree") else StepOutcome.Succeeded()
        }

        val summary = engine(throwing, ScriptedStep("b", log), ScriptedStep("c", log)).start("run-throw", recipe, documents)

        assertThat(summary.succeeded).isEqualTo(4)
        val failed = summary.items.single { it.state == RecipeItemState.FAILED }
        assertThat(failed.reasonKey).isEqualTo(RecipeEngine.REASON_STEP_FAILED)
        assertThat(failed.failedStep).isEqualTo("a")
    }

    @Test
    fun `a document whose publish fails is failed, and the others are still published`() = runTest {
        val documents = sourceDocuments(sources, 4)
        files.failPublishFor = setOf("doc1")

        val summary = cleanEngine().start("run-publish", recipe, documents)

        assertThat(summary.failed).isEqualTo(1)
        assertThat(summary.items.single { it.state == RecipeItemState.FAILED }.reasonKey).isEqualTo(RecipeEngine.REASON_PUBLISH_FAILED)
        assertThat(files.published.map { it.first }).containsExactly("doc0", "doc2", "doc3").inOrder()
    }

    @Test
    fun `a publish that fails leaves no working copy behind, since a failed document is never resumed`() = runTest {
        val documents = sourceDocuments(sources, 2)
        files.failPublishFor = setOf("doc0")

        cleanEngine().start("run-publish-copy", recipe, documents)

        assertThat(files.workFile("run-publish-copy", "doc0").exists()).isFalse()
    }

    @Test
    fun `a process killed mid-batch resumes from the persisted progress without repeating finished documents`() = runTest {
        val documents = sourceDocuments(sources, 50)
        var killed = false
        val killing = ScriptedStep("b", log) {
            if (it.documentId == "doc20" && !killed) {
                killed = true
                throw ProcessKilled()
            }
            StepOutcome.Succeeded()
        }

        // The first process. The kill is an Error, which the engine does not catch, so start() itself throws.
        var thrown: Throwable? = null
        try {
            engine(ScriptedStep("a", log), killing, ScriptedStep("c", log)).start("run-kill", recipe, documents)
        } catch (error: ProcessKilled) {
            thrown = error
        }
        assertThat(thrown).isInstanceOf(ProcessKilled::class.java)

        // What the store kept: documents 0 to 19 done, document 20 running with its first step recorded, the rest queued.
        val persisted = store.runs.getValue("run-kill").items
        assertThat(persisted.count { it.state == RecipeItemState.DONE }).isEqualTo(20)
        val interrupted = persisted.single { it.documentId == "doc20" }
        assertThat(interrupted.state).isEqualTo(RecipeItemState.RUNNING)
        assertThat(interrupted.completedSteps).isEqualTo(1)
        assertThat(store.runs.getValue("run-kill").finished).isFalse()

        // The second process: a fresh engine over the same store and files.
        log.clear()
        val resumed = cleanEngine().resume("run-kill")

        assertThat(resumed).isNotNull()
        assertThat(resumed!!.finished).isTrue()
        assertThat(resumed.succeeded).isEqualTo(50)
        // Document 20 continues at its second step; its first step is not run again. Finished documents are not run again.
        assertThat(log.filter { it.startsWith("doc20:") }).containsExactly("doc20:b", "doc20:c").inOrder()
        assertThat(log.none { it.startsWith("doc0:") || it.startsWith("doc19:") }).isTrue()
        assertThat(log.filter { it.startsWith("doc21:") }).containsExactly("doc21:a", "doc21:b", "doc21:c").inOrder()
        assertThat(files.published.map { it.first }).containsExactlyElementsIn(documents.map { it.documentId }).inOrder()
    }

    @Test
    fun `resuming a finished run returns its summary without running any step`() = runTest {
        val documents = sourceDocuments(sources, 3)
        cleanEngine().start("run-done", recipe, documents)
        log.clear()

        val again = cleanEngine().resume("run-done")

        assertThat(again!!.finished).isTrue()
        assertThat(again.succeeded).isEqualTo(3)
        assertThat(log).isEmpty()
    }

    @Test
    fun `resuming a run that was never recorded returns null`() = runTest {
        assertThat(cleanEngine().resume("missing")).isNull()
    }

    @Test
    fun `a stored recipe that names a step this build does not have fails every unfinished document`() = runTest {
        val documents = sourceDocuments(sources, 2)
        val withUnknown = PdfRecipe("old", listOf(RecipeStep("a"), RecipeStep("retired")))
        engine(ScriptedStep("a", log)).create("run-unknown", withUnknown, documents)

        val summary = engine(ScriptedStep("a", log)).resume("run-unknown")

        assertThat(summary!!.failed).isEqualTo(2)
        assertThat(summary.items.map { it.reasonKey }.distinct()).containsExactly(RecipeEngine.REASON_RECIPE_UNREADABLE)
        assertThat(log).isEmpty()
    }

    @Test
    fun `a missing working file after a kill fails that document instead of running on nothing`() = runTest {
        val documents = sourceDocuments(sources, 2)
        cleanEngine().create("run-missing", recipe, documents)
        val items = store.runs.getValue("run-missing").items
        items[0] = items[0].copy(completedSteps = 1)

        val summary = cleanEngine().resume("run-missing")

        val first = summary!!.items.first()
        assertThat(first.state).isEqualTo(RecipeItemState.FAILED)
        assertThat(first.reasonKey).isEqualTo(RecipeEngine.REASON_WORK_FILE_MISSING)
        assertThat(summary.items.last().state).isEqualTo(RecipeItemState.DONE)
    }

    /** A step that acts on the published document: it records the id it was given. */
    private fun sendStep(sent: MutableList<String>, behaviour: suspend (StepContext) -> StepOutcome = { StepOutcome.Succeeded() }) =
        object : RecipeStepExecutor by ScriptedStep("send", log) {
            override val afterPublish: Boolean = true

            override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
                sent += context.documentId
                return behaviour(context)
            }
        }

    @Test
    fun `a step that acts on the published document runs after the publish, with the new document's id`() = runTest {
        val documents = sourceDocuments(sources, 2)
        val sent = mutableListOf<String>()
        val withSend = PdfRecipe("sent", listOf(RecipeStep("a"), RecipeStep("send")))

        val summary = engine(ScriptedStep("a", log), sendStep(sent)).start("run-send", withSend, documents)

        assertThat(summary.succeeded).isEqualTo(2)
        assertThat(sent).containsExactly("published-doc0", "published-doc1").inOrder()
        assertThat(files.published.map { it.first }).containsExactly("doc0", "doc1").inOrder()
    }

    @Test
    fun `a failed send ends the document's record, but the document stays published`() = runTest {
        val documents = sourceDocuments(sources, 1)
        val sent = mutableListOf<String>()
        val withSend = PdfRecipe("sent", listOf(RecipeStep("a"), RecipeStep("send")))

        val summary = engine(
            ScriptedStep("a", log),
            sendStep(sent) { StepOutcome.Failed("recipe_send_no_destination") },
        ).start("run-send-fail", withSend, documents)

        val item = summary.items.single()
        assertThat(item.state).isEqualTo(RecipeItemState.FAILED)
        assertThat(item.failedStep).isEqualTo("send")
        assertThat(item.publishedId).isEqualTo("published-doc0")
        assertThat(files.published).hasSize(1)
    }

    @Test
    fun `a run killed between the publish and the send resumes without publishing the same file twice`() = runTest {
        val documents = sourceDocuments(sources, 2)
        val sent = mutableListOf<String>()
        val withSend = PdfRecipe("sent", listOf(RecipeStep("a"), RecipeStep("send")))
        var killed = false
        val killing = sendStep(sent) {
            if (it.documentId == "published-doc0" && !killed) {
                killed = true
                throw ProcessKilled()
            }
            StepOutcome.Succeeded()
        }
        var thrown = false
        try {
            engine(ScriptedStep("a", log), killing).start("run-pub-kill", withSend, documents)
        } catch (error: ProcessKilled) {
            thrown = true
        }
        assertThat(thrown).isTrue()
        val interrupted = store.runs.getValue("run-pub-kill").items.single { it.documentId == "doc0" }
        assertThat(interrupted.publishedId).isEqualTo("published-doc0")
        assertThat(interrupted.completedSteps).isEqualTo(1)

        val resumed = engine(ScriptedStep("a", log), sendStep(sent)).resume("run-pub-kill")

        assertThat(resumed!!.succeeded).isEqualTo(2)
        assertThat(files.published.map { it.first }).containsExactly("doc0", "doc1").inOrder()
        assertThat(sent.filter { it == "published-doc0" }).hasSize(2)
    }

    @Test
    fun `a run killed after its publish made the document, and before the id was recorded, does not publish it again`() = runTest {
        // The publish removes the working file, so the resumed run cannot publish again from it: it finds the document already made.
        val documents = sourceDocuments(sources, 1)
        val single = PdfRecipe("made", listOf(RecipeStep("a")))
        var killed = false
        val killingStore = object : RecipeRunStore by store {
            override suspend fun markPublished(runId: String, documentId: String, publishedId: String) {
                if (!killed) {
                    killed = true
                    throw ProcessKilled()
                }
                store.markPublished(runId, documentId, publishedId)
            }
        }
        var thrown = false
        try {
            RecipeEngine(RecipeStepRegistry(listOf(ScriptedStep("a", log))), killingStore, files).start("run-made", single, documents)
        } catch (error: ProcessKilled) {
            thrown = true
        }
        assertThat(thrown).isTrue()
        assertThat(files.published.map { it.first }).containsExactly("doc0")

        val resumed = engine(ScriptedStep("a", log)).resume("run-made")

        assertThat(resumed!!.succeeded).isEqualTo(1)
        assertThat(files.published.map { it.first }).containsExactly("doc0")
    }

    @Test
    fun `the password a run starts with reaches its steps, and is not kept for a resumed run`() = runTest {
        val documents = sourceDocuments(sources, 1)
        val seen = mutableListOf<String?>()
        var killed = false
        val probe = ScriptedStep("b", log) {
            seen += it.secret
            if (!killed) {
                killed = true
                throw ProcessKilled()
            }
            StepOutcome.Succeeded()
        }
        try {
            engine(ScriptedStep("a", log), probe, ScriptedStep("c", log)).start("run-secret", recipe, documents, secret = "typed once")
        } catch (error: ProcessKilled) {
            // The kill is expected: the run stops at step b, which saw the password the person typed.
        }
        engine(ScriptedStep("a", log), probe, ScriptedStep("c", log)).resume("run-secret")

        // After the kill, a new process resumes at step b with no password: it is not kept in the store.
        assertThat(seen).containsExactly("typed once", null).inOrder()
    }

    @Test
    fun `a run needs at least one document`() = runTest {
        var rejected = false
        try {
            cleanEngine().start("run-empty", recipe, emptyList())
        } catch (expected: IllegalArgumentException) {
            rejected = true
        }
        assertThat(rejected).isTrue()
    }
}
