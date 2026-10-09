// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * The app's dispatchers, injected rather than referenced statically so tests can replace them
 * (ARD §6, §9).
 */
interface AppDispatchers {
    /** Main-thread work: UI state, composition-adjacent work. */
    val main: CoroutineDispatcher

    /** Anything that blocks on the filesystem or SQLite. */
    val io: CoroutineDispatcher

    /** CPU-bound work: imaging, OCR, export. Bounded to the device's real cores. */
    val default: CoroutineDispatcher

    /**
     * Serialised single-threaded work per engine actor (ARD §10, "document actor"). Each call site
     * that needs its own actor creates one with [limited].
     */
    fun limited(name: String, parallelism: Int): CoroutineDispatcher
}

/** The production dispatchers. */
class DefaultAppDispatchers(
    private val cpuCount: Int = Runtime.getRuntime().availableProcessors(),
    /** The most CPU-bound jobs to run at once, from the device tier (M1 1.24-01); never more than the cores leave. */
    maxParallelism: Int = DEFAULT_PARALLELISM,
) : AppDispatchers {
    override val main: CoroutineDispatcher = Dispatchers.Main.immediate
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher =
        Dispatchers.Default.limitedParallelism(maxOf(1, cpuCount - 1).coerceAtMost(maxParallelism.coerceAtLeast(1)))

    override fun limited(name: String, parallelism: Int): CoroutineDispatcher =
        Dispatchers.IO.limitedParallelism(parallelism.coerceAtLeast(1), name)

    companion object {
        const val DEFAULT_PARALLELISM = 4
    }
}

/** A scope that lives as long as the process; used for work that must not be cancelled by a screen. */
fun applicationScope(dispatchers: AppDispatchers): CoroutineScope =
    CoroutineScope(SupervisorJob() + dispatchers.default)

/** Runs a blocking body on the IO dispatcher. */
suspend fun <T> AppDispatchers.withIo(block: () -> T): T = withContext(io) { block() }

/** Moves a cold flow's upstream work to the IO dispatcher. */
fun <T> Flow<T>.onIo(dispatchers: AppDispatchers): Flow<T> = flowOn(dispatchers.io)
