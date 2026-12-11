package dev.powerschedule

import java.io.IOException

/**
 * Runs [block]. If it fails with a network error (an [IOException]), tries again after each
 * delay in [delaysMs], as long as the next attempt would still start within [budgetMs] of the
 * first one. Other errors (for example an unexpected API answer) are returned at once.
 */
fun <T> withRetry(
    delaysMs: List<Long>,
    budgetMs: Long,
    sleep: (Long) -> Unit = { Thread.sleep(it) },
    clock: () -> Long = { System.currentTimeMillis() },
    onRetry: (Long, Throwable) -> Unit = { _, _ -> },
    block: () -> T,
): Result<T> {
    val started = clock()
    var attempt = 0
    while (true) {
        val result = runCatching(block)
        val error = result.exceptionOrNull()
        if (error !is IOException || attempt >= delaysMs.size) return result
        val delay = delaysMs[attempt]
        if (clock() - started + delay > budgetMs) return result
        onRetry(delay, error)
        sleep(delay)
        attempt++
    }
}
