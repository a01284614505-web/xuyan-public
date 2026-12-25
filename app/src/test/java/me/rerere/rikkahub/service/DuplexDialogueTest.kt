package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.ReasoningType
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.cancelInterruptedTools
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DuplexDialogueTest {
    @Test fun unmarkedProseIsPreservedAndWaits() {
        val message = UIMessage.assistant("第一段\n\n第二段")
        val result = parseDuplexMessage(message)
        assertEquals(message, result.message)
        assertNull(result.next.delayMillis)
    }

    @Test fun eachStepCanContinueOrWaitWithoutVisibleProtocol() {
        val result = parseDuplexMessage(UIMessage.assistant("我想起一件事\n<xuyan:again/>"))
        assertEquals("我想起一件事", result.message?.toText())
        assertEquals(0L, result.next.delayMillis ?: -1L)
        assertNull(parseDuplexMessage(UIMessage.assistant("<xuyan:silence/>")).message)
    }

    @Test fun boundedPauseAndLiteralInlineMarker() {
        val result = parseDuplexMessage(UIMessage.assistant("等一会儿\n<xuyan:pause-999/>"))
        assertEquals(20000L, result.next.delayMillis ?: -1L)
        assertEquals("等一会儿", result.message?.toText())
        val literal = UIMessage.assistant("标记 <xuyan:wait/> 的说明")
        assertEquals(literal, parseDuplexMessage(literal).message)
    }

    @Test fun eachCumulativeDeltaShowsProseWithoutExposingPartialControl() {
        val original = UIMessage.assistant("")
        val marker = "\n<xuyan:pause-10/>"
        for (length in 0..marker.length) {
            val raw = original.copy(parts = listOf(UIMessagePart.Text("你好" + marker.take(length))))
            val preview = previewDuplexMessage(raw)
            assertEquals("你好", preview?.toText()?.trimEnd())
            assertEquals(original.id, preview?.id)
        }
        assertEquals("你好", parseDuplexMessage(original.copy(parts = listOf(UIMessagePart.Text("你好" + marker)))).message?.toText())
    }

    @Test fun literalAngleBracketReappearsAsSoonAsNotAControlPrefix() {
        assertEquals("例子", previewDuplexMessage(UIMessage.assistant("例子<"))?.toText())
        assertEquals("例子<item>", previewDuplexMessage(UIMessage.assistant("例子<item>"))?.toText())
        assertEquals("例子<", parseDuplexMessage(UIMessage.assistant("例子<")).message?.toText())
        assertNull(previewDuplexMessage(UIMessage.assistant("<xuyan:silence/>")))
    }

    @Test fun legacyEnvelopeKeepsEverySegmentAndFinalizationMetadata() {
        assertNull(previewDuplexMessage(UIMessage.assistant("<bub")))
        val raw = UIMessage.assistant("<bubble>第一条</bubble><bubble>第二条</bubble>\n<xuyan:again/>")
            .copy(generationTimeMs = 340L, stepCount = 2)
        assertEquals("第一条\n\n第二条", previewDuplexMessage(raw)?.toText())
        val completed = parseDuplexMessage(raw).message!!
        assertEquals("第一条\n\n第二条", completed.toText())
        assertEquals(raw.id, completed.id)
        assertEquals(340L, completed.generationTimeMs)
        assertEquals(2, completed.stepCount)
        assertEquals("第一条\n\n第二条", previewDuplexMessage(UIMessage.assistant("<bubble>第一条</bubble><bubble>第二条</bub"))?.toText())
    }

    @Test fun reasoningSummaryCanShowBeforeFirstTextAndSilenceLeavesNoBubble() {
        val summary = UIMessagePart.Reasoning("公开摘要", reasoningType = ReasoningType.SUMMARY_TEXT)
        val raw = UIMessage.assistant("<xuyan:silence/>").copy(parts = listOf(summary, UIMessagePart.Text("<xuyan:silence/>")))
        assertEquals(listOf(summary), previewDuplexMessage(raw)?.parts)
        assertNull(parseDuplexMessage(raw).message)
    }

    @Test fun approvalAndAutomaticToolStatesNeverForceRealtimeInputIntoQueue() {
        for (awaiting in listOf(false, true)) {
            assertTrue(canDeliverDuplexInput(true, true, awaiting, false))
            assertFalse(canDeliverDuplexInput(false, true, awaiting, false))
            assertFalse(canDeliverDuplexInput(true, true, awaiting, true))
        }
        assertTrue(canDeliverDuplexInput(true, false, true, false))
        assertFalse(canDeliverDuplexInput(true, false, false, false))
    }

    @Test fun anchorAndApprovalHistoryKeepToolCallResultBeforeNewUserInput() {
        val user = UIMessage.user("先搜索").toMessageNode()
        val newUser = UIMessage.user("顺便问一句")
        val secondUser = UIMessage.user("再补一句")
        val tool = UIMessagePart.Tool("tool-1", "lookup", "{}", approvalState = me.rerere.ai.ui.ToolApprovalState.Pending)
        val reply = UIMessage.assistant("").copy(parts = listOf(tool))
        var conversation = Conversation.ofId(kotlin.uuid.Uuid.random()).copy(messageNodes = listOf(user, newUser.toMessageNode(), secondUser.toMessageNode()))
        conversation = conversation.upsertDuplexReply(reply.id, user.id, reply)
        assertEquals(listOf(user.currentMessage.id, reply.id, newUser.id, secondUser.id), conversation.currentMessages.map { it.id })
        assertEquals(listOf(user.currentMessage.id, reply.id), conversation.approvalResumeHistory(reply.id).map { it.id })
        val executed = tool.copy(approvalState = me.rerere.ai.ui.ToolApprovalState.Approved, output = listOf(UIMessagePart.Text("结果")))
        val completed = reply.copy(parts = listOf(executed, UIMessagePart.Text("完成")))
        conversation = conversation.upsertDuplexReply(reply.id, user.id, completed)
        assertEquals(listOf(user.currentMessage.id, reply.id, newUser.id, secondUser.id), conversation.currentMessages.map { it.id })
        assertEquals(listOf(executed), conversation.currentMessages[1].getTools())
        assertEquals(1, conversation.messageNodes[1].messages.size)
        assertEquals(listOf(newUser.id, secondUser.id), conversation.currentMessages.drop(2).map { it.id })
    }

    @Test fun silentPreviewRemovalPreservesUserSuffixAndDeletedAnchorIsNotResurrected() {
        val first = UIMessage.user("一").toMessageNode()
        val next = UIMessage.user("二").toMessageNode()
        val assistant = UIMessage.assistant("先前显示")
        val initial = Conversation.ofId(kotlin.uuid.Uuid.random()).copy(messageNodes = listOf(first, next))
        val withPreview = initial.upsertDuplexReply(assistant.id, first.id, assistant)
        assertEquals(initial, withPreview.removeDuplexPreview(assistant.id, assistant.id))
        val removed = initial.copy(messageNodes = listOf(next))
        assertEquals(removed, removed.upsertDuplexReply(assistant.id, first.id, assistant))
    }

    @Test fun stopClosesToolPairBeforePendingUserSuffixWithoutDroppingReply() {
        val first = UIMessage.user("先搜索").toMessageNode()
        val next = UIMessage.user("新消息").toMessageNode()
        val tool = UIMessagePart.Tool("c1", "lookup", "{}")
        val reply = UIMessage.assistant("已经生成的一部分").copy(parts = listOf(UIMessagePart.Text("已经生成的一部分"), tool))
        val initial = Conversation.ofId(kotlin.uuid.Uuid.random()).copy(messageNodes = listOf(first, next))
            .upsertDuplexReply(reply.id, first.id, reply)
        val cancelled = initial.cancelInterruptedTools(reply.id)!!
        assertEquals(listOf(first.currentMessage.id, reply.id, next.currentMessage.id), cancelled.currentMessages.map { it.id })
        assertTrue(cancelled.currentMessages[1].getTools().single().isExecuted)
        assertEquals("已经生成的一部分\n", cancelled.currentMessages[1].toText())
        assertNull(cancelled.cancelInterruptedTools(reply.id))
    }
}
