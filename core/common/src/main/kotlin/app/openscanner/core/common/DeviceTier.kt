// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * Device tiers (ARD §12.2).
 *
 * The tier picks model sizes, detection rate, OCR worker count and the glass tier ([TierPolicy] says what each tier
 * changes). It is decided once from RAM and heap class, and the person can override it in Settings → Performance.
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
 * The tier the person chose in Settings (M1 1.24-01): automatic, or one tier whatever the phone is.
 *
 * It is kept in a small preferences file that is read before anything else starts, because the tier decides how the
 * dispatchers and the model runtime are built and those exist before any settings store does.
 */
enum class TierChoice(val id: String, val tier: DeviceTier?) {
    AUTO("auto", null),
    LITE("lite", DeviceTier.T0_LITE),
    STANDARD("standard", DeviceTier.T1_STANDARD),
    FULL("full", DeviceTier.T2_FLAGSHIP),
    ;

    companion object {
        fun fromId(id: String?): TierChoice = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** Reads and writes the person's [TierChoice]; a change takes effect the next time the app starts. */
object TierOverride {
    private const val FILE = "device_tier"
    private const val KEY = "choice"

    fun read(context: Context): TierChoice =
        TierChoice.fromId(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    fun write(context: Context, choice: TierChoice) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, choice.id).apply()
    }
}

/**
 * Decides the [DeviceTier] (ARD §12.2).
 *
 * Two readings, and the lower wins: the heap class, which already accounts for the large-heap flag and 32-bit limits, and the
 * RAM the kernel reports, because a 3 GB phone commonly has the same heap class as a 4 GB one and is exactly the phone the Lite
 * tier is for. A phone reports somewhat less RAM than it is sold with (a "3 GB" phone shows 2.7 to 3.1 GB), so the Lite line is
 * drawn at [LITE_RAM_MB] and the Flagship line at [FLAGSHIP_RAM_MB].
 */
object DeviceTierDetector {
    /** The tier this device is, or the one the person asked for in Settings. */
    fun detect(context: Context): DeviceTier = TierOverride.read(context).tier ?: automatic(context)

    /** The tier this device is, whatever the person chose. */
    fun automatic(context: Context): DeviceTier = decide(memoryClassMb(context), totalRamMb(context))

    /** The decision itself, from the two readings; a RAM figure of 0 means it could not be read and does not limit. */
    fun decide(memoryClassMb: Int, totalRamMb: Int): DeviceTier {
        val byClass = when {
            memoryClassMb >= CLASS_FLAGSHIP_MB -> DeviceTier.T2_FLAGSHIP
            memoryClassMb >= CLASS_STANDARD_MB -> DeviceTier.T1_STANDARD
            else -> DeviceTier.T0_LITE
        }
        val byRam = when {
            totalRamMb <= 0 -> DeviceTier.T2_FLAGSHIP
            totalRamMb <= LITE_RAM_MB -> DeviceTier.T0_LITE
            totalRamMb < FLAGSHIP_RAM_MB -> DeviceTier.T1_STANDARD
            else -> DeviceTier.T2_FLAGSHIP
        }
        return if (byClass.ordinal <= byRam.ordinal) byClass else byRam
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
    }.getOrDefault(CLASS_STANDARD_MB)

    /** At or under this much reported RAM a phone is a Lite phone: the "2-3 GB" class. */
    const val LITE_RAM_MB = 3300

    /** At or over this much reported RAM a phone is a Flagship: the "8 GB and more" class. */
    const val FLAGSHIP_RAM_MB = 7000

    private const val CLASS_STANDARD_MB = 192
    private const val CLASS_FLAGSHIP_MB = 512
}
