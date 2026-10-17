// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 19 to 20 (M2 phase 6.2): the expense ledger's categories and entries, warranties, and what was read from financial paper.
 *
 * Written by hand, as the 10-to-11 migration is, because each statement is what Room generates for the entities in `MoneyEntities.kt`:
 * the same index names, the same defaults and the same foreign keys, so Room's validation finds exactly what it expects. Everything is
 * additive: four new tables and their indexes, and no existing row changes.
 *
 * The statements are the source of truth the device test (`MigrationMoneyTest`) validates against the exported `20.json`.
 */
object MigrationMoney {
    val statements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS `expense_category` (
            `id` TEXT NOT NULL,
            `builtInKey` TEXT,
            `name` TEXT NOT NULL,
            `sortOrder` INTEGER NOT NULL DEFAULT 0,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_expense_category_name` ON `expense_category` (`name`)",
        """
        CREATE TABLE IF NOT EXISTS `expense_entry` (
            `id` TEXT NOT NULL,
            `documentId` TEXT,
            `vendor` TEXT NOT NULL,
            `occurredOn` TEXT NOT NULL,
            `amountMinor` INTEGER NOT NULL,
            `taxMinor` INTEGER,
            `currency` TEXT NOT NULL,
            `categoryId` TEXT,
            `note` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
            FOREIGN KEY(`categoryId`) REFERENCES `expense_category`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_expense_entry_occurredOn` ON `expense_entry` (`occurredOn`)",
        "CREATE INDEX IF NOT EXISTS `index_expense_entry_categoryId` ON `expense_entry` (`categoryId`)",
        "CREATE INDEX IF NOT EXISTS `index_expense_entry_documentId` ON `expense_entry` (`documentId`)",
        """
        CREATE TABLE IF NOT EXISTS `warranty` (
            `id` TEXT NOT NULL,
            `product` TEXT NOT NULL,
            `model` TEXT NOT NULL,
            `serial` TEXT NOT NULL,
            `purchasedOn` TEXT NOT NULL,
            `months` INTEGER NOT NULL,
            `receiptDocumentId` TEXT,
            `photoDocumentId` TEXT,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`receiptDocumentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
            FOREIGN KEY(`photoDocumentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_warranty_receiptDocumentId` ON `warranty` (`receiptDocumentId`)",
        "CREATE INDEX IF NOT EXISTS `index_warranty_photoDocumentId` ON `warranty` (`photoDocumentId`)",
        "CREATE INDEX IF NOT EXISTS `index_warranty_purchasedOn` ON `warranty` (`purchasedOn`)",
        """
        CREATE TABLE IF NOT EXISTS `financial_read` (
            `documentId` TEXT NOT NULL,
            `source` TEXT NOT NULL,
            `json` TEXT NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`documentId`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
    )
}

/** The migration from schema 19 to 20. Registered in `DatabaseFactory`. */
object MIGRATION_19_20 : Migration(19, 20) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationMoney.statements.forEach { connection.execSQL(it) }
    }
}
