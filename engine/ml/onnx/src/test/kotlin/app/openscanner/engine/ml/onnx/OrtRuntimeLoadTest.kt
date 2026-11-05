// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ml.onnx

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.EngineMemory
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A memory trim on the main thread must not wait for a model that another thread is still loading (A14-002). */
class OrtRuntimeLoadTest {
    @Test
    fun a_trim_does_not_wait_for_a_model_that_is_still_loading() {
        val runtime = OrtRuntime(DeviceTier.T1_STANDARD)
        val loading = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val spec = ModelSpec(id = "loading-model", sha256 = "0".repeat(64))

        val loader = thread {
            runCatching {
                runtime.session(spec, readBytes = {
                    loading.countDown()
                    finish.await()
                    ByteArray(0)
                })
            }
        }
        assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue()

        val trim = thread { runtime.release(EngineMemory.TRIM_CRITICAL) }
        trim.join(2_000)
        assertThat(trim.isAlive).isFalse()

        finish.countDown()
        loader.join(5_000)
        assertThat(runtime.openSessions).isEqualTo(0)
        runtime.close()
    }
}
