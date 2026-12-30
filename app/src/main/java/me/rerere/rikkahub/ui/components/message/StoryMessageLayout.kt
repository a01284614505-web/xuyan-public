package me.rerere.rikkahub.ui.components.message

/** A story-reading layout is independent of the owner's global bubble setting. */
internal fun storyAssistantBubble(storyReading: Boolean, configuredBubble: Boolean): Boolean =
    !storyReading && configuredBubble

/** Only a finished, non-selection RP message can open story-specific actions. */
internal fun storyMenuEnabled(storyContext: Boolean, actionsEnabled: Boolean, loading: Boolean): Boolean =
    storyContext && actionsEnabled && !loading
