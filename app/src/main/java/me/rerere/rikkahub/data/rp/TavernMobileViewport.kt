package me.rerere.rikkahub.data.rp

import kotlin.math.abs
import kotlin.math.roundToInt

/** Pure policy shared by both drawable cards and browser UI. Page-reported CSS px
 * are a hint, never allowed to set a native surface beyond the viewport budget. */
internal object TavernMobileViewport {
    fun height(windowDp: Float, reportedCssPx: Int?, expanded: Boolean): Int {
        val available = windowDp.takeIf { it.isFinite() && it > 0f } ?: 640f
        val cap = (available * if (expanded) 0.86f else 0.62f).roundToInt().coerceAtLeast(48)
        val hint = reportedCssPx?.takeIf { it > 0 } ?: if (expanded) cap else minOf(280, cap)
        return hint.coerceIn(minOf(48, cap), cap)
    }

    fun isLocalFrameNavigation(url: String, frameUrl: String): Boolean =
        url == frameUrl || url.startsWith(frameUrl + "#")

    /** A vertical drag should hand off to the parent list at a real scroll edge.
     * Horizontal gestures and native form controls remain in the card. */
    fun keepTouchInPage(
        dx: Float, dy: Float, stepY: Float, slop: Float,
        layout: TavernBrowserMessage.Layout?, nativeCanScroll: (Int) -> Boolean,
    ): Boolean {
        if (!dx.isFinite() || !dy.isFinite() || !stepY.isFinite()) return true
        if (abs(dy) <= slop || abs(dy) <= abs(dx) || stepY == 0f) return true
        if (layout?.activeControl == true) return true
        val direction = if (stepY < 0f) 1 else -1
        if (nativeCanScroll(direction)) return true
        // Before the first layout report, preserve gestures until the document is known.
        return layout == null || (if (direction > 0) layout.canScrollDown else layout.canScrollUp)
    }

    fun tapEligible(moved: Boolean, elapsedMs: Long, dx: Float, dy: Float, slop: Float): Boolean =
        !moved && elapsedMs in 0..500 && abs(dx) <= slop && abs(dy) <= slop
}
