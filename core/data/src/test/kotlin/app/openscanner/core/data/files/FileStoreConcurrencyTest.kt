// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.files

import app.openscanner.core.common.AppDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Two renders of one page at once (the pipeline's worker and a person opening the page) write the same file. Found on the
 * emulator, where a render failed because another had truncated its scratch file (M1 1.17, `RecipeOpsDeviceTest`).
 */
class FileStoreConcurrencyTest {
    /** Real threads, because two writes only race if they really run together; the test dispatchers run them in turn. */
    private object RealThreads : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO

        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.IO
    }

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun writes_to_one_target_at_once_all_succeed_and_leave_one_whole_file() = runBlocking {
        val store = FileStore(folder.newFolder("files"), folder.newFolder("cache"), RealThreads)
        val target = java.io.File(folder.root, "files/docs/d/pages/p/render.webp")
        val payloads = (1..24).map { n -> ByteArray(256 * 1024) { n.toByte() } }

        val writes = payloads.map { bytes -> async(Dispatchers.IO) { store.writeAtomically(target, bytes) } }
        val results = writes.awaitAll()

        assertThat(results.all { it.errorOrNull() == null }).isTrue()
        val written = target.readBytes()
        // Whole: one of the payloads, not a mixture and not a truncation.
        assertThat(payloads.any { it.contentEquals(written) }).isTrue()
        // And no scratch file is left behind.
        assertThat(target.parentFile!!.listFiles()!!.map { it.name }).containsExactly("render.webp")
        Unit
    }
}
