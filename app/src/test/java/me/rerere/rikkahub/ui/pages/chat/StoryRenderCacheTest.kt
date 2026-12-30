package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpExtensions
import me.rerere.rikkahub.data.rp.RpMvuOptions
import me.rerere.rikkahub.data.rp.RpProfile
import me.rerere.rikkahub.data.rp.RpRule
import me.rerere.rikkahub.data.rp.RpWorld
import me.rerere.rikkahub.data.model.MessageNode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class StoryRenderCacheTest {
    @Test fun stableReentryAndConfigurationEdits() {
        val cache = StoryRenderCache()
        val cfg = RpConfig(enabled = true, extensions = RpExtensions(directMarkup = true))
        val key = StoryRenderKey(cfg, UIMessage.assistant("body"), 1)
        val output = RpRendered(listOf(UIMessagePart.Text("display")), emptyList(), null, emptyList())
        cache.put(key, output)
        assertSame(output, cache[key])
        assertNull(cache[key.copy(depth = 2)])
        assertNull(cache[key.copy(config = cfg.copy(extensions = RpExtensions()))])
        assertNull(cache[key.copy(message = key.message.copy(parts = listOf(UIMessagePart.Text("changed"))))])
        repeat(20) { cache.put(key.copy(message = UIMessage.assistant("message " + it)), output) }
        assertNull(cache[key])
    }

    @Test fun reverseDepthCountsOnlySelectedDialogueAndOnlyFollowingFloors() {
        val branch = MessageNode.of(UIMessage.assistant("selected")).let {
            it.copy(messages = listOf(it.currentMessage, UIMessage.assistant("hidden").copy(isSynthetic = true)), selectIndex = 0)
        }
        val nodes = listOf(
            MessageNode.of(UIMessage.assistant("opening").copy(isSynthetic = true, isRpOpening = true)),
            MessageNode.of(UIMessage.system("system")),
            MessageNode.of(UIMessage.user("user")),
            MessageNode.of(UIMessage.assistant("synthetic").copy(isSynthetic = true)),
            MessageNode.of(UIMessage.user("checkpoint").copy(isContextCheckpoint = true)),
            branch,
        )
        assertArrayEquals(intArrayOf(2, 2, 1, 1, 1, 0), storyDepths(nodes))
        assertArrayEquals(intArrayOf(1, 1, 0, 0, 0, 0), storyDepths(nodes.dropLast(1) + branch.copy(selectIndex = 1)))
        val many = List(20000) { MessageNode.of(UIMessage.user("x")) }
        val depths = storyDepths(many)
        assertEquals(19999, depths.first())
        assertEquals(0, depths.last())
    }

    @Test fun visualProjectionKeepsActualDependenciesAndIgnoresUnrelatedRuntimeState() {
        val rule = RpRule(name = "visual", expression = "a", replacement = "b")
        val initial = RpConfig(enabled = true, profile = RpProfile(user = "u", character = "c"),
            extensions = RpExtensions(rules = listOf(rule), rulesEnabled = true,
                statusEnabled = true, mvu = RpMvuOptions(enabled = true)))
        val before = initial.storyRenderProjection()
        val unrelated = initial.copy(
            world = RpWorld("bound", emptyList()),
            requestBudgetOverride = 12000,
            profile = initial.profile.copy(description = "changes in ordinary card prompt"),
            extensions = initial.extensions.copy(
                bindings = mapOf("runtime" to "changed"),
                mvu = initial.extensions.mvu.copy(initialValues = JsonObject(mapOf("state" to JsonPrimitive(5)))),
            ),
        )
        assertEquals(before, unrelated.storyRenderProjection())
        assertNotEquals(before, initial.copy(profile = initial.profile.copy(character = "new")).storyRenderProjection())
        assertNotEquals(before, initial.copy(extensions = initial.extensions.copy(
            rules = listOf(rule.copy(replacement = "changed")))).storyRenderProjection())
        assertNotEquals(before, initial.copy(extensions = initial.extensions.copy(
            mvu = initial.extensions.mvu.copy(enabled = false))).storyRenderProjection())
        assertFalse(before.storyUsesDepth())
        val restricted = initial.copy(extensions = initial.extensions.copy(rules = listOf(rule.copy(maxDepth = 4)))).storyRenderProjection()
        assertTrue(restricted.storyUsesDepth())
        assertFalse(restricted.copy(extensions = restricted.extensions.copy(rulesEnabled = false)).storyUsesDepth())
    }
}
