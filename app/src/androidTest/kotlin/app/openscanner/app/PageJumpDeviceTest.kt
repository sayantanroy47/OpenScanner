// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import app.openscanner.feature.document.impl.R as DocumentR
import app.openscanner.feature.library.impl.R as LibraryR

/**
 * The search page-jump (M1 1.10-06): a word found in a page's text opens that page in the viewer, from the library's search.
 * The page is imported (a drawn line of text) and read by the real recogniser before the search, as a scanned page would be.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PageJumpDeviceTest {
    @get:Rule
    val clean = CleanLibraryRule()

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val container get() = (context as OpenScannerApplication).container

    @Before
    fun aReturningPersonWithAReadPage() = runBlocking {
        val onboarding = container.settingsStoreFactory.create(
            name = OnboardingSettings.STORE,
            serializer = OnboardingSettings.serializer(),
            default = OnboardingSettings.Default,
        )
        onboarding.update { OnboardingSettings(done = true) }
        val file = File(context.cacheDir, "harbour.jpg")
        file.outputStream().use { page().compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val id = container.importJob.run(ImportRequest(listOf(StagedFile(file, file.name)))).documents.single()
        // Rendered and read: the word is in the index before the search starts.
        repeat(WAITS) {
            val read = container.documentRepository.pages(id).all {
                container.database.ocrResultDao().forPage(it.id.value) !=
                    null
            }
            if (read && container.documentRepository.document(id)?.processingState?.isBusy == false) return@runBlocking
            delay(WAIT_MS)
        }
    }

    private fun page(): Bitmap {
        val bitmap = createBitmap(1240, 600)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 62f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        canvas.drawText("Delivery to 12 Harbour Street", 60f, 200f, paint)
        canvas.drawText("Thank you for your order", 60f, 400f, paint)
        return bitmap
    }

    @Test
    fun aWordFoundBySearchOpensItsPageInTheViewer() {
        val searchHint = context.getString(LibraryR.string.os_feature_library_impl_search_hint)
        val viewerTitle = context.getString(DocumentR.string.os_feature_document_impl_viewer_title, 1, 1)

        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasText(searchHint), TIMEOUT)
            compose.onNodeWithText(searchHint).performClick()
            compose.waitUntilAtLeastOneExists(hasSetTextAction(), TIMEOUT)
            compose.onNode(hasSetTextAction()).performTextInput("Harbour")

            // The result is the imported page, named for its file; tapping it is the jump.
            compose.waitUntilAtLeastOneExists(hasText("harbour"), TIMEOUT)
            compose.onNodeWithText("harbour").performClick()
            compose.waitUntilAtLeastOneExists(hasText(viewerTitle), TIMEOUT)
        }
    }

    private companion object {
        const val TIMEOUT = 30_000L
        const val WAITS = 240
        const val WAIT_MS = 500L
    }
}
