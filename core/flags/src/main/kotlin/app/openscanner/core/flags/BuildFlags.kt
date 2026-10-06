package app.openscanner.core.flags

import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * The build type (IMPLEMENTATION_PLAN §3.5).
 *
 * DEV flags must really be absent from a release build, so this reads the `debuggable` flag from the
 * application's own manifest rather than a generated constant. That is the same signal the platform
 * uses, it works in tests and Robolectric, and it keeps `core:flags` free of codegen.
 */
object BuildFlags {
    private var cached: Boolean? = null

    val isDebug: Boolean
        get() = cached ?: false

    /** Called once from `Application.onCreate` with the real application context. */
    fun init(context: Context) {
        cached = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** Test and preview helper. */
    fun overrideForTesting(debug: Boolean) {
        cached = debug
    }
}
