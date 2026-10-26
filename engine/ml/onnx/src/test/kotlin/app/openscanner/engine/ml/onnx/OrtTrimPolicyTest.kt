// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ml.onnx

import app.openscanner.core.common.EngineMemory
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which platform trim levels close the model sessions; leaving the screen alone must not. */
class OrtTrimPolicyTest {
    @Test
    fun only_real_pressure_closes_the_sessions() {
        assertThat(OrtRuntime.closesSessionsAt(EngineMemory.TRIM_MODERATE)).isFalse()
        assertThat(OrtRuntime.closesSessionsAt(EngineMemory.TRIM_UI_HIDDEN)).isFalse()
        assertThat(OrtRuntime.closesSessionsAt(EngineMemory.TRIM_RUNNING_LOW)).isTrue()
        assertThat(OrtRuntime.closesSessionsAt(EngineMemory.TRIM_CRITICAL)).isTrue()
        assertThat(OrtRuntime.closesSessionsAt(EngineMemory.TRIM_BACKGROUND)).isTrue()
        assertThat(OrtRuntime.closesSessionsAt(80)).isTrue()
    }
}
