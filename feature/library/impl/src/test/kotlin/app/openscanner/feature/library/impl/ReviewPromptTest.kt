// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The one review question: when it is due, where it points, and what it looks like (M1 1.25-04). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReviewPromptTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    @Test
    fun reviewCard() {
        screenshot.setContent { ReviewCard(onRate = {}, onLater = {}) }
        screenshot.capture("review_card")
    }

    @Test
    fun the_question_is_due_after_five_files_have_gone_out_and_only_if_it_has_not_been_asked() {
        assertThat(SendToSettings(handedOff = 4).shouldAskForReview).isFalse()
        assertThat(SendToSettings(handedOff = 5).shouldAskForReview).isTrue()
        assertThat(SendToSettings(handedOff = 40).shouldAskForReview).isTrue()
        assertThat(SendToSettings(handedOff = 40, reviewAsked = true).shouldAskForReview).isFalse()
    }

    @Test
    fun the_link_goes_to_the_store_the_app_came_from_and_to_the_source_page_when_it_came_from_none() {
        assertThat(StoreLink.forInstaller("com.android.vending", "app.openscanner"))
            .isEqualTo("https://play.google.com/store/apps/details?id=app.openscanner")
        assertThat(StoreLink.forInstaller("org.fdroid.fdroid", "app.openscanner"))
            .isEqualTo("https://f-droid.org/packages/app.openscanner/")
        assertThat(StoreLink.forInstaller(null, "app.openscanner")).isEqualTo(StoreLink.SOURCE)
        assertThat(StoreLink.forInstaller("com.example.sideloader", "app.openscanner")).isEqualTo(StoreLink.SOURCE)
    }

    @Test
    fun the_card_shows_when_the_count_is_reached_and_is_gone_for_good_once_it_is_answered() = runBlocking {
        val store = SettingsStoreFactory(
            context = ApplicationProvider.getApplicationContext<Application>(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        ).create("review-test-${variant.hashCode()}", SendToSettings.serializer(), SendToSettings.Default)
        val viewModel = ReviewPromptViewModel(store)
        assertThat(viewModel.show.value).isFalse()

        store.update { it.copy(handedOff = SendToSettings.ASK_FOR_A_REVIEW_AFTER) }
        assertThat(viewModel.show.value).isTrue()

        viewModel.answered()
        assertThat(viewModel.show.value).isFalse()
        store.update { it.copy(handedOff = it.handedOff + 10) }
        assertThat(viewModel.show.value).isFalse()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
