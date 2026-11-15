// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.flags

import androidx.datastore.core.DataStore
import app.openscanner.core.datastore.TypedSettingsStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.IOException

class DataStoreFlagStoreTest {
    private val beta = FeatureFlag(key = "beta_thing", default = false, stage = FeatureFlag.Stage.BETA)

    /** A store whose writes the disk refuses, the way a full disk does. */
    private class RefusingStore(value: FlagSettings) : DataStore<FlagSettings> {
        override val data: Flow<FlagSettings> = flowOf(value)

        override suspend fun updateData(transform: suspend (t: FlagSettings) -> FlagSettings): FlagSettings =
            throw IOException("No space left on device")
    }

    /** A store that keeps the value it is given. */
    private class WritingStore(var value: FlagSettings) : DataStore<FlagSettings> {
        override val data: Flow<FlagSettings> get() = flowOf(value)

        override suspend fun updateData(transform: suspend (t: FlagSettings) -> FlagSettings): FlagSettings =
            transform(value).also { value = it }
    }

    @Test
    fun a_refused_write_does_not_change_the_flag() {
        val store = DataStoreFlagStore(
            store = TypedSettingsStore(RefusingStore(FlagSettings.Default), FlagSettings.Default),
            available = listOf(beta),
        )
        runBlocking { store.prime() }

        runBlocking { store.set(beta.key, true) }

        assertThat(store.isEnabled(beta.key)).isFalse()
    }

    @Test
    fun a_refused_reset_keeps_the_value_that_was_stored() {
        val store = DataStoreFlagStore(
            store = TypedSettingsStore(RefusingStore(FlagSettings(values = mapOf(beta.key to true))), FlagSettings.Default),
            available = listOf(beta),
        )
        runBlocking { store.prime() }

        runBlocking { store.reset(beta.key) }

        assertThat(store.isEnabled(beta.key)).isTrue()
    }

    @Test
    fun a_saved_write_changes_the_flag() {
        val writing = WritingStore(FlagSettings.Default)
        val store = DataStoreFlagStore(store = TypedSettingsStore(writing, FlagSettings.Default), available = listOf(beta))
        runBlocking { store.prime() }

        runBlocking { store.set(beta.key, true) }

        assertThat(store.isEnabled(beta.key)).isTrue()
        assertThat(writing.value.values[beta.key]).isTrue()
    }
}
