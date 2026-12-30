package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random
import kotlin.uuid.Uuid

/** #10: bounded, deterministic state sequences with an independent text/selection oracle. */
class ConversationSequenceInvariantTest {
    @Test
    fun branchEditsDeletesAndStaleActionsPreserveSelection() {
        for (seed in listOf(1, 7, 19, 77, 101, 2026, 206, 1209)) {
            val random = Random(seed)
            val initial = (0..3).map { "initial_$it" }
            val expected = initial.toMutableList()
            var selected = initial[1]
            val node = MessageNode(messages = initial.map { UIMessage.assistant(it) }, selectIndex = 1)
            var actual = Conversation(assistantId = Uuid.random(), messageNodes = listOf(node))
            val steps = mutableListOf<String>()
            val removedIds = mutableListOf<Uuid>()
            repeat(48) { step ->
                val before = actual
                val current = actual.messageNodes.single()
                val pick = random.nextInt(expected.size)
                when (random.nextInt(5)) {
                    0 -> {
                        selected = expected[pick]
                        actual = actual.selectBranch(node.id, pick)
                        steps += "select($pick)"
                    }
                    1 -> {
                        val newText = "edit_${seed}_$step"
                        actual = actual.editMessage(current.messages[pick].id, listOf(UIMessagePart.Text(newText)))
                        expected += newText
                        selected = newText
                        steps += "edit($pick,$newText)"
                    }
                    2 -> if (expected.size > 1) {
                        val deleted = expected[pick]
                        removedIds += current.messages[pick].id
                        expected.removeAt(pick)
                        if (selected == deleted) selected = expected[pick.coerceAtMost(expected.lastIndex)]
                        actual = actual.deleteMessage(current.messages[pick].id)!!
                        steps += "delete($pick,$deleted)"
                    } else {
                        actual = actual.selectBranch(node.id, 0)
                        steps += "keepOnlyBranch"
                    }
                    3 -> {
                        // A display-only update must not switch the active branch or change the request text.
                        actual = actual.withTranslation(current.messages[pick].id, "translation_$step")
                        steps += "translate($pick)"
                    }
                    else -> {
                        // Use a real stale id if available, otherwise an unmatched synthetic id.
                        val stale = removedIds.lastOrNull() ?: Uuid.random()
                        actual = actual.editMessage(stale, listOf(UIMessagePart.Text("stale")))
                        assertEquals("seed=$seed step=$step stale edit must be ignored", before, actual)
                        assertNull("seed=$seed step=$step stale delete", actual.deleteMessage(stale))
                        steps += "staleEditDelete"
                    }
                }
                val context = "seed=$seed first divergent step=$step trace=${steps.joinToString(" -> ")}"
                val resultNode = actual.messageNodes.single()
                assertEquals(context, node.id, resultNode.id)
                assertEquals(context, expected, resultNode.messages.map { it.toText() })
                assertEquals(context, selected, resultNode.currentMessage.toText())
                assertEquals(context, selected, actual.currentMessages.single().toText())
            }
        }
    }
}
