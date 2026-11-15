// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * The single app database (ADR-0014).
 *
 * One Room 3 database, because the library and search query across features; feature-private state
 * that is never queried with documents goes into that feature's DataStore instead.
 *
 * BundledSQLiteDriver gives one SQLite version with FTS5 compiled in on every API level
 * (ADR-0010), which is what makes Phase 10's word and trigram tables possible.
 */
@Database(
    entities = [
        DocumentEntity::class,
        PageEntity::class,
        OcrResultEntity::class,
        VersionEntity::class,
        ExportPresetEntity::class,
        // The text the search indexes are built over (M1 1.10-01). The FTS5 tables and their triggers sit beside it,
        // created by `SearchSchema`, because Room cannot verify their tokenizers at build time.
        PageTextEntity::class,
        // What the barcode mode read (M1 1.7-09): a log the person can clear, kept apart from the documents because a
        // scanned code is not a document and clearing one must never touch the other.
        BarcodeScanEntity::class,
        // The ledger of every request the app made or was refused (M1 1.9-02): kept across restarts, because a ledger
        // that forgets at every launch is not evidence of anything.
        EgressEntryEntity::class,
        // What was read off a business card or a passport (M1 1.14-03): one JSON row per document.
        DocumentFieldsEntity::class,
        // The date, issuer and title read from the text, with their pages, boxes and confidence (M1 2.3-02, schema 10).
        ExtractedFieldEntity::class,
        // The folder tree, the tags and which documents carry them (M2 2.1, FR-LIB-002). Schema 11, by MIGRATION_10_11.
        FolderEntity::class,
        TagEntity::class,
        DocumentTagEntity::class,
        // The expense ledger's categories and entries (M2 6.2, FR-AI-012), warranties (FR-AI-013) and what was read from financial
        // paper (FR-AI-008, FR-AI-009). Schema 20, by MIGRATION_19_20, see MigrationMoney.kt.
        ExpenseCategoryEntity::class,
        ExpenseEntryEntity::class,
        WarrantyEntity::class,
        FinancialReadEntity::class,
        // Notes, voice notes and links, people and their assignments, kits and their checklists, and the Home tiles (M2 6.6,
        // schema 21, by MIGRATION_20_21). See ShelfEntities.kt.
        NoteEntity::class,
        LinkedDocumentEntity::class,
        PersonEntity::class,
        DocumentPersonEntity::class,
        KitEntity::class,
        KitItemEntity::class,
        HomeTileEntity::class,
        // The inbox of proposals, the history of AI changes, the classifier's examples, correspondents and custom
        // typed fields (M6 6.1). Schema 18, by MIGRATION_17_18.
        SuggestionEntity::class,
        AiChangeEntity::class,
        ClassifierExampleEntity::class,
        CorrespondentEntity::class,
        CustomFieldDefEntity::class,
        CustomFieldValueEntity::class,
        // The upload queue (phase 2.4, FR-SND-007): one row per document and destination, so a send survives a reboot and
        // a retry never sends the same content twice (NFR-REL-003).
        UploadJobEntity::class,
        // How each PDF document was laid out in the viewer (M3 3.1, schema 13): one row per PDF document.
        PdfViewStateEntity::class,
        // The chunks of each page's text and, once an embedder has run, their vectors (M6 6.4, schema 14).
        TextChunkEntity::class,
        // The smart folders: saved searches that are run again whenever the library changes (M6 6.4, FR-LIB-010).
        SavedSearchEntity::class,
        // The automation rules and the log of what they did (M6 6.5, FR-WFL-001, schema 15): one row per rule, one per
        // rule-and-document event, so a rule acts once per event and every change can be taken back.
        AutomationRuleEntity::class,
        RuleLogEntity::class,
        // Where each PDF was read, its theme and keep-awake switch (M3 3.2, schema 16): one row per PDF document.
        PdfReadingStateEntity::class,
        // The PDFs opened from outside the library, most recent first (M3 3.2, schema 16).
        ExternalPdfEntity::class,
        // The due dates read from the text, the page fingerprints, the reference numbers and the links the person made
        // (M6 6.3, FR-AI-011, 015, 016). Schema 17, by MIGRATION_16_17.
        DocumentDueEntity::class,
        PageFingerprintEntity::class,
        DocumentReferenceEntity::class,
        DocumentLinkEntity::class,
        // The requests in the text that are not dates (M6 6.3, FR-AI-011). Also schema 17.
        DocumentActionEntity::class,
        // The signature library and the placements that wait for finalising (M3 3.4, schema 22): see Signatures.kt.
        SignatureAssetEntity::class,
        SignaturePlacementEntity::class,
        // Saved PDF recipes, their batch runs and each run's per-document progress (M5 5.5, FR-WFL-003). Schema 24, by
        // MIGRATION_23_24, which also gives `version` its size.
        RecipeEntity::class,
        RecipeRunEntity::class,
        RecipeRunItemEntity::class,
        // The destination profiles: a named way of sending to a destination, with its own folder, format and naming (M7 7.1,
        // FR-SND-008). Schema 25, by MIGRATION_24_25. The password is a vault secret, never a column.
        DestinationProfileEntity::class,
        // The generic Trash: everything removable that is not a document (Milestone R D3, schema 26, by MIGRATION_25_26).
        // Documents keep their own `trashedAt`. See TrashItems.kt.
        TrashItemEntity::class,
        // One automation model: rules and recipes as one shape (Milestone R, R.7, D10). Schema 28, by MIGRATION_27_28.
        AutomationEntity::class,
    ],
    version = OpenScannerDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        // 2 -> 3 (M1 1.4-07): `page.qualityFlags` and `page.qualityDismissed`, both with a default, which is the
        // one kind of change Room can migrate without being told how.
        AutoMigration(from = 2, to = 3),
        // 3 -> 4 (M1 1.5-04): `document.coverThumb`, nullable; rows start without a cover and
        // gain one the next time the document is touched or its pipeline runs.
        AutoMigration(from = 3, to = 4),
        // 4 -> 5 (M1 1.7-09): the `barcode_scan` table, new, which is the other change Room migrates unaided.
        AutoMigration(from = 4, to = 5),
        // 5 -> 6 (M1 1.9-02): the `egress_entry` table, new.
        AutoMigration(from = 5, to = 6),
        // 6 -> 7 (M1 1.10-01): `ocr_fts` (FTS4) goes, `page_text` arrives, and the spec adds the FTS5 indexes.
        AutoMigration(from = 6, to = 7, spec = Migration6To7::class),
        // 7 -> 8 (M1 1.14-03): the `document_fields` table, new.
        AutoMigration(from = 7, to = 8),
        // 8 -> 9 (M1 1.16-03): `document.asn` and `document.barcode`, both nullable.
        AutoMigration(from = 8, to = 9),
    ],
)
abstract class OpenScannerDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    abstract fun pageDao(): PageDao

    abstract fun ocrResultDao(): OcrResultDao

    abstract fun versionDao(): VersionDao

    abstract fun exportPresetDao(): ExportPresetDao

    abstract fun barcodeScanDao(): BarcodeScanDao

    abstract fun egressEntryDao(): EgressEntryDao

    abstract fun searchDao(): SearchDao

    abstract fun documentFieldsDao(): DocumentFieldsDao

    abstract fun extractedFieldDao(): ExtractedFieldDao
    abstract fun folderDao(): FolderDao

    abstract fun tagDao(): TagDao
    abstract fun uploadJobDao(): UploadJobDao
    abstract fun pdfViewStateDao(): PdfViewStateDao
    abstract fun semanticDao(): SemanticDao

    abstract fun cardDao(): CardDao

    abstract fun noteDao(): NoteDao

    abstract fun linkDao(): LinkDao

    abstract fun personDao(): PersonDao

    abstract fun kitDao(): KitDao

    abstract fun homeTileDao(): HomeTileDao

    abstract fun automationRuleDao(): AutomationRuleDao

    abstract fun ruleLogDao(): RuleLogDao

    abstract fun pdfReadingStateDao(): PdfReadingStateDao

    abstract fun externalPdfDao(): ExternalPdfDao

    abstract fun proactiveDao(): ProactiveDao

    abstract fun expenseDao(): ExpenseDao

    abstract fun warrantyDao(): WarrantyDao

    abstract fun financialReadDao(): FinancialReadDao
    abstract fun recipeDao(): RecipeDao

    abstract fun suggestionDao(): SuggestionDao

    abstract fun aiChangeDao(): AiChangeDao

    abstract fun classifierDao(): ClassifierDao

    abstract fun correspondentDao(): CorrespondentDao

    abstract fun customFieldDao(): CustomFieldDao

    abstract fun signatureDao(): SignatureDao

    abstract fun destinationProfileDao(): DestinationProfileDao

    abstract fun trashItemDao(): TrashItemDao

    /** The automations (R.7): rules and recipes converted into one table. */
    abstract fun automationDao(): AutomationDao

    companion object {
        /**
         * Schema version 2, and **the baseline this app ships from** (plan decision D6).
         *
         * Version 1 was built during development and never left this machine, so there is no install to
         * migrate and no `Migration(1, 2)` to write. Earlier revisions of this comment implied one existed,
         * which was wrong in a way that mattered: a reader would have looked for it, found nothing, and
         * concluded something was missing rather than that it was never needed.
         *
         * Version 2 is where the search indexes arrive, and they are why a future migration will be
         * unavoidable: an FTS virtual table is not something Room can infer, because its
         * `CREATE VIRTUAL TABLE` statement names the tokenizer, and getting that wrong produces an index
         * that silently matches nothing. That is also why the schema is exported — `schemas/1.json` and
         * `schemas/2.json` are the record every later migration is checked against.
         *
         * **From version 2 on, every schema change ships a `Migration` and a test beside it.** No release
         * after this one may move [VERSION] without both.
         */
        /**
         * Schema 31: an index on `ai_change.createdAt` for the AI history's newest-first list (R14c-017, see MigrationSchema31.kt).
         * Schema 30: no table change; the stored subtitles and the zero letterhead hashes are cleared (see MigrationSchema30.kt).
         * Schema 29: the PDF copy link, the import hash, the export size, the stored sort keys and the upload queue's foreign key
         * (the 2026-10-29 review, see MigrationSchema29.kt). Schema 28 was the automations (Milestone R, R.7).
         */
        const val VERSION: Int = 31

        const val NAME: String = "openscanner.db"

        /**
         * The versions this build does not migrate, and may therefore drop and recreate.
         *
         * Exactly one entry, `1`, and it is a development-install convenience rather than a policy: a
         * database created by an earlier build on a developer's machine or an emulator is recreated rather
         * than failing to open, because there is nothing in it worth preserving. **No shipped install is
         * below version 2**, so this cannot discard a user's library — and if a version 1 ever had shipped,
         * this line would be exactly how it was silently wiped, which is why it is stated here rather than
         * left implicit.
         *
         * It is deliberately **not** a bare `fallbackToDestructiveMigration()`: that would let every future
         * version be dropped without a migration, turning a forgotten migration into silent data loss
         * instead of a crash in development.
         */
        val FALLBACK_FROM_VERSIONS: IntArray = intArrayOf(1)
    }
}

/**
 * Builds the database. Kept out of the graph's way so a test can build its own instance.
 */
object DatabaseFactory {
    /**
     * The app's database.
     *
     * The destructive fallback is applied here and **not** in [createInMemory]: an in-memory database is
     * created from nothing on every run, so there is no version for it to fall back from, and applying the
     * call there would suggest the two builders differ in policy when the difference is the file.
     */
    fun create(context: Context, name: String = OpenScannerDatabase.NAME): OpenScannerDatabase =
        Room.databaseBuilder<OpenScannerDatabase>(
            context = context.applicationContext,
            name = name,
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addCallback(SearchIndexCallback)
            // 9 -> 10 (M2 2.3): the title lock and the extracted fields. Hand-written, see MigrationAutoNaming.kt.
            // 10 -> 11 (M2 2.1): folders, tags, and `document.folderId`. Hand-written, see MigrationOrganize.kt.
            // 17 -> 18 (M6 6.1): the suggestion inbox, AI history, classifier examples, correspondents, custom fields.
            // 11 -> 12 (M2 2.4): the upload queue's `upload_job` table. Hand-written, see MigrationSend.kt.
            // 12 -> 13 (M3 3.1): the PDF viewer's `pdf_view_state` table. See MigrationPdfDocuments.kt.
            // 13 -> 14 (M6 6.4): the text chunks and the smart folders. See MigrationSemantic.kt.
            // 14 -> 15 (M6 6.5): the rules and the rule log. See MigrationRules.kt.
            // 15 -> 16 (M3 3.2): `pdf_reading_state` and `external_pdf`. Hand-written, see MigrationReading.kt.
            // 16 -> 17 (M6 6.3): due dates, requests, page fingerprints, references and links. See MigrationProactive.kt.
            // 17 -> 18 (M6 6.1): registered by its phase. See MigrationSuggestions.kt.
            // 18 -> 19 (M4 4.4): the trim-margins flag on `pdf_view_state`. Hand-written, see MigrationViewerPro.kt.
            // 19 -> 20 (M2 6.2): the expense ledger, warranties and financial reads. Hand-written, see MigrationMoney.kt.
            // 20 -> 21 (M2 6.6): notes, links, people, kits, Home tiles, `document.sensitive`, the barcode symbology and
            // the note soft delete. See MigrationShelves.kt.
            // 21 -> 22 (M3 3.4): the signature library and pending placements. See MigrationSignatures.kt. Last, by the owner's numbering.
            .addMigrations(
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19,
                MIGRATION_19_20,
                MIGRATION_20_21,
                MIGRATION_21_22,
                // 22 -> 23 (M5 5.1): no table change; the slot the workbench was given.
                MIGRATION_22_23,
                // 23 -> 24 (M5 5.5): `version.sizeBytes`, and the recipe tables. Registered last, after the earlier migrations.
                MIGRATION_23_24,
                // 24 -> 25 (M7 7.1): the destination profiles table. Hand-written, see MigrationProfiles.kt.
                MIGRATION_24_25,
                // 25 -> 26 (Milestone R, R.2): the generic Trash's `trash_item` table. Hand-written, see MigrationTrash.kt.
                MIGRATION_25_26,
                // 26 -> 27 (Milestone R, R.5): `documents.first_line` and `documents.source_app`. See MigrationFirstLine.kt.
                MIGRATION_26_27,
                // 27 -> 28 (Milestone R, R.7): the `automation` table, converted from rules and recipes. See MigrationAutomation.kt.
                MIGRATION_27_28,
                // 28 -> 29 (2026-10-29 review): PDF copy link, import hash, export size, sort keys, upload_job foreign key.
                // Hand-written with a Kotlin backfill of the sort keys, see MigrationSchema29.kt.
                MIGRATION_28_29,
                // 29 -> 30 (A14-X, A9e-022): clears the stored subtitles and the zero letterhead hashes. See MigrationSchema30.kt.
                MIGRATION_29_30,
                // 30 -> 31 (R14c-017): the AI history's `ai_change.createdAt` index. See MigrationSchema31.kt.
                MIGRATION_30_31,
            )
            .fallbackToDestructiveMigrationFrom(
                // `dropAllTables = true`: Room 3 asks whether the fallback may drop *all* tables or only
                // those it can map. A dev install's database is being thrown away either way, so the
                // stronger form is the honest one — leaving a table behind would produce a database that
                // is neither the old schema nor the new one.
                dropAllTables = true,
                startVersions = OpenScannerDatabase.FALLBACK_FROM_VERSIONS,
            )
            .build()

    /** An in-memory database for tests; never used by the app. */
    fun createInMemory(context: Context): OpenScannerDatabase =
        Room.inMemoryDatabaseBuilder<OpenScannerDatabase>(context.applicationContext)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addCallback(SearchIndexCallback)
            .build()
}

/** Creates the FTS5 indexes when the database is created from nothing (an upgrade gets them from `Migration6To7`). */
private object SearchIndexCallback : RoomDatabase.Callback() {
    override suspend fun onCreate(connection: SQLiteConnection) {
        SearchSchema.create(connection)
    }
}
