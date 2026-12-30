package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.rp.RpWorld

// Bound the number of eagerly composed rows while the containing RP page owns scrolling.
internal const val WorldEditorPageSize = 20
internal fun worldEditorPageCount(rowCount: Int) = ((rowCount.coerceAtLeast(0) + WorldEditorPageSize - 1) / WorldEditorPageSize).coerceAtLeast(1)
internal fun worldEditorPageRows(rowCount: Int, page: Int): IntRange {
    val start = page.coerceIn(0, worldEditorPageCount(rowCount) - 1) * WorldEditorPageSize
    return start until minOf(start + WorldEditorPageSize, rowCount.coerceAtLeast(0))
}

/** Direct switch changes exactly one flag without filtering, sorting or discarding rows. */
internal fun RpWorld.withWorldRowEnabled(index: Int, enabled: Boolean): RpWorld =
    if (index !in rows.indices) this else copy(rows = rows.toMutableList().apply { set(index, get(index).copy(enabled = enabled)) })

/** Stable original row indices distinguish duplicate names and even identical rows. */
internal fun moveWorldRowOrder(order: List<Int>, fromIndex: Int, toIndex: Int): List<Int> =
    if (fromIndex !in order.indices || toIndex !in order.indices || fromIndex == toIndex) order
    else order.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
