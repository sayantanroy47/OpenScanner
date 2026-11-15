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

    @Test
    fun a_model_loading_does_not_hold_up_the_load_of_another_model() {
        // The SHA-256 of an empty file, so both specs verify the empty bytes they are given; opening them fails, which is not
        // what this test is about: it is about whether the second model's file is read while the first is still being read.
        val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val runtime = OrtRuntime(DeviceTier.T1_STANDARD)
        val firstReading = CountDownLatch(1)
        val secondReached = CountDownLatch(1)
        val finishFirst = CountDownLatch(1)

        val first = thread {
            runCatching {
                runtime.session(ModelSpec(id = "first-model", sha256 = emptySha), readBytes = {
                    firstReading.countDown()
                    finishFirst.await()
                    ByteArray(0)
                })
            }
        }
        assertThat(firstReading.await(5, TimeUnit.SECONDS)).isTrue()

        val second = thread {
            runCatching {
                runtime.session(ModelSpec(id = "second-model", sha256 = emptySha), readBytes = {
                    secondReached.countDown()
                    ByteArray(0)
                })
            }
        }
        // With one lock for every model the second load waits behind the first, and its file is never read.
        val reachedWhileFirstLoads = secondReached.await(5, TimeUnit.SECONDS)
        finishFirst.countDown()
        first.join(5_000)
        second.join(5_000)

        assertThat(reachedWhileFirstLoads).isTrue()
        assertThat(first.isAlive).isFalse()
        assertThat(second.isAlive).isFalse()
        runtime.close()
    }
}
