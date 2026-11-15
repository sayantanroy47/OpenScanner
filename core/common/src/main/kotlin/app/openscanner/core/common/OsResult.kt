// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import kotlinx.coroutines.CancellationException

/** The error channel of the app's own operations (ARD §5.1 `core:common`). */
sealed interface OsError {
    val messageKey: String

    data object NotFound : OsError {
        override val messageKey: String = "error_not_found"
    }

    data object StorageFull : OsError {
        override val messageKey: String = "error_storage_full"
    }

    data object PermissionDenied : OsError {
        override val messageKey: String = "error_permission_denied"
    }

    data class Failed(override val messageKey: String, val cause: Throwable? = null) : OsError

    data class Engine(val engine: String, override val messageKey: String, val cause: Throwable? = null) :
        OsError
}

/**
 * A result type that carries a domain error instead of throwing. Used wherever a failure is an
 * expected outcome the UI must show (a missing file, a full disk), never for programmer errors.
 */
@JvmInline
value class OsResult<out T> private constructor(private val value: Any?) {
    val isSuccess: Boolean get() = value !is Failure

    @Suppress("UNCHECKED_CAST")
    fun getOrNull(): T? = if (isSuccess) value as T else null

    fun errorOrNull(): OsError? = (value as? Failure)?.error

    fun getOrThrow(): T = when (value) {
        is Failure -> {
            throw OsException(value.error)
        }

        else -> {
            @Suppress("UNCHECKED_CAST")
            (value as T)
        }
    }

    inline fun <R> fold(onSuccess: (T) -> R, onFailure: (OsError) -> R): R =
        if (isSuccess) onSuccess(getOrThrow()) else onFailure(errorOrNull()!!)

    inline fun <R> map(transform: (T) -> R): OsResult<R> =
        if (isSuccess) success(transform(getOrThrow())) else failure(errorOrNull()!!)

    inline fun onSuccess(action: (T) -> Unit): OsResult<T> {
        if (isSuccess) action(getOrThrow())
        return this
    }

    inline fun onFailure(action: (OsError) -> Unit): OsResult<T> {
        if (!isSuccess) action(errorOrNull()!!)
        return this
    }

    private class Failure(val error: OsError) {
        override fun equals(other: Any?): Boolean = other is Failure && other.error == error
        override fun hashCode(): Int = error.hashCode()
        override fun toString(): String = "Failure($error)"
    }

    companion object {
        fun <T> success(value: T): OsResult<T> = OsResult(value)
        fun <T> failure(error: OsError): OsResult<T> = OsResult(Failure(error))

        inline fun <T> catching(block: () -> T): OsResult<T> = try {
            success(block())
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            failure(OsError.Failed("error_unexpected", t))
        }
    }

    override fun toString(): String = if (isSuccess) "Success($value)" else value.toString()
}

class OsException(val error: OsError) : Exception(error.messageKey)

/** `Result`-style helpers for the common `null`-means-missing case. */
fun <T : Any> T?.orNotFound(): OsResult<T> = this?.let { OsResult.success(it) } ?: OsResult.failure(OsError.NotFound)

/**
 * `runCatching` for a block that may suspend: a cancellation propagates instead of becoming a failure, so a cancelled coroutine neither
 * goes on to write as though nothing had happened nor reports its own cancel as an error. Every other throwable becomes a failure, as
 * with [runCatching].
 */
inline fun <T> catchingUnlessCancelled(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (failure: Throwable) {
    Result.failure(failure)
}
