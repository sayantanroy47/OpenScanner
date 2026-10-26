// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe.steps

import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeParameterKind
import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.StepContext
import app.openscanner.core.domain.recipe.StepOutcome
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfProtection
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale

/**
 * Compresses the working file with the expert settings (FR-PDF-004, FR-PDF-020): `maxDpi`, `jpegQuality` (required), and optionally
 * `colorMode` ("keep", "grayscale" or "blackAndWhite"), `subsetFonts`, `objectStreams` and `dropThumbnails`.
 *
 * The write goes through the same editor as the page tools, so the result is written to a temporary file and renamed over the
 * working file. Only the file-wide settings are used by a recipe: a per-image target names a page of one file, which a recipe
 * does not have.
 */
class CompressStepExecutor(
    private val editor: PdfEditor,
) : RecipeStepExecutor {
    override val type: String = TYPE

    override val parameters: List<RecipeParameter> = listOf(
        RecipeParameter("maxDpi", RecipeParameterKind.NUMBER, required = true, min = 36, max = 1200),
        RecipeParameter("jpegQuality", RecipeParameterKind.NUMBER, required = true, min = 1, max = 100),
        RecipeParameter(
            "colorMode",
            RecipeParameterKind.CHOICE,
            default = JsonPrimitive("keep"),
            options = listOf("keep", "grayscale", "blackAndWhite"),
        ),
        RecipeParameter("subsetFonts", RecipeParameterKind.FLAG, default = JsonPrimitive(false)),
        RecipeParameter("objectStreams", RecipeParameterKind.FLAG, default = JsonPrimitive(false)),
        RecipeParameter("dropThumbnails", RecipeParameterKind.FLAG, default = JsonPrimitive(false)),
    )

    override fun validate(params: JsonObject): String? =
        runCatching { compressionOf(params) }.fold(onSuccess = { null }, onFailure = { it.message ?: REASON_BAD_SETTINGS })

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        val compression = runCatching { compressionOf(params) }.getOrNull()
            ?: return StepOutcome.Failed(REASON_BAD_SETTINGS)
        val info = when (val opened = editor.inspect(context.workFile.absolutePath, null)) {
            is PdfOpenResult.Opened -> opened.info
            else -> return StepOutcome.Failed(REASON_UNREADABLE)
        }
        val assembly = PdfAssembly(
            destination = context.workFile.absolutePath,
            title = context.title,
            sources = listOf(
                PdfSource(
                    path = context.workFile.absolutePath,
                    password = null,
                    pages = info.pages.mapIndexed { index, page -> PdfSourcePage(index, page.rotation) },
                ),
            ),
            bookmarks = info.bookmarks.filter { it.pageIndex in 0 until info.pageCount },
            compression = compression,
        )
        return when (editor.assemble(assembly)) {
            is PdfWriteResult.Written -> StepOutcome.Succeeded()
            is PdfWriteResult.Failed -> StepOutcome.Failed(REASON_COMPRESS_FAILED)
        }
    }

    companion object {
        const val TYPE: String = "compress"
        const val REASON_BAD_SETTINGS = "recipe_compress_settings"
        const val REASON_UNREADABLE = "recipe_pdf_unreadable"
        const val REASON_COMPRESS_FAILED = "recipe_compress_failed"

        /** The compression a step's params describe. Throws [IllegalArgumentException] naming the first problem. */
        fun compressionOf(params: JsonObject): PdfCompression {
            val maxDpi = params.int("maxDpi") ?: throw IllegalArgumentException("maxDpi is required")
            val quality = params.int("jpegQuality") ?: throw IllegalArgumentException("jpegQuality is required")
            val mode = when (params.string("colorMode") ?: "keep") {
                "keep" -> PdfColorMode.KEEP
                "grayscale" -> PdfColorMode.GRAYSCALE
                "blackAndWhite" -> PdfColorMode.BLACK_AND_WHITE
                else -> throw IllegalArgumentException("colorMode must be keep, grayscale or blackAndWhite")
            }
            return PdfCompression(
                maxDpi = maxDpi,
                jpegQuality = quality,
                colorMode = mode,
                subsetFonts = params.bool("subsetFonts"),
                objectStreams = params.bool("objectStreams"),
                dropThumbnails = params.bool("dropThumbnails"),
            )
        }

        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
    }
}

/**
 * Protects the working file with AES-256 (FR-PDF-007), using the password the person typed when the batch started. That password is the
 * user password, and the owner password too when nothing is restricted (a restricted file gets an owner password nobody is shown, see
 * [PdfPasswords.ownerFor]). It is held in memory for the run only: it is never written to the recipe, the store or a log. A run
 * with no password, such as one resumed by a new process, fails this step with [REASON_PASSWORD_MISSING].
 *
 * The permissions are the optional `print`, `copy`, `modify` and `annotate` booleans (print and copy allowed, modify and annotate not, by
 * default).
 */
class ProtectStepExecutor(
    private val editor: PdfEditor,
) : RecipeStepExecutor {
    override val type: String = TYPE

    override val parameters: List<RecipeParameter> = listOf(
        RecipeParameter("print", RecipeParameterKind.FLAG, default = JsonPrimitive(true)),
        RecipeParameter("copy", RecipeParameterKind.FLAG, default = JsonPrimitive(true)),
        RecipeParameter("modify", RecipeParameterKind.FLAG, default = JsonPrimitive(false)),
        RecipeParameter("annotate", RecipeParameterKind.FLAG, default = JsonPrimitive(false)),
    )

    override fun validate(params: JsonObject): String? =
        listOf("print", "copy", "modify", "annotate").firstOrNull { key ->
            params[key] != null && (params[key] as? JsonPrimitive)?.booleanOrNull == null
        }?.let { "$it must be true or false" }

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        val secret = context.secret?.takeIf { it.isNotEmpty() } ?: return StepOutcome.Failed(REASON_PASSWORD_MISSING)
        val info = when (val opened = editor.inspect(context.workFile.absolutePath, null)) {
            is PdfOpenResult.Opened -> opened.info
            else -> return StepOutcome.Failed(CompressStepExecutor.REASON_UNREADABLE)
        }
        val permissions = PdfPermissions(
            print = params.flag("print", default = true),
            copy = params.flag("copy", default = true),
            modify = params.flag("modify", default = false),
            annotate = params.flag("annotate", default = false),
        )
        val assembly = PdfAssembly(
            destination = context.workFile.absolutePath,
            title = context.title,
            sources = listOf(
                PdfSource(
                    path = context.workFile.absolutePath,
                    password = null,
                    pages = info.pages.mapIndexed { index, page -> PdfSourcePage(index, page.rotation) },
                ),
            ),
            bookmarks = info.bookmarks.filter { it.pageIndex in 0 until info.pageCount },
            // The owner password is the typed one only when nothing is restricted. Whoever opens a file with its owner password is
            // granted every permission, so with both the same the restrictions would bind no one; a restricted file gets a
            // random owner password that nobody is shown.
            protection = PdfProtection(
                userPassword = secret,
                ownerPassword = PdfPasswords.ownerFor(secret, "", restricted = permissions != PdfPermissions.ALL),
                permissions = permissions,
            ),
        )
        return when (editor.assemble(assembly)) {
            is PdfWriteResult.Written -> StepOutcome.Succeeded()
            is PdfWriteResult.Failed -> StepOutcome.Failed(REASON_PROTECT_FAILED)
        }
    }

    companion object {
        const val TYPE: String = "protect"
        const val REASON_PASSWORD_MISSING = "recipe_password_missing"
        const val REASON_PROTECT_FAILED = "recipe_protect_failed"

        private fun JsonObject.flag(key: String, default: Boolean): Boolean =
            (this[key] as? JsonPrimitive)?.booleanOrNull ?: default
    }
}

/**
 * Renames the document by a naming template (FR-AI-003, the same tokens as the save-time name): `{title}`, `{date}`, `{issuer}`,
 * `{firstline}`, `{type}` and `{counter}`. The new title replaces the document's title in the run; the file is not changed.
 */
class RenameStepExecutor : RecipeStepExecutor {
    override val type: String = TYPE

    override val parameters: List<RecipeParameter> = listOf(
        RecipeParameter("template", RecipeParameterKind.TEXT, required = true),
    )

    override fun validate(params: JsonObject): String? {
        val template = (params["template"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return "template is required"
        if (template.isBlank()) return "template is empty"
        val problem = NamingTemplate.problems(template).firstOrNull() ?: return null
        return "the template has a problem: $problem"
    }

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        val template = (params["template"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return StepOutcome.Failed(REASON_BAD_TEMPLATE)
        // The running title is the document's title here; the date, issuer, type and first line come from the library when the
        // engine has them, so `{date}` and the others expand as they do when a document is named.
        val facts = (context.naming ?: NamingFacts()).copy(title = context.title)
        val name = NamingTemplate.render(template, facts, Locale.getDefault(), context.takenTitles)
            ?: return StepOutcome.Failed(REASON_NO_NAME)
        return StepOutcome.Succeeded(title = name)
    }

    companion object {
        const val TYPE: String = "rename"
        const val REASON_BAD_TEMPLATE = "recipe_rename_template"
        const val REASON_NO_NAME = "recipe_rename_empty"
    }
}
