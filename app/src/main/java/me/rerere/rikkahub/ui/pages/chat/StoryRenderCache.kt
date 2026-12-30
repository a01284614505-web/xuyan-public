package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpExtensions
import me.rerere.rikkahub.data.rp.RpMvuOptions
import me.rerere.rikkahub.data.rp.RpProfile
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.ai.core.MessageRole

/** One reverse scan produces exactly the count of following selected dialogue floors. */
internal fun storyDepths(nodes: List<MessageNode>): IntArray {
    val depths = IntArray(nodes.size)
    var following = 0
    for (index in nodes.indices.reversed()) {
        depths[index] = following
        val message = nodes[index].currentMessage
        if (!message.isContextCheckpoint && (!message.isSynthetic || message.isRpOpening) &&
            (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT)) following++
    }
    return depths
}

/**
 * renderStory/viewCompatible/choices only read these settings. The actual per-floor
 * MVU state/constraints are rendered separately by StoryStatus, so should not churn
 * this projection/cache. Keep all rules: disabled choice-template presence matters.
 */
internal fun RpConfig.storyRenderProjection(): RpConfig = RpConfig(
    enabled = enabled,
    profile = RpProfile(user = profile.user, character = profile.character),
    extensions = RpExtensions(
        statusEnabled = extensions.statusEnabled,
        rules = extensions.rules,
        rulesEnabled = extensions.rulesEnabled,
        visualRulesEnabled = extensions.visualRulesEnabled,
        directMarkup = extensions.directMarkup,
        choicesEnabled = extensions.choicesEnabled,
        mvu = RpMvuOptions(enabled = extensions.mvu.enabled),
    ),
)

/** A nonnegative depth is only observable to display rules with restricted ranges. */
internal fun RpConfig.storyUsesDepth(): Boolean = enabled && extensions.rulesEnabled &&
    extensions.visualRulesEnabled && extensions.rules.any {
        it.enabled && it.display && !it.choiceTemplate && !it.extendedRequest &&
            (it.minDepth > 0 || it.maxDepth < Int.MAX_VALUE)
    }

/** Short-lived cache, owned by a single Compose conversation. No disk or logs. */
internal data class StoryRenderKey(val config: RpConfig, val message: UIMessage, val depth: Int)

internal class StoryRenderCache {
    private val entries = LinkedHashMap<StoryRenderKey, RpRendered>(16, 0.75f, true)
    operator fun get(key: StoryRenderKey): RpRendered? = entries[key]
    fun put(key: StoryRenderKey, rendered: RpRendered) {
        // Count retained source and rendered Text lengths, not just entries.
        fun size(key: StoryRenderKey, value: RpRendered): Long =
            (key.message.parts + value.parts).filterIsInstance<UIMessagePart.Text>().sumOf { it.text.length.toLong() }
        if (size(key, rendered) > 262144L) return
        entries[key] = rendered
        while (entries.size > 16 || entries.entries.sumOf { size(it.key, it.value) } > 524288L) {
            val oldest = entries.entries.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
    }
}
