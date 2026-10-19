// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/**
 * One destination profile (M7 phase 7.1, FR-SND-008, schema 25).
 *
 * The columns mirror `DestinationProfile` in `core:model`. [position] is the order the profiles are listed in; it is named
 * `position` rather than `order` because `ORDER` is a keyword in the SQL the DAO writes. [hasPassword] is a flag only: the password
 * itself is a vault secret, so no column ever holds it.
 */
@Entity(tableName = "destination_profile")
data class DestinationProfileEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "destinationId") val destinationId: String,
    @ColumnInfo(name = "subfolder") val subfolder: String?,
    @ColumnInfo(name = "format") val format: String,
    @ColumnInfo(name = "namingTemplate") val namingTemplate: String?,
    @ColumnInfo(name = "compressionPresetId") val compressionPresetId: String?,
    @ColumnInfo(name = "hasPassword") val hasPassword: Boolean,
    @ColumnInfo(name = "conflict") val conflict: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

@Dao
interface DestinationProfileDao {
    @Query("SELECT * FROM destination_profile ORDER BY position, id")
    suspend fun all(): List<DestinationProfileEntity>

    @Query("SELECT * FROM destination_profile ORDER BY position, id")
    fun observeAll(): Flow<List<DestinationProfileEntity>>

    @Query("SELECT * FROM destination_profile WHERE id = :id")
    suspend fun byId(id: Long): DestinationProfileEntity?

    @Query("SELECT COALESCE(MAX(position), -1) FROM destination_profile")
    suspend fun maxPosition(): Int

    /** Inserts a new profile (id 0) or replaces the one with its id. Returns the row's id. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: DestinationProfileEntity): Long

    /** Removes the profile with [id]. Returns the number of rows removed. */
    @Query("DELETE FROM destination_profile WHERE id = :id")
    suspend fun delete(id: Long): Int
}
