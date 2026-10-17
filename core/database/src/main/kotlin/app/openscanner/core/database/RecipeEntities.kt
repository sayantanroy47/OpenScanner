// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.PrimaryKey

/**
 * A saved recipe (FR-WFL-003, phase 5.5, schema 24): its name for the list, and the whole recipe as the JSON the codec writes, so
 * an exported file and a stored recipe are the same text.
 */
@Entity(tableName = "recipe")
data class RecipeEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "definition") val definition: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * One batch run of a recipe (phase 5.5, schema 24). The recipe is stored as it was when the run started, so editing a saved recipe
 * never changes a run that is still going. [finished] is set when every document has been handled.
 */
@Entity(tableName = "recipe_run")
data class RecipeRunEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "recipeJson") val recipeJson: String,
    @ColumnInfo(name = "finished") val finished: Boolean,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * One document of a run (phase 5.5, schema 24): its state, how many steps are done, and the step and reason when it failed. The
 * row is the run's progress: a run killed in the middle resumes from these columns. [position] is the order the run handles them.
 * Rows go with their run.
 */
@Entity(
    tableName = "recipe_run_item",
    primaryKeys = ["runId", "documentId"],
    foreignKeys = [
        ForeignKey(
            entity = RecipeRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RecipeRunItemEntity(
    @ColumnInfo(name = "runId") val runId: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "sourcePath") val sourcePath: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "completedSteps") val completedSteps: Int,
    @ColumnInfo(name = "failedStep") val failedStep: String?,
    @ColumnInfo(name = "reasonKey") val reasonKey: String?,
    /** The library document the working file became once published; null before that (so a resumed run does not publish twice). */
    @ColumnInfo(name = "publishedId") val publishedId: String?,
)
