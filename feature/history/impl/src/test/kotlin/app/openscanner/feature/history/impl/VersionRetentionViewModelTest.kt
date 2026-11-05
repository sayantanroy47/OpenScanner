// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.datastore.core.DataStore
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.versions.VersionSettings
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The "Keep versions" row (FR-LIB-012): the choice it shows, what a tap stores, and that a count the row does not offer is never
 * stored. The store is the real `TypedSettingsStore`, over an in-memory DataStore.
 */
class VersionRetentionViewModelTest {
    private val store = TypedSettingsStore(MemoryDataStore(VersionSettings.Default), VersionSettings.Default)

    /** A file the disk refuses to write, so every change fails the way a full disk does. */
    private class RefusingStore<T>(value: T) : DataStore<T> {
        override val data: Flow<T> = flowOf(value)

        override suspend fun updateData(transform: suspend (t: T) -> T): T = throw IOException("No space left on device")
    }

    @Before
    fun main() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    private fun stored(): VersionSettings = runBlocking { store.get() }

    @Test
    fun `the row starts with the default of ten versions and the age toggle off`() {
        val viewModel = VersionRetentionViewModel(store)

        assertThat(viewModel.state.value.settings).isEqualTo(VersionSettings.Default)
    }

    @Test
    fun `the row shows the choice the person has already stored`() {
        runBlocking { store.set(VersionSettings(keep = 50, removeOlderThanAgeLimit = true)) }

        val viewModel = VersionRetentionViewModel(store)

        assertThat(viewModel.state.value.settings.keep).isEqualTo(50)
        assertThat(viewModel.state.value.settings.removeOlderThanAgeLimit).isTrue()
    }

    @Test
    fun `a change made elsewhere reaches the row`() {
        val viewModel = VersionRetentionViewModel(store)

        runBlocking { store.set(VersionSettings(keep = 5)) }

        assertThat(viewModel.state.value.settings.keep).isEqualTo(5)
    }

    @Test
    fun `choosing a count stores it`() {
        val viewModel = VersionRetentionViewModel(store)

        viewModel.onAction(VersionRetentionAction.SetKeep(25))

        assertThat(stored().keep).isEqualTo(25)
        assertThat(viewModel.state.value.settings.keep).isEqualTo(25)
    }

    @Test
    fun `choosing all stores the ceiling that keeps every version`() {
        val viewModel = VersionRetentionViewModel(store)

        viewModel.onAction(VersionRetentionAction.SetKeep(VersionSettings.KEEP_ALL))

        assertThat(stored().keep).isEqualTo(VersionSettings.KEEP_ALL)
    }

    @Test
    fun `a count the row does not offer is ignored and the stored choice stays`() {
        val viewModel = VersionRetentionViewModel(store)

        viewModel.onAction(VersionRetentionAction.SetKeep(7))

        assertThat(stored()).isEqualTo(VersionSettings.Default)
    }

    @Test
    fun `turning the age toggle on keeps the count already chosen`() {
        val viewModel = VersionRetentionViewModel(store)
        viewModel.onAction(VersionRetentionAction.SetKeep(5))

        viewModel.onAction(VersionRetentionAction.SetRemoveOlder(true))

        assertThat(stored()).isEqualTo(VersionSettings(keep = 5, removeOlderThanAgeLimit = true))
    }

    @Test
    fun `a choice the disk refuses is not shown as saved, and the note can be dismissed`() {
        val refused = TypedSettingsStore(RefusingStore(VersionSettings.Default), VersionSettings.Default)
        val viewModel = VersionRetentionViewModel(refused)

        viewModel.onAction(VersionRetentionAction.SetKeep(25))

        assertThat(viewModel.state.value.saveFailed).isTrue()
        assertThat(viewModel.state.value.settings.keep).isEqualTo(VersionSettings.Default.keep)

        viewModel.onAction(VersionRetentionAction.DismissSaveFailure)

        assertThat(viewModel.state.value.saveFailed).isFalse()
    }

    @Test
    fun `a change that is saved leaves no note behind`() {
        val viewModel = VersionRetentionViewModel(store)
        viewModel.onAction(VersionRetentionAction.SetKeep(5))

        assertThat(viewModel.state.value.saveFailed).isFalse()
        assertThat(stored().keep).isEqualTo(5)
    }

    @Test
    fun `turning the age toggle off again clears it`() {
        val viewModel = VersionRetentionViewModel(store)
        viewModel.onAction(VersionRetentionAction.SetRemoveOlder(true))

        viewModel.onAction(VersionRetentionAction.SetRemoveOlder(false))

        assertThat(stored().removeOlderThanAgeLimit).isFalse()
    }
}
