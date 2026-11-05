// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.ExportPresetDao
import app.openscanner.core.database.ExportPresetEntity
import app.openscanner.core.model.PaperPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.time.Clock

/**
 * The export presets: the built-in ones, and the person's own (M1 1.11-09, FR-PDF-006).
 *
 * A preset is a name and an [ExportSpec], so the built-ins ([ExportPresets]) and a saved one are the same kind of thing and
 * both go through [ExportPresets.Preset.specFor]. Only the person's own are stored; the built-ins are code, so a release can
 * improve them without a migration, and nobody can delete them.
 *
 * A person's preset is stored by name: saving under a name that is already one of theirs replaces it, which is what saving
 * "Tax portal" twice means.
 */
class PresetRepository(
    private val dao: ExportPresetDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /** The built-ins first, then the person's, in the order the sheet shows them. */
    fun observe(): Flow<List<ExportPresets.Preset>> = dao.observeAll().map { rows ->
        ExportPresets.builtIn() + rows.filterNot { it.isBuiltIn }.mapNotNull(::decode)
    }

    /**
     * Saves [spec] under [name] and returns the preset.
     *
     * The page range and the filename are not part of a preset: they belong to one document, and a preset applied to the
     * next document should not carry the last one's pages.
     */
    suspend fun save(
        name: String,
        spec: ExportSpec,
        existing: List<ExportPresets.Preset> = emptyList(),
    ): ExportPresets.Preset =
        withContext(dispatchers.io) {
            val trimmed = name.trim().take(MAX_NAME)
            require(trimmed.isNotEmpty()) { "a preset needs a name" }
            // Replacing by name keeps the unique index happy and is what the person meant. The rows are read here too, so a caller
            // that does not pass the list it shows still replaces by name rather than failing on the index (A4c).
            val id = existing.firstOrNull { !it.isBuiltIn && it.displayName == trimmed }?.id
                ?: dao.observeAll().first().firstOrNull { !it.isBuiltIn && it.name == trimmed }?.id
                ?: newId()
            val stored = spec.copy(pageRange = PageRange.All, filename = null)
            dao.upsert(
                ExportPresetEntity(
                    id = id,
                    name = trimmed,
                    format = stored.format.id,
                    maxBytes = stored.maxBytes,
                    specJson = json.encodeToString(PresetSpec.of(stored)),
                    isBuiltIn = false,
                    createdAt = now(),
                ),
            )
            preset(id, trimmed, stored)
        }

    /** Removes one of the person's presets; a built-in one cannot be removed. */
    suspend fun delete(id: String) = withContext(dispatchers.io) { dao.deleteUserPreset(id) }

    private fun preset(id: String, name: String, spec: ExportSpec) =
        ExportPresets.Preset(id, name, spec.format, spec.maxBytes, spec, isBuiltIn = false, displayName = name)

    private fun decode(row: ExportPresetEntity): ExportPresets.Preset? = runCatching {
        val spec = json.decodeFromString<PresetSpec>(row.specJson).toSpec()
        preset(row.id, row.name, spec)
    }.getOrNull()

    /** The stored form: ids and numbers, so a later release can read what this one wrote. */
    @Serializable
    internal data class PresetSpec(
        val format: String,
        val quality: Int,
        val pageSize: String,
        val maxBytes: Long? = null,
        val includeTextLayer: Boolean = true,
        val maxLongEdgePx: Int = ExportSpec.DEFAULT_MAX_LONG_EDGE,
        val oneBit: Boolean = false,
    ) {
        fun toSpec() = ExportSpec(
            format = ExportFormat.fromId(format),
            quality = quality.coerceIn(1, 100),
            pageSize = PaperPreset.fromId(pageSize),
            maxBytes = maxBytes,
            includeTextLayer = includeTextLayer,
            maxLongEdgePx = maxLongEdgePx,
            oneBit = oneBit,
        )

        companion object {
            fun of(spec: ExportSpec) = PresetSpec(
                format = spec.format.id,
                quality = spec.quality,
                pageSize = spec.pageSize.id,
                maxBytes = spec.maxBytes,
                includeTextLayer = spec.includeTextLayer,
                maxLongEdgePx = spec.maxLongEdgePx,
                oneBit = spec.oneBit,
            )
        }
    }

    private companion object {
        const val MAX_NAME = 40
        val json = Json { ignoreUnknownKeys = true }
    }
}
