// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * Device tiers (ARD §12.2).
 *
 * The tier picks model sizes, detection rate, OCR worker count and the glass tier. It is decided
 * once from RAM and SoC class, and the user can override it in Settings → Diagnostics.
 */
enum class DeviceTier {
    /** 2–3 GB: smaller models, lower detection rate, frosted glass. */
    T0_LITE,

    /** 4–6 GB: the default. */
    T1_STANDARD,

    /** ≥ 8 GB. */
    T2_FLAGSHIP,
    ;

    val isLowMemory: Boolean get() = this == T0_LITE
}

/**
 * Decides the [DeviceTier] from the platform's memory class (ARD §12.2). RAM *class* is used rather
 * than total RAM because it already accounts for the large-heap flag and 32-bit limits.
 */
object DeviceTierDetector {
    fun detect(context: Context): DeviceTier {
        val memoryClass = memoryClassMb(context)
        return when {
            memoryClass >= 512 -> DeviceTier.T2_FLAGSHIP
            memoryClass >= 192 -> DeviceTier.T1_STANDARD
            else -> DeviceTier.T0_LITE
        }
    }

    /** Total physical RAM in MB, as reported by the kernel. Best effort: 0 when unavailable. */
    fun totalRamMb(context: Context): Int = runCatching {
        val info = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        (info.totalMem / (1024L * 1024L)).toInt()
    }.getOrDefault(0)

    /** True when the device is a 64-bit ABI, which is what the native engines are built for. */
    fun is64Bit(): Boolean =
        Build.SUPPORTED_64_BIT_ABIS?.isNotEmpty() == true

    private fun memoryClassMb(context: Context): Int = runCatching {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
    }.getOrDefault(192)
}
