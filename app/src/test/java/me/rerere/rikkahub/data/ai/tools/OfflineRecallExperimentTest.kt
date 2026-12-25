package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.provider.*
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.fts.MessageSearchResult
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

/** No production index. Synthetic unit vectors exercise the wire format and access checks only. */
class OfflineRecallExperimentTest {
    private enum class Mode { KEYWORD, VECTOR, HYBRID }

    @Test fun syntheticProviderOnly() = runBlocking {
        val owner = Uuid.random()
        val line = UIMessage.assistant("把台词卷找齐太折腾了；先翻目录，再一页页核对。")
        val chat = Conversation(assistantId = owner, messageNodes = listOf(line.toMessageNode()))
        var granted = false
        var requests = 0
        var revokeDuringRequest = false
        var fail = false
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            val request = chain.request()
            check(request.url.host == "example.invalid" && request.url.encodedPath == "/embeddings")
            val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            check(line.toText() in payload)
            if (revokeDuringRequest) granted = false
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (fail) 503 else 200).message("fixture")
                .body("""{"data":[{"embedding":[1,0]},{"embedding":[1,0]}]}""".toResponseBody()).build()
        }.build()
        val provider = OpenAIProvider(client, logPayloads = false)
        val hit = MessageSearchResult(chat.messageNodes.single().id.toString(), line.id.toString(),
            chat.id.toString(), "", chat.updateAt, line.toText())
        suspend fun candidates(mode: Mode, query: String, scope: Set<Uuid>): List<MessageSearchResult> {
            if (owner !in scope) return emptyList()
            val lexical = listOf(hit).filter { query in it.snippet }
            if (mode == Mode.KEYWORD || !granted) return lexical
            val vectors = try {
                provider.generateEmbedding(ProviderSetting.OpenAI(baseUrl = "https://example.invalid"),
                    EmbeddingGenerationParams(Model("fixture"), listOf(query, line.toText()), dimensions = 2))
                    .embeddings
            } catch (_: IllegalStateException) {
                return lexical
            }
            if (!granted) return lexical
            require(vectors.size == 2 && vectors.all { it.size == 2 })
            val dot = vectors[0].zip(vectors[1]).sumOf { (a, b) -> (a * b).toDouble() }
            val ranked = listOf(hit).filter { dot > 0.8 }
            return if (mode == Mode.VECTOR) ranked else (lexical + ranked).distinctBy { it.messageId }
        }
        suspend fun run(mode: Mode, query: String): String {
            val tools = historyTools(setOf(owner), { chat }, { q, scope -> candidates(mode, q, scope) })
            val result = tools.first().execute(buildJsonObject { put("query", query) }).single() as UIMessagePart.Text
            val source = Json.parseToJsonElement(result.text).jsonArray.singleOrNull() ?: return ""
            return (tools.last().execute(source).single() as UIMessagePart.Text).text
        }
        val indirect = "找旧记录为何那么辛苦"
        assertEquals("", run(Mode.HYBRID, indirect))
        assertTrue(line.toText() in run(Mode.KEYWORD, "台词卷"))
        assertEquals(0, requests)
        granted = true
        assertTrue(line.toText() in run(Mode.VECTOR, indirect))
        assertTrue(line.toText() in run(Mode.HYBRID, indirect))
        fail = true
        assertTrue(line.toText() in run(Mode.HYBRID, "台词卷"))
        fail = false
        revokeDuringRequest = true
        assertEquals("", run(Mode.VECTOR, indirect))
        assertEquals("", run(Mode.HYBRID, indirect))
        assertEquals(4, requests)
    }
}
