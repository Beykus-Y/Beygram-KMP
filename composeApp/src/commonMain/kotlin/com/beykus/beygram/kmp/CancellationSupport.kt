package com.beykus.beygram.kmp

import kotlinx.coroutines.CancellationException

/**
 * Like [runCatching], but never swallows coroutine cancellation.
 * Use this around suspend calls so cancellation still unwinds structured concurrency
 * while ordinary failures are captured into a [Result].
 */
internal inline fun <T> runCatchingExceptCancellation(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (throwable: Throwable) {
    Result.failure(throwable)
}
