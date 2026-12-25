package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class TavernCheckpointTest {
    private val script = RpTavernScript(id = "test", name = "RP", content = "const x = 1;", enabled = true)
    private val config = RpConfig(enabled = true, extensions = RpExtensions(tavernScripts = listOf(script)))

    private fun state(value: String) = TavernRuntimeState(variables = mapOf(
        "chat" to JsonObject(mapOf("chapter" to JsonPrimitive(value))),
    ))

    @Test fun selectedVariantAndForkUseOnlyMatchingPrefix() {
        val user = UIMessage.user("开场")
        val a = UIMessage.assistant("路线甲")
        val b = UIMessage.assistant("路线乙")
        val after = UIMessage.user("继续")
        val one = config.withTavernCheckpoint(config.tavernHistory(listOf(user)), 1, state("start"))
        val two = one.withTavernCheckpoint(one.tavernHistory(listOf(user, a)), 2, state("A"))
        val three = two.withTavernCheckpoint(two.tavernHistory(listOf(user, a, after)), 3, state("A-later"))
        val four = three.withTavernCheckpoint(three.tavernHistory(listOf(user, b)), 2, state("B"))
        assertEquals(state("A-later"), four.tavernState(listOf(user, a, after)))
        assertEquals(state("B"), four.tavernState(listOf(user, b, after)))
        assertEquals(state("start"), four.tavernState(listOf(user)))
        val fork = four.tavernFork(listOf(user, b))
        assertEquals(state("B"), fork.extensions.tavernRuntimeState)
        assertEquals(state("start"), fork.tavernState(listOf(user, a)))
        assertFalse(fork.extensions.tavernCheckpoints.any { it.state == state("A") || it.state == state("A-later") })
    }

    @Test fun disabledOrChangedScriptDoesNotExposeOldState() {
        val history = listOf(UIMessage.user("正文"))
        val saved = config.withTavernCheckpoint(config.tavernHistory(history), 1, state("old"))
        val disabled = saved.copy(enabled = false)
        assertEquals(TavernRuntimeState(), disabled.tavernState(history))
        val changed = saved.copy(extensions = saved.extensions.copy(tavernScripts = listOf(script.copy(content = "const x = 2;"))))
        assertEquals(TavernRuntimeState(), changed.tavernState(history))
    }

    @Test fun registryChangesRetainSharedStoryStateButNotRemovedPrivateScope() {
        val history = listOf(UIMessage.user("正文"))
        val stored = state("chapter").copy(variables = state("chapter").variables +
            ("script:test" to JsonObject(mapOf("value" to JsonPrimitive("private")))))
        val prior = config.withTavernCheckpoint(config.tavernHistory(history), 1, stored)
        val other = RpTavernScript(id = "other", name = "Other", content = "const y = 1;", enabled = true)
        val added = prior.copy(extensions = prior.extensions.copy(tavernScripts = listOf(script, other)))
            .tavernMigrate(prior, history)
        assertEquals(stored, added.tavernState(history))
        val removed = added.copy(extensions = added.extensions.copy(tavernScripts = listOf(other)))
            .tavernMigrate(added, history)
        assertEquals(state("chapter"), removed.tavernState(history))
        val disabled = removed.copy(enabled = false).tavernMigrate(removed, history)
        assertEquals(TavernRuntimeState(), disabled.tavernState(history))
        val reenabled = disabled.copy(enabled = true).tavernMigrate(disabled, history)
        assertEquals(state("chapter"), reenabled.tavernState(history))
        val differentRole = reenabled.copy(profile = RpProfile(character = "不同角色"))
            .tavernMigrate(reenabled, history)
        assertEquals(TavernRuntimeState(), differentRole.tavernState(history))
    }

    @Test fun scriptHistoryExcludesSystemAndContextCheckpointAndKeepsVisibleIndices() {
        val source = listOf(UIMessage.system("hidden"), UIMessage.user("hello"),
            UIMessage.assistant("summary").copy(isContextCheckpoint = true), UIMessage.assistant("visible"))
        val visible = config.tavernHistory(source)
        assertEquals(listOf(1, 3), visible.sourceIndices)
        assertEquals(listOf("hello", "visible"), visible.messages.map { it.message })
        assertEquals(3, visible.lineages.size)
    }
}
