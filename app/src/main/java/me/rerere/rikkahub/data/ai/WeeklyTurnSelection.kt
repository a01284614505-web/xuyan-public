package me.rerere.rikkahub.data.ai

internal data class WeeklyTurnSelection(val unseen: List<String>, val legacyUncertain: Boolean)

/**
 * An old boolean marker holds only the first turn, not the original payload range.
 * Quarantine that bounded pending window without replay; this does not erase source messages.
 */
internal fun selectWeeklyTurns(
    pending: List<String>,
    eligible: List<String>,
    legacyClaimed: (String) -> Boolean,
    turnClaimed: (String) -> Boolean,
): WeeklyTurnSelection {
    if (pending.any(legacyClaimed)) return WeeklyTurnSelection(emptyList(), legacyUncertain = true)
    return WeeklyTurnSelection(eligible.distinct().filterNot(turnClaimed), legacyUncertain = false)
}
