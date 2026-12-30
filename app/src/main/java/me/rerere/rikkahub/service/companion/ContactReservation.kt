package me.rerere.rikkahub.service.companion

/** Null is a confirmed rejection before mutation. Exceptions (including cancellation)
 * may arrive after a durable write, so the reservation must survive them.
 */
internal suspend fun <T : Any> appendWithReservation(
    first: Boolean,
    reserve: () -> Unit,
    release: () -> Unit,
    append: suspend () -> T?,
): T? {
    if (first) reserve()
    val result = append()
    if (first && result == null) release()
    return result
}
