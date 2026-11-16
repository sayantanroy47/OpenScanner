// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.signature

import app.openscanner.core.database.SignatureAssetEntity
import app.openscanner.core.database.SignatureDao
import app.openscanner.core.database.SignaturePlacementEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.secrets.SecretStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.testAead
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The signature library and the pending placements (M3 3.4). The DAO is an in-memory double that cascades the way the database
 * does; the secret store is real, with a real AEAD, so the picture is checked to be sealed and not plain.
 */
class SignatureRepositoryTest {
    private lateinit var directory: File
    private lateinit var secrets: SecretStore
    private lateinit var dao: InMemorySignatureDao
    private var clock = 1_000L
    private var sequence = 0

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("signature-test").toFile()
        secrets = SecretStore(testAead(), File(directory, "secrets.json"))
        dao = InMemorySignatureDao()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun repository(): SignatureRepository = SignatureRepository(
        dao = dao,
        secrets = secrets,
        // Eager, like every other repository test here: runTest owns its own scheduler, and a standard dispatcher's scheduler
        // is a second one, which runTest rejects the first time the repository's work is queued on it.
        dispatchers = TestDispatchers(eager = true),
        newId = { "id-${++sequence}" },
        now = { clock++ },
    )

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    @Test
    fun adding_an_entry_lists_it_with_its_kind_label_and_size() = runTest {
        val repo = repository()
        val added = repo.addAsset(kind = "SIGNATURE", label = "Me", png = png, widthPx = 300, heightPx = 120)
        assertThat(added.id).isEqualTo("id-1")
        val listed = repo.library()
        assertThat(listed).containsExactly(added)
        assertThat(listed[0].kind).isEqualTo("SIGNATURE")
        assertThat(listed[0].label).isEqualTo("Me")
        assertThat(listed[0].widthPx).isEqualTo(300)
        assertThat(listed[0].heightPx).isEqualTo(120)
    }

    @Test
    fun the_picture_is_sealed_and_reads_back_exactly() = runTest {
        val repo = repository()
        val added = repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        assertThat(repo.picture(added.id)!!.toList()).isEqualTo(png.toList())
        // The file on disk is never the PNG bytes.
        val onDisk = File(directory, "secrets.json").readText()
        // The picture's own bytes in Base64, not the letters "PNG": the sealed value is random Base64, and one run in a few hundred
        // spelled PNG by chance and failed (round 4).
        val plain = java.util.Base64.getEncoder().encodeToString(png)
        assertThat(onDisk).doesNotContain(plain)
        assertThat(onDisk).doesNotContain(plain.take(16))
        assertThat(onDisk).contains(SignatureRepository.pictureName(added.id))
    }

    @Test
    fun each_entry_keeps_its_own_picture() = runTest {
        val repo = repository()
        val first = repo.addAsset("SIGNATURE", "A", png, 10, 10)
        val second = repo.addAsset("INITIALS", "B", byteArrayOf(9, 9, 9), 10, 10)
        assertThat(repo.picture(first.id)!!.toList()).isEqualTo(png.toList())
        assertThat(repo.picture(second.id)!!.toList()).containsExactly(9.toByte(), 9.toByte(), 9.toByte()).inOrder()
    }

    @Test
    fun the_library_is_newest_first() = runTest {
        val repo = repository()
        val older = repo.addAsset("SIGNATURE", "old", png, 10, 10)
        val newer = repo.addAsset("INITIALS", "new", png, 10, 10)
        assertThat(repo.library().map { it.id }).containsExactly(newer.id, older.id).inOrder()
    }

    @Test
    fun removing_an_entry_removes_its_picture_and_its_placements() = runTest {
        val repo = repository()
        val asset = repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        val doc = DocumentId("doc-1")
        repo.savePlacement(placement(id = "p1", documentId = doc.value, assetId = asset.id))
        repo.removeAsset(asset.id)
        assertThat(repo.asset(asset.id)).isNull()
        assertThat(repo.picture(asset.id)).isNull()
        assertThat(repo.placements(doc)).isEmpty()
    }

    @Test
    fun adding_an_entry_with_no_picture_or_no_size_is_refused() = runTest {
        val repo = repository()
        assertThat(runCatching { repo.addAsset("SIGNATURE", "x", ByteArray(0), 1, 1) }.isFailure).isTrue()
        assertThat(runCatching { repo.addAsset("SIGNATURE", "x", png, 0, 1) }.isFailure).isTrue()
    }

    @Test
    fun a_placement_saves_moves_and_is_listed_for_its_document_in_page_order() = runTest {
        val repo = repository()
        val asset = repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        val doc = DocumentId("doc-7")
        repo.savePlacement(placement(id = "late", documentId = doc.value, assetId = asset.id, pageIndex = 3))
        repo.savePlacement(placement(id = "early", documentId = doc.value, assetId = asset.id, pageIndex = 0))
        repo.savePlacement(placement(id = "other", documentId = "doc-8", assetId = asset.id, pageIndex = 0))

        assertThat(repo.placements(doc).map { it.id }).containsExactly("early", "late").inOrder()

        repo.savePlacement(placement(id = "early", documentId = doc.value, assetId = asset.id, pageIndex = 0, centreX = 77f))
        assertThat(repo.placement("early")!!.centreX).isEqualTo(77f)
        assertThat(repo.placements(doc)).hasSize(2)
    }

    @Test
    fun removing_one_placement_leaves_the_others() = runTest {
        val repo = repository()
        val asset = repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        val doc = DocumentId("doc-9")
        repo.savePlacement(placement(id = "a", documentId = doc.value, assetId = asset.id))
        repo.savePlacement(placement(id = "b", documentId = doc.value, assetId = asset.id))
        repo.removePlacement("a")
        assertThat(repo.placements(doc).map { it.id }).containsExactly("b")
    }

    @Test
    fun clearing_a_document_drops_only_its_placements() = runTest {
        val repo = repository()
        val asset = repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        repo.savePlacement(placement(id = "a", documentId = "doc-a", assetId = asset.id))
        repo.savePlacement(placement(id = "b", documentId = "doc-b", assetId = asset.id))
        repo.clearPlacements(DocumentId("doc-a"))
        assertThat(repo.placements(DocumentId("doc-a"))).isEmpty()
        assertThat(repo.placements(DocumentId("doc-b"))).hasSize(1)
    }

    @Test
    fun renaming_an_entry_keeps_its_id_and_its_picture() = runTest {
        val repo = repository()
        val added = repo.addAsset("SIGNATURE", "Old", png, 300, 120)
        repo.renameAsset(added.id, "  Work signature  ")
        assertThat(repo.asset(added.id)!!.label).isEqualTo("Work signature")
        assertThat(repo.picture(added.id)!!.toList()).isEqualTo(png.toList())
    }

    @Test
    fun a_stamp_placement_is_saved_with_its_text_and_colour_and_no_picture() = runTest {
        val repo = repository()
        val doc = DocumentId("doc-stamp")
        repo.savePlacement(
            placement(id = "s1", documentId = doc.value, assetId = null).copy(stampText = "17 Oct 2026", colourRgb = 0x1F4FBF),
        )
        val saved = repo.placement("s1")!!
        assertThat(saved.assetId).isNull()
        assertThat(saved.stampText).isEqualTo("17 Oct 2026")
        assertThat(saved.colourRgb).isEqualTo(0x1F4FBF)
    }

    @Test
    fun the_library_flow_follows_changes() = runTest {
        val repo = repository()
        val flow: Flow<List<SignatureAssetRecord>> = repo.observeLibrary()
        assertThat(flow.first()).isEmpty()
        repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        assertThat(flow.first()).hasSize(1)
    }

    private fun placement(
        id: String,
        documentId: String,
        assetId: String?,
        pageIndex: Int = 0,
        centreX: Float = 100f,
    ) = SignaturePlacementRecord(
        id = id,
        documentId = documentId,
        pageIndex = pageIndex,
        centreX = centreX,
        centreY = 200f,
        widthPt = 150f,
        heightPt = 60f,
        rotationDegrees = 0f,
        assetId = assetId,
        colourRgb = null,
        stampText = null,
    )

    @Test
    fun a_refused_entry_row_takes_its_sealed_picture_with_it() = runTest {
        val repo = repository()
        dao.failingWrites = 1
        val refused = runCatching { repo.addAsset("SIGNATURE", "Me", png, 300, 120) }
        assertThat(refused.isFailure).isTrue()
        assertThat(repo.library()).isEmpty()
        assertThat(repo.picture("id-1")).isNull()
    }

    @Test
    fun a_clear_refused_once_is_tried_again_so_a_retry_does_not_sign_twice() = runTest {
        val repo = repository()
        val added = repo.addAsset("SIGNATURE", "Me", png, 300, 120)
        val document = DocumentId("d1")
        repo.savePlacement(placement(id = "p1", documentId = document.value, assetId = added.id))
        dao.failingWrites = 1
        repo.clearPlacements(document)
        assertThat(repo.placements(document)).isEmpty()
    }

    /** A DAO over maps, with the database's cascades: removing an asset removes the placements that use it. */
    private class InMemorySignatureDao : SignatureDao {
        /** How many of the next writes are refused, as a locked or full database refuses them. */
        var failingWrites = 0

        private fun refuse() {
            if (failingWrites > 0) {
                failingWrites--
                error("the database refused the write")
            }
        }

        private val assets = MutableStateFlow<Map<String, SignatureAssetEntity>>(emptyMap())
        private val placements = MutableStateFlow<Map<String, SignaturePlacementEntity>>(emptyMap())

        override fun observePlacedAssetIds(): Flow<List<String>> = placements.map { all -> all.values.mapNotNull { it.assetId } }

        override fun observeAssets(): Flow<List<SignatureAssetEntity>> =
            assets.map { map -> sortedAssets(map) }

        override suspend fun assets(): List<SignatureAssetEntity> = sortedAssets(assets.value)

        override suspend fun asset(id: String): SignatureAssetEntity? = assets.value[id]

        override suspend fun upsertAsset(row: SignatureAssetEntity) {
            refuse()
            assets.value = assets.value + (row.id to row)
        }

        override suspend fun renameAsset(id: String, label: String) {
            val row = assets.value[id] ?: return
            assets.value = assets.value + (id to row.copy(label = label))
        }

        override suspend fun deleteAsset(id: String) {
            assets.value = assets.value - id
            placements.value = placements.value.filterValues { it.assetId != id }
        }

        override fun observePlacements(documentId: String): Flow<List<SignaturePlacementEntity>> =
            placements.map { map -> sortedPlacements(map, documentId) }

        override suspend fun placements(documentId: String): List<SignaturePlacementEntity> =
            sortedPlacements(placements.value, documentId)

        override suspend fun placement(id: String): SignaturePlacementEntity? = placements.value[id]

        override suspend fun upsertPlacement(row: SignaturePlacementEntity) {
            placements.value = placements.value + (row.id to row)
        }

        override suspend fun deletePlacement(id: String) {
            placements.value = placements.value - id
        }

        override suspend fun clearPlacements(documentId: String) {
            refuse()
            placements.value = placements.value.filterValues { it.documentId != documentId }
        }

        private fun sortedAssets(map: Map<String, SignatureAssetEntity>) =
            map.values.sortedWith(compareByDescending<SignatureAssetEntity> { it.createdAt }.thenBy { it.id })

        private fun sortedPlacements(map: Map<String, SignaturePlacementEntity>, documentId: String) =
            map.values
                .filter { it.documentId == documentId }
                .sortedWith(compareBy<SignaturePlacementEntity> { it.pageIndex }.thenBy { it.id })
    }
}
