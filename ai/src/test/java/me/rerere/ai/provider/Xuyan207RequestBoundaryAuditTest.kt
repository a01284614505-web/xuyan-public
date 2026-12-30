package me.rerere.ai.provider

import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Xuyan207RequestBoundaryAuditTest {
    @get:Rule val temp = TemporaryFolder()

    private class Recorder : Provider<ProviderSetting> {
        val requests = mutableListOf<List<UIMessage>>()
        var open: () -> Flow<StreamChunk> = { emptyFlow() }
        override suspend fun listModels(providerSetting: ProviderSetting) = emptyList<Model>()
        override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>,
            params: TextGenerationParams): TextGenerationResult = error("stream expected")
        override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>,
            params: TextGenerationParams): Flow<StreamChunk> {
            requests += messages
            return open()
        }
    }

    private val history = listOf(UIMessage.user("🌿".repeat(2048)))
    private val params = TextGenerationParams(Model(), sessionId = "a", budgetTurnId = "turn",
        budgetMeasurementSupplied = true, budgetMeasuredContextTokens = 1001)

    private suspend fun checkRetry(open: () -> Flow<StreamChunk>, expected: Class<out Throwable>) {
        val recorder = Recorder()
        recorder.open = open
        val prompts = mutableListOf<RequestBudgetPrompt>()
        val guard = BudgetGuardProvider(recorder, decide = {
            prompts += it
            if (prompts.size == 1) RequestBudgetDecision.SEND_TURN else RequestBudgetDecision.CANCEL
        }) { RequestBudget(1000, strictApproval = true) }
        val stream = guard.streamText(ProviderSetting.OpenAI(), history, params)
        assertTrue(recorder.requests.isEmpty())
        assertTrue(expected.isInstance(runCatching { stream.toList() }.exceptionOrNull()))
        recorder.open = { emptyFlow() }
        val retry = runCatching { stream.toList() }.exceptionOrNull()
        assertEquals("declined retry reached provider", listOf(history), recorder.requests)
        assertEquals(2, prompts.size)
        assertTrue(retry is RequestBudgetCancelled)
    }

    @Test fun cancellationOpeningStreamRequiresFreshApproval() = runTest {
        checkRetry({ throw CancellationException("stopped while opening") }, CancellationException::class.java)
    }

    @Test fun failureCollectingStreamRequiresFreshApproval() = runTest {
        checkRetry({ flow { throw IOException("lost connection") } }, RequestBudgetApprovedSendFailed::class.java)
    }

    @Test fun measuredLimitAndStrictToggleInvalidatePreviousTurnGrant() = runTest {
        val recorder = Recorder()
        var budget = RequestBudget(1000, strictApproval = true)
        val prompts = mutableListOf<String>()
        val guard = BudgetGuardProvider(recorder, decide = {
            prompts += it.sessionId
            if (prompts.size == 1) RequestBudgetDecision.SEND_TURN else RequestBudgetDecision.CANCEL
        }) { budget }
        suspend fun send(count: Long, session: String = "a") {
            guard.streamText(ProviderSetting.OpenAI(), history,
                params.copy(sessionId = session, budgetMeasuredContextTokens = count)).toList()
        }
        send(999)
        send(1000)
        assertTrue(prompts.isEmpty())
        send(1001)
        send(1002)
        assertEquals(listOf("a"), prompts)
        budget = budget.copy(strictApproval = false)
        send(1003)
        budget = budget.copy(strictApproval = true)
        assertTrue(runCatching { send(1003) }.exceptionOrNull() is RequestBudgetCancelled)
        assertTrue(runCatching { send(1003, "b") }.exceptionOrNull() is RequestBudgetCancelled)
        assertEquals(listOf("a", "a", "b"), prompts)
        assertEquals(List(5) { history }, recorder.requests)
    }

    @Test fun visionReaderRechecksCurrentSizeAfterResizeAndDeletion() {
        val file = temp.newFile("photo.png")
        val reader = DeferredAttachmentContext(temp.root, Uuid.random(), Uuid.random(), true, true)
        val messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(
            UIMessagePart.Image(file.toURI().toString()),
        )))
        val marker = reader.project(messages, messages, allowFirstMedia = false).single().toText()
        val id = Regex("att_[a-f0-9]{64}").find(marker)!!.value
        val max = 4L * 1024 * 1024
        // Exercise file selection only. No bitmap decoding or model requests.
        java.io.RandomAccessFile(file, "rw").use { handle ->
            for (size in listOf(0L, max - 1, max, max + 1, max)) {
                handle.setLength(size)
                val parts = reader.read(id, 0, 1)
                assertEquals("bytes=$size", size in 1..max, parts.any { it is UIMessagePart.Image })
                assertTrue(reader.read(id, 1, 1).none { it is UIMessagePart.Image })
            }
        }
        assertTrue(file.delete())
        assertTrue("error" in (reader.read(id, 0, 1).single() as UIMessagePart.Text).text)
    }

    @Test fun pagedEscapedUnicodeRoundTripsThenBranchChangeRevokesAccess() {
        val content = "\u0001🌿中".repeat(1550) + "END"
        val file = temp.newFile("stored.bin").apply { writeText(content) }
        val chat = Uuid.random()
        val assistant = Uuid.random()
        val reader = DeferredAttachmentContext(temp.root, chat, assistant, true, false)
        val messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(
            UIMessagePart.Document(file.toURI().toString(), "notes.bin", "text/plain"),
        )))
        val marker = reader.project(messages, messages).single().toText()
        val id = Regex("att_[a-f0-9]{64}").find(marker)!!.value
        fun read(offset: Int, limit: Int): JsonObject {
            val raw = (reader.read(id, offset, limit).single() as UIMessagePart.Text).text
            assertTrue(raw.toByteArray().size <= 8192)
            return Json.parseToJsonElement(raw).jsonObject
        }
        for ((offset, limit) in listOf(-1 to 1, 0 to 0, 0 to 2001, Int.MAX_VALUE to 1)) {
            assertTrue("error" in read(offset, limit))
        }
        val restored = StringBuilder()
        var offset = 0
        for (page in 1..12) {
            val result = read(offset, 2000)
            val text = result.getValue("text").jsonPrimitive.content
            restored.append(text)
            offset += text.codePointCount(0, text.length)
            assertEquals(offset, result.getValue("nextOffset").jsonPrimitive.int)
            if (!result.getValue("hasMore").jsonPrimitive.boolean) break
        }
        assertEquals(content, restored.toString())
        reader.updateSelectedHistory(emptyList())
        assertTrue("error" in read(0, 1))
        reader.updateSelectedHistory(messages)
        assertEquals("🌿", read(1, 1).getValue("text").jsonPrimitive.content)
        for (other in listOf(DeferredAttachmentContext(temp.root, Uuid.random(), assistant, true, false),
            DeferredAttachmentContext(temp.root, chat, assistant, false, false))) {
            other.updateSelectedHistory(messages)
            assertTrue("error" in (other.read(id, 0, 2).single() as UIMessagePart.Text).text)
        }
    }
}
