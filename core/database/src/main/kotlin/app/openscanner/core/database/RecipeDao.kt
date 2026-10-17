// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/** Saved recipes and their batch runs (FR-WFL-003, phase 5.5, schema 24). */
@Dao
interface RecipeDao {
    @Query("SELECT * FROM recipe ORDER BY name ASC")
    fun observeRecipes(): Flow<List<RecipeEntity>>

    @Query("SELECT * FROM recipe WHERE id = :id")
    suspend fun recipe(id: String): RecipeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecipe(recipe: RecipeEntity)

    @Query("DELETE FROM recipe WHERE id = :id")
    suspend fun deleteRecipe(id: String)

    @Insert
    suspend fun insertRun(run: RecipeRunEntity)

    @Query("SELECT * FROM recipe_run WHERE id = :id")
    suspend fun run(id: String): RecipeRunEntity?

    @Query("UPDATE recipe_run SET finished = :finished, updatedAt = :now WHERE id = :id")
    suspend fun setRunFinished(id: String, finished: Boolean, now: Long)

    @Query("DELETE FROM recipe_run WHERE id = :id")
    suspend fun deleteRun(id: String)

    @Insert
    suspend fun insertItems(items: List<RecipeRunItemEntity>)

    @Query("SELECT * FROM recipe_run_item WHERE runId = :runId ORDER BY position ASC")
    suspend fun items(runId: String): List<RecipeRunItemEntity>

    @Query(
        "UPDATE recipe_run_item SET state = :state, failedStep = :failedStep, reasonKey = :reasonKey " +
            "WHERE runId = :runId AND documentId = :documentId",
    )
    suspend fun setItemState(runId: String, documentId: String, state: String, failedStep: String?, reasonKey: String?)

    @Query("UPDATE recipe_run_item SET publishedId = :publishedId WHERE runId = :runId AND documentId = :documentId")
    suspend fun setItemPublished(runId: String, documentId: String, publishedId: String)

    @Query("UPDATE recipe_run_item SET completedSteps = :completedSteps, title = :title WHERE runId = :runId AND documentId = :documentId")
    suspend fun setItemProgress(runId: String, documentId: String, completedSteps: Int, title: String)
}
