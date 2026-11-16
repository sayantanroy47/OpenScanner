// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.common.OsError
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.PageEntity
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeCodec
import app.openscanner.core.model.RotationSource
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * FR-UX-005: **every destructive action is undoable, or it is one the user confirmed.**
 *
 * The requirement has two halves and the split is the whole design, not a caveat. Deleting a page,
 * trashing a document and emptying a page's edits all keep enough state to be put back, and each is
 * offered as a snackbar undo. Purging a document for good cannot be undone by anything, so it is
 * confirmed *before* it happens instead — which is why `UndoHost.show` and
 * `UndoHost.showUndo` take different arguments and why `showUndo`'s action label is not nullable. The
 * API says which of the two a caller has; a test that treated both the same would be testing neither.
 *
 * ## What this covers, and what it deliberately does not
 *
 * It covers the **orchestration in [DocumentActions] and the row effects underneath it**, against an
 * in-memory store that enforces the unique `(documentId, pageIndex)` index the real schema declares.
 * That constraint is the reason this test is worth writing: restoring a deleted page is only correct if
 * the pages after it are moved up first, and a store that let the index collide would report success
 * while a device threw `SQLiteConstraintException` from somewhere else.
 *
 * The SQL statements themselves, and the migration, are [core:database]'s device lane (1.1-13), which
 * runs against real SQLite. Neither half can cover the other.
 */
class UndoContractTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)

    /**
     * Built lazily, and that is load-bearing rather than stylistic.
     *
     * JUnit **constructs the test class before it runs the `@Rule`s**, so `temp.store` at field
     * initialisation time reads a `lateinit` that has not been set and fails every test in the class with
     * `UninitializedPropertyAccessException: lateinit property root has not been initialized` — a message
     * that names the rule and not the ordering. Reading it from inside a `by lazy` initialiser defers the
     * access to the first test body, by which point the rule has created the tree.
     */
    private val repository: DocumentRepository by lazy {
        DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
    }
    private val actions by lazy { DocumentActions(repository, dispatchers) }

    @Test
    fun `a deleted page's undo puts every page back where it was`() = runTest {
        val documentId = seedDocument()
        val ids = seedFivePages(documentId)
        val before = store.pagesOf(documentId.value).map { it.id to it.pageIndex }

        // The middle page, so both directions are exercised: the pages after it have to move up when it
        // goes, and move back down when the undo returns.
        val removed = actions.deletePages(listOf(ids[1])).getOrThrow()
        assertEquals(
            listOf(ids[0].value, ids[2].value, ids[3].value, ids[4].value),
            store.pagesOf(documentId.value).map { it.id },
            "the page is gone and the survivors are resequenced densely",
        )

        actions.restorePages(removed).getOrThrow()

        assertEquals(
            before,
            store.pagesOf(documentId.value).map { it.id to it.pageIndex },
            "the undo must restore the exact index each page had. A restore that appends the page at " +
                "the end, or that upserts it at its old index without moving the survivors up first, " +
                "either reorders the document or collides with the unique (documentId, pageIndex) index.",
        )
    }

    @Test
    fun `a deleted page's undo brings its edits back too, not only its row`() = runTest {
        val documentId = seedDocument()
        val ids = seedFivePages(documentId)
        val edited = Recipe(rotation = 90)
        actions.rotatePage(ids[2], 90).getOrThrow()

        val removed = actions.deletePages(listOf(ids[2])).getOrThrow()
        actions.restorePages(removed).getOrThrow()

        val restored = repository.page(ids[2])
        assertNotNull(restored, "the page the undo restored must be readable again")
        assertEquals(
            edited.rotation,
            restored.recipe.rotation,
            "the recipe is the page's edits, so a restore that brought back a blank page would lose " +
                "the user's crop or rotation while looking like a successful undo",
        )
    }

    @Test
    fun `a trashed document's undo removes the trashed timestamp and nothing else`() = runTest {
        val documentId = seedDocument()
        seedFivePages(documentId)
        val created = repository.document(documentId)?.createdAt

        actions.trash(documentId).getOrThrow()
        val trashed = repository.document(documentId)
        assertNotNull(trashed?.trashedAt, "trash must record when, because retention is measured from it")

        actions.restore(documentId).getOrThrow()
        val restored = repository.document(documentId)
        assertNotNull(restored, "a restored document must be readable again")
        assertEquals(null, restored.trashedAt, "restore is the undo of trash, so the row goes back")
        assertEquals(
            created,
            restored.createdAt,
            "restore is a row update, so nothing else about the document may change",
        )
        assertEquals(
            5,
            store.pagesOf(documentId.value).size,
            "trashing touches no page and no file; the trash exists so a delete is reversible",
        )
    }

    @Test
    fun `a turn from the document screen is the person's own and processes the page again`() = runTest {
        val documentId = seedDocument()
        val ids = seedFivePages(documentId)
        val requested = mutableListOf<DocumentId>()
        val screen = DocumentActions(repository, dispatchers, ProcessingRequester { requested += it })

        screen.rotatePage(ids[1], 90).getOrThrow()

        val turned = repository.page(ids[1])?.recipe
        assertEquals(90, turned?.rotation)
        assertEquals(
            RotationSource.USER,
            turned?.rotationSource,
            "a turn marked AUTO would be turned back by the orientation model, which judges a page only once",
        )
        assertEquals(
            listOf(documentId),
            requested,
            "the grid's thumbnail follows the turn only when the page is processed again",
        )
    }

    @Test
    fun `a page reset from the document screen goes back to the crop it was captured with`() = runTest {
        val documentId = seedDocument()
        val ids = seedFivePages(documentId)
        val captured = Quad.FULL
        repository.updateRecipe(ids[0], Recipe(quad = captured, capturedQuad = captured, rotation = 90))

        actions.resetPage(ids[0]).getOrThrow()

        assertEquals(captured, repository.page(ids[0])?.recipe?.capturedQuad, "reset keeps the detected corners to return to")
        assertEquals(captured, repository.page(ids[0])?.recipe?.quad)
    }

    @Test
    fun `a page reset is recoverable from the snapshot taken before it`() = runTest {
        val documentId = seedDocument()
        val ids = seedFivePages(documentId)
        actions.rotatePage(ids[0], 90).getOrThrow()

        actions.resetPage(ids[0]).getOrThrow()

        assertEquals(
            Recipe().rotation,
            repository.page(ids[0])?.recipe?.rotation,
            "reset clears the recipe, which is the destructive half",
        )
        assertTrue(
            store.versionRows().any { it.documentId == documentId.value && it.reason == "reset-page" },
            "reset discards the user's edits, so it must leave a snapshot behind. Without one the " +
                "edit is gone and there is nothing for any undo to restore.",
        )
    }

    @Test
    fun `a copy made from the document screen is processed, and its undo takes the copy away`() = runTest {
        val documentId = seedDocument()
        // The copy reads the original picture, so this page's picture is really on disk.
        val ids = seedFivePages(documentId, pictureOnDisk = true)
        val requested = mutableListOf<DocumentId>()
        val screen = DocumentActions(repository, dispatchers, ProcessingRequester { requested += it })

        val undo = screen.duplicatePage(ids[1]).getOrThrow()

        assertEquals(6, store.pagesOf(documentId.value).size)
        assertEquals(
            listOf(documentId),
            requested,
            "the copy has no picture until the page is processed, so its grid tile stays a skeleton without this",
        )
        undo.undo()
        assertEquals(5, store.pagesOf(documentId.value).size, "the undo removes the copy and nothing else")
    }

    @Test
    fun `a document purge is confirmed rather than undone, and still snapshots first`() = runTest {
        val documentId = seedDocument()
        seedFivePages(documentId)
        // `snapshot` writes its manifest through the file store before inserting the row, so the
        // document directory has to exist for this to be the same path production takes.
        temp.store.documentDir(documentId).mkdirs()

        actions.purge(documentId).getOrThrow()

        assertEquals(null, store.documentRow(documentId.value), "a purge removes the row")
        assertEquals(
            0,
            store.pagesOf(documentId.value).size,
            "the page rows go with the document, which is what the CASCADE foreign key is for",
        )
        assertTrue(
            store.versionRows().any { it.documentId == documentId.value && it.reason == "purge" },
            "purge is the one action with no undo, so the snapshot is the only thing standing between " +
                "a mis-tap and permanent loss. FR-UX-005 answers that with confirmation, not undo — " +
                "which is why `UndoHost.showUndo`'s label is not nullable and this method does not " +
                "return pages to restore.",
        )
    }

    /**
     * Proves the fixture this class leans on is actually enforcing something.
     *
     * **This test earned its place.** With the unique `(documentId, pageIndex)` check commented out of
     * `FakeDocumentStore`, every other test in this class still passed — the repository's undo is
     * correct, so it never produces a collision for the fake to catch. That means the constraint is a
     * guard against a *future* regression rather than something today's code exercises, and a guard
     * nobody has watched fire is exactly what this project has been burned by six times. So it is
     * watched here, on purpose, one commit after the fact.
     */
    @Test
    fun `the fake store refuses a page index collision, which is why the undo test above means anything`() =
        runTest {
            val documentId = seedDocument()
            seedPage(documentId, index = 0)

            val collision = assertFailsWith<IllegalStateException> { seedPage(documentId, index = 0) }

            assertTrue(
                collision.message?.contains("unique (documentId, pageIndex)") == true,
                "A second page at index 0 must be refused the way SQLite refuses it. If the fixture " +
                    "tolerates it, `a deleted page's undo puts every page back where it was` passes " +
                    "against a store that would let the real database throw. Message was: " +
                    "${collision.message}",
            )
        }

    @Test
    fun `a blank title is refused rather than written`() = runTest {
        val documentId = seedDocument()
        val original = repository.document(documentId)?.title

        val result = actions.rename(documentId, "   ")

        val error = result.errorOrNull()
        assertTrue(
            error is OsError.Failed && error.messageKey == "error_title_empty",
            "an empty title must fail with the key the UI shows. Found: $result",
        )
        assertEquals(
            original,
            repository.document(documentId)?.title,
            "and it must not have written a blank title on the way to failing",
        )
    }

    @Test
    fun `a rename trims the title it stores`() = runTest {
        val documentId = seedDocument()

        actions.rename(documentId, "  Bank statement  ").getOrThrow()

        assertEquals(
            "Bank statement",
            repository.document(documentId)?.title,
            "the stored title is what the details sheet and the library row both show, so surrounding " +
                "whitespace from a text field has to be dropped here rather than rendered",
        )
    }

    /**
     * The rule itself, as a list that has to be maintained by hand.
     *
     * The five tests above prove the mechanisms work. They do **not** prove that a sixth destructive
     * action added later comes with one, which is exactly how a requirement like FR-UX-005 rots: the
     * feature ships, and the undo is a follow-up that never happens. So every mutating method on
     * [DocumentActions] is named here beside the way it is reversed, and a [REVERSIBLE] or [CONFIRMED]
     * entry whose method has been renamed or deleted fails this test.
     *
     * It is deliberately a list and not reflection over method names: "is `resetPage` reversible?" is a
     * design question, and a test cannot answer it. What the test does is make the answer a line
     * somebody has to write.
     */
    @Test
    fun `every destructive action on DocumentActions is either reversible or confirmed`() {
        val missing = (REVERSIBLE + CONFIRMED)
            .filterNot { entry -> hasMethodNamed(entry.first) }
            .map { entry -> entry.first }

        assertTrue(
            missing.isEmpty(),
            "These destructive actions no longer exist under the name FR-UX-005's rule gives them: " +
                "$missing. Rename the entry with the method, or delete both — an entry that outlives " +
                "its method is a rule nobody is checking.",
        )
        assertTrue(
            REVERSIBLE.isNotEmpty() && CONFIRMED.isNotEmpty(),
            "A rule whose lists are both empty passes for ever, which is the failure mode this project " +
                "has already paid for six times.",
        )
    }

    /**
     * Whether [DocumentActions] still declares a method by this name.
     *
     * **`startsWith`, not `equals`, and the reason is not cosmetic.** Kotlin mangles the JVM name of any
     * function that takes a value class — `deletePages(List<PageId>)` is emitted as
     * `deletePages-EQgToX8(List, Continuation)`, `purge(DocumentId)` as `purge-jfO-6xg` — so an exact
     * match finds only the handful of methods whose parameters are all plain types. The first version of
     * this check did that, and reported six of the seven actions as missing. The mangled suffix is a hash
     * of the signature, so the prefix is the stable part and the part worth asserting.
     */
    private fun hasMethodNamed(name: String): Boolean =
        DocumentActions::class.java.methods.any { it.name.startsWith(name) }

    // ---------------------------------------------------------------- fixtures

    private suspend fun seedDocument(): DocumentId {
        val documentId = Ids.document()
        store.seedDocument(
            DocumentEntity(
                id = documentId.value,
                kind = "SCAN",
                title = "Scan 7 Oct 2026 14:05",
                docType = "document",
                typeConfidence = null,
                pageCount = 0,
                sizeBytes = 0,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = CREATED_AT,
                updatedAt = CREATED_AT,
                trashedAt = null,
                isDraft = false,
            ),
        )
        return documentId
    }

    /** One page at [index]. Throws if that index is already taken, as the real schema would. */
    private fun seedPage(documentId: DocumentId, index: Int, pictureOnDisk: Boolean = false): PageId {
        val pageId = Ids.page()
        // A path, not a file, unless the operation under test copies the picture: then the file is really written. Resolving it
        // through `temp.store` at field-initialisation time would read the rule before JUnit has run it, so it is done per test.
        val originalPath = if (pictureOnDisk) {
            temp.store.originalFile(documentId, pageId, "jpg").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1))
            }.absolutePath
        } else {
            "docs/${documentId.value}/pages/${pageId.value}/original.jpg"
        }
        store.seedPage(
            PageEntity(
                id = pageId.value,
                documentId = documentId.value,
                pageIndex = index,
                originalPath = originalPath,
                recipeJson = RecipeCodec.encode(Recipe()),
                recipeVersion = 1,
                engineVersion = "test",
                renderPath = null,
                thumbPath = null,
                width = 100,
                height = 100,
                originalHash = "hash-$index",
            ),
        )
        return pageId
    }

    /** Five pages, because a middle-page delete is the case the index constraint actually catches. */
    private fun seedFivePages(documentId: DocumentId, pictureOnDisk: Boolean = false): List<PageId> =
        (0 until 5).map { index -> seedPage(documentId, index, pictureOnDisk) }

    private companion object {
        const val CREATED_AT = 1_700_000_000_000L

        /**
         * Method name, the requirement half it satisfies, and the reason it is that half.
         *
         * `restorePages` is named rather than `deletePages` because the undo is the method that exists;
         * `trash`'s counterpart is [DocumentActions.restore].
         */
        val REVERSIBLE = listOf(
            Triple("deletePages", "FR-UX-005", "the removed pages come back, and the survivors move down"),
            Triple("restorePages", "FR-UX-005", "the undo of deletePages"),
            Triple("trash", "FR-LIB-006", "restorable for the whole 30-day retention window"),
            Triple("restore", "FR-LIB-006", "the undo of trash"),
            Triple("resetPage", "FR-UX-005", "the pre-reset state is in the version snapshot"),
        )

        /**
         * The other half of the rule: actions with no undo, which the UI must confirm first.
         *
         * `purge` snapshots and then deletes for good; `purgeExpired` does the same on a timer. Neither
         * can be offered as a snackbar undo, because there is nothing left to restore from once the
         * files are gone.
         */
        val CONFIRMED = listOf(
            Triple("purge", "FR-UX-005", "irreversible; confirmed before it runs, and snapshots first"),
            Triple("purgeExpired", "FR-LIB-006", "irreversible; runs without a user present"),
        )
    }
}
