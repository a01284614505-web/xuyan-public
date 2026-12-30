package me.rerere.ai.provider.providers

import java.io.IOException
import java.util.concurrent.CancellationException

/** EventSource.onFailure may have no throwable (for example an empty HTTP error).
 * Closing a producer with null would turn that failed turn into a successful response.
 */
internal fun streamFailure(cause: Throwable?, status: Int?, detail: () -> Throwable?): Throwable {
    if (cause is CancellationException) return cause
    val parsed = try {
        detail()
    } catch (e: CancellationException) {
        return e
    } catch (_: Exception) {
        null
    }
    return parsed ?: cause ?: IOException("Stream failed" + (status?.let { " (HTTP $it)" } ?: ""))
}
