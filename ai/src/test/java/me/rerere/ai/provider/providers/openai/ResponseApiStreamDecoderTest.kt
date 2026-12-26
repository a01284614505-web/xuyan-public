package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.OpenAIReasoningMetadata
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.ServerToolMetadata
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.util.HttpException
import me.rerere.ai.util.json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseApiStreamDecoderTest {
    private val api = ResponseAPI(OkHttpClient())

    @Test
    fun `incomplete response should preserve terminal metadata and usage`() {
        val decoder = ResponseApiStreamDecoder()
        val result = decoder.accept(SseEvent(
            event = "response.incomplete",
            data = json.encodeToString(buildJsonObject {
                put("type", "response.incomplete")
                put("response", buildJsonObject {
                    put("id", "resp_incomplete")
                    put("model", "test-model")
                    put("status", "incomplete")
                    put("incomplete_details", buildJsonObject {
                        put("reason", "max_output_tokens")
                    })
                    put("usage", buildJsonObject {
                        put("input_tokens", 10)
                        put("output_tokens", 20)
                        put("total_tokens", 30)
                        put("input_tokens_details", buildJsonObject {
                            put("cached_tokens", 4)
                        })
                    })
                })
            }),
        ))

        assertTrue(result.completed)
        assertEquals(
            TokenUsage(promptTokens = 10, completionTokens = 20, cachedTokens = 4, totalTokens = 30),
            (result.chunks[0] as StreamChunk.Usage).usage,
        )
        assertEquals(
            StreamChunk.Finish(
                finishReason = "incomplete:max_output_tokens",
                responseId = "resp_incomplete",
                model = "test-model",
            ),
            result.chunks[1],
        )
        assertTrue(decoder.onClosed().isEmpty())
    }

    @Test
    fun `failed response should terminate with provider error`() {
        val decoder = ResponseApiStreamDecoder()

        val exception = assertThrows(HttpException::class.java) {
            decoder.accept(SseEvent(
                event = "response.failed",
                data = json.encodeToString(buildJsonObject {
                    put("type", "response.failed")
                    put("response", buildJsonObject {
                        put("id", "resp_failed")
                        put("status", "failed")
                        put("error", buildJsonObject {
                            put("code", "server_error")
                            put("message", "Upstream generation failed")
                        })
                    })
                }),
            ))
        }

        assertEquals("Upstream generation failed", exception.message)
        assertTrue(decoder.onClosed().isEmpty())
    }

    @Test
    fun `reasoning item without summary should preserve encrypted content`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(reasoningItemEvent("response.output_item.added")))
            addAll(decoder.decode(reasoningItemEvent("response.output_item.done", "encrypted")))
        }

        assertEquals(2, chunks.size)
        assertTrue(chunks[0] is StreamChunk.ReasoningStart)
        assertTrue(chunks[1] is StreamChunk.ReasoningEnd)

        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val messages = chunks.fold(listOf(UIMessage.user("hello"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }
        val reasoning = messages.last().parts.single() as UIMessagePart.Reasoning

        assertEquals("", reasoning.reasoning)
        assertEquals("rs_test", reasoning.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertEquals("encrypted", reasoning.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
        assertFalse(messages.last().isValidToUpload())

        // ResponseAPI must still replay metadata-only reasoning even though generic providers consider it empty.
        val reasoningItem = api.buildMessages(messages).last().jsonObject
        assertEquals("reasoning", reasoningItem["type"]?.jsonPrimitive?.content)
        assertEquals("rs_test", reasoningItem["id"]?.jsonPrimitive?.content)
        assertEquals("encrypted", reasoningItem["encrypted_content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `reasoning item should keep final metadata after summary done event`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(reasoningItemEvent("response.output_item.added")))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.reasoning_summary_text.delta")
                put("item_id", "rs_test")
                put("summary_index", 0)
                put("delta", "summary")
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.reasoning_summary_text.done")
                put("item_id", "rs_test")
                put("summary_index", 0)
            }))
            addAll(decoder.decode(reasoningItemEvent("response.output_item.done", "encrypted")))
        }

        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val messages = chunks.fold(listOf(UIMessage.user("hello"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }
        val reasoningParts = messages.last().parts.filterIsInstance<UIMessagePart.Reasoning>()

        assertEquals(1, reasoningParts.size)
        assertEquals("summary", reasoningParts.single().reasoning)
        assertEquals(
            "encrypted",
            reasoningParts.single().metadataAs<OpenAIReasoningMetadata>()?.encryptedContent,
        )
        assertEquals(ReasoningType.SUMMARY_TEXT, reasoningParts.single().reasoningType)
    }

    @Test
    fun `raw reasoning and summary with the same index should remain distinct without replaying plaintext`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(reasoningItemEvent("response.output_item.added")))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.reasoning_text.delta")
                put("item_id", "rs_test")
                put("content_index", 0)
                put("delta", "raw")
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.reasoning_summary_text.delta")
                put("item_id", "rs_test")
                put("summary_index", 0)
                put("delta", "summary")
            }))
            addAll(decoder.decode(reasoningItemEvent("response.output_item.done", "encrypted")))
        }

        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val messages = chunks.fold(listOf(UIMessage.user("hello"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }
        val reasoningParts = messages.last().parts.filterIsInstance<UIMessagePart.Reasoning>()

        assertEquals(2, reasoningParts.size)
        assertEquals("raw", reasoningParts.single { it.reasoningType == ReasoningType.REASONING_TEXT }.reasoning)
        assertEquals("summary", reasoningParts.single { it.reasoningType == ReasoningType.SUMMARY_TEXT }.reasoning)

        val reasoningItem = api.buildMessages(messages).last().jsonObject
        assertEquals(
            "summary",
            reasoningItem["summary"]?.jsonArray?.single()?.jsonObject
                ?.get("text")?.jsonPrimitive?.content,
        )
        assertEquals("encrypted", reasoningItem["encrypted_content"]?.jsonPrimitive?.content)
        assertFalse(reasoningItem.containsKey("content"))
    }

    @Test
    fun `web search events should produce one completed server tool`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.output_item.added")
                put("item", webSearchItem("in_progress"))
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.web_search_call.searching")
                put("item_id", "ws_1")
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.web_search_call.completed")
                put("item_id", "ws_1")
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.output_item.done")
                put("item", webSearchItem("completed"))
            }))
        }

        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val messages = chunks.fold(listOf(UIMessage.user("search"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }
        val tool = messages.last().parts.single() as UIMessagePart.ServerTool

        assertEquals("ws_1", tool.toolCallId)
        assertEquals("web_search", tool.toolName)
        assertEquals("search", tool.input?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals(ServerToolStatus.COMPLETED, tool.status)
        assertEquals(
            "web_search_call",
            tool.metadataAs<ServerToolMetadata>()?.call?.get("type")?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `text continued in the same item after server tools should become a new part`() {
        // xAI：搜索前后的正文都写在同一个 message item 里
        val decoder = ResponseApiStreamDecoder()
        fun text(delta: String) = buildJsonObject {
            put("type", "response.output_text.delta")
            put("item_id", "msg_1")
            put("output_index", 1)
            put("content_index", 0)
            put("delta", delta)
        }
        val chunks = buildList {
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.content_part.added")
                put("item_id", "msg_1")
                put("content_index", 0)
                put("part", buildJsonObject { put("type", "output_text") })
            }))
            addAll(decoder.decode(text("Let me search. ")))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.output_item.added")
                put("item", webSearchItem("in_progress"))
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.output_item.done")
                put("item", webSearchItem("completed"))
            }))
            addAll(decoder.decode(reasoningItemEvent("response.output_item.done", encryptedContent = "tool")))
            addAll(decoder.decode(text("Here is ")))
            addAll(decoder.decode(text("the answer.")))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.output_text.done")
                put("item_id", "msg_1")
                put("content_index", 0)
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.completed")
                put("response", buildJsonObject { put("id", "resp_1") })
            }))
        }

        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val parts = chunks.fold(listOf(UIMessage.user("news"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }.last().parts

        assertEquals(4, parts.size)
        assertEquals("Let me search. ", (parts[0] as UIMessagePart.Text).text)
        assertTrue(parts[1] is UIMessagePart.ServerTool)
        assertTrue(parts[2] is UIMessagePart.Reasoning)
        assertEquals("Here is the answer.", (parts[3] as UIMessagePart.Text).text)
        assertEquals(
            chunks.count { it is StreamChunk.TextStart },
            chunks.count { it is StreamChunk.TextEnd },
        )
    }

    @Test
    fun `non streaming response should parse web search without synthetic output`() {
        val result = api.parseResponseOutput(buildJsonObject {
            put("id", "resp_1")
            put("model", "test-model")
            put("status", "completed")
            put("output", buildJsonArray { add(webSearchItem("completed")) })
        })

        val tool = result.message.parts.single() as UIMessagePart.ServerTool
        assertEquals(ServerToolStatus.COMPLETED, tool.status)
        assertEquals(null, tool.output)
        assertEquals("Kotlin", tool.input?.jsonObject?.get("query")?.jsonPrimitive?.content)
    }

    @Test
    fun `non streaming response should preserve metadata-only reasoning`() {
        val result = api.parseResponseOutput(buildJsonObject {
            put("id", "resp_1")
            put("model", "test-model")
            put("status", "completed")
            put("output", buildJsonArray {
                add(buildJsonObject {
                    put("type", "reasoning")
                    put("id", "rs_test")
                    put("encrypted_content", "encrypted")
                    put("summary", buildJsonArray {})
                    put("content", buildJsonArray {})
                })
            })
        })

        val reasoning = result.message.parts.single() as UIMessagePart.Reasoning
        assertEquals("", reasoning.reasoning)
        assertEquals("rs_test", reasoning.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertEquals("encrypted", reasoning.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)

        val reasoningItem = api.buildMessages(listOf(result.message)).single().jsonObject
        assertEquals("reasoning", reasoningItem["type"]?.jsonPrimitive?.content)
        assertEquals("rs_test", reasoningItem["id"]?.jsonPrimitive?.content)
        assertEquals("encrypted", reasoningItem["encrypted_content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `non streaming response should distinguish raw reasoning and summary`() {
        val result = api.parseResponseOutput(buildJsonObject {
            put("id", "resp_1")
            put("model", "test-model")
            put("status", "completed")
            put("output", buildJsonArray {
                add(buildJsonObject {
                    put("type", "reasoning")
                    put("id", "rs_test")
                    put("encrypted_content", "encrypted")
                    put("summary", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "summary_text")
                            put("text", "summary")
                        })
                    })
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "reasoning_text")
                            put("text", "raw")
                        })
                    })
                })
            })
        })

        val reasoningParts = result.message.parts.filterIsInstance<UIMessagePart.Reasoning>()
        assertEquals(2, reasoningParts.size)
        assertEquals("raw", reasoningParts.single { it.reasoningType == ReasoningType.REASONING_TEXT }.reasoning)
        assertEquals("summary", reasoningParts.single { it.reasoningType == ReasoningType.SUMMARY_TEXT }.reasoning)
        reasoningParts.forEach {
            assertEquals("rs_test", it.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
            assertEquals("encrypted", it.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
        }
    }

    @Test
    fun `function call arguments without item_id should fall back to call_id`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(functionCallItemEvent("response.output_item.added", id = "fc_1")))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.function_call_arguments.delta")
                put("output_index", 1)
                put("call_id", "call_1")
                put("delta", "{\"query\":")
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.function_call_arguments.delta")
                put("output_index", 1)
                put("call_id", "call_1")
                put("delta", "\"Kotlin\"}")
            }))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.function_call_arguments.done")
                put("output_index", 1)
                put("call_id", "call_1")
                put("arguments", "{\"query\":\"Kotlin\"}")
            }))
            addAll(decoder.decode(functionCallItemEvent("response.output_item.done", id = "fc_1")))
        }

        assertSingleSearchTool(chunks)
    }

    @Test
    fun `function call arguments without any id should fall back to output_index`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(functionCallItemEvent("response.output_item.added", id = null)))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.function_call_arguments.delta")
                put("output_index", 1)
                put("delta", "{\"query\":\"Kotlin\"}")
            }))
            addAll(decoder.decode(functionCallItemEvent("response.output_item.done", id = null)))
        }

        assertSingleSearchTool(chunks)
    }

    @Test
    fun `server executed function call output should mark tool as executed`() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.decode(functionCallItemEvent("response.output_item.added", id = "fc_1")))
            addAll(decoder.decode(buildJsonObject {
                put("type", "response.function_call_arguments.done")
                put("item_id", "fc_1")
                put("arguments", "{\"query\":\"Kotlin\"}")
            }))
            addAll(decoder.decode(functionCallItemEvent("response.output_item.done", id = "fc_1")))
            addAll(decoder.decode(functionCallOutputItemEvent("response.output_item.added")))
            addAll(decoder.decode(functionCallOutputItemEvent("response.output_item.done")))
        }

        assertSingleSearchTool(chunks)
        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val tool = chunks.fold(listOf(UIMessage.user("search"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }.last().getTools().single()
        assertTrue(tool.isExecuted)
        assertEquals("result", tool.output.filterIsInstance<UIMessagePart.Text>().single().text)
    }

    @Test
    fun `non streaming response should attach server executed function call output`() {
        val result = api.parseResponseOutput(buildJsonObject {
            put("id", "resp_1")
            put("model", "test-model")
            put("status", "completed")
            put("output", buildJsonArray {
                add(buildJsonObject {
                    put("type", "function_call")
                    put("id", "fc_1")
                    put("call_id", "call_1")
                    put("name", "search_web")
                    put("arguments", "{\"query\":\"Kotlin\"}")
                })
                add(buildJsonObject {
                    put("type", "function_call_output")
                    put("call_id", "call_1")
                    put("output", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "input_text")
                            put("text", "result")
                        })
                    })
                })
            })
        })

        val tool = result.message.getTools().single()
        assertTrue(tool.isExecuted)
        assertEquals("result", tool.output.filterIsInstance<UIMessagePart.Text>().single().text)
    }

    private fun functionCallOutputItemEvent(type: String) = buildJsonObject {
        put("type", type)
        put("output_index", 2)
        put("item", buildJsonObject {
            put("type", "function_call_output")
            put("id", "fco_1")
            put("call_id", "call_1")
            put("output", "result")
        })
    }

    private fun assertSingleSearchTool(chunks: List<StreamChunk>) {
        val handler = StreamChunkHandler(Model(modelId = "test-model"))
        val messages = chunks.fold(listOf(UIMessage.user("search"))) { messages, chunk ->
            handler.handle(messages, chunk)
        }
        val tool = messages.last().parts.filterIsInstance<UIMessagePart.Tool>().single()
        assertEquals("call_1", tool.toolCallId)
        assertEquals("search_web", tool.toolName)
        assertEquals("Kotlin", tool.inputAsJson().jsonObject["query"]?.jsonPrimitive?.content)
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallEnd })
    }

    private fun functionCallItemEvent(type: String, id: String?) = buildJsonObject {
        put("type", type)
        put("output_index", 1)
        put("item", buildJsonObject {
            put("type", "function_call")
            id?.let { put("id", it) }
            put("call_id", "call_1")
            put("name", "search_web")
            put("arguments", "")
        })
    }

    private fun webSearchItem(status: String) = buildJsonObject {
        put("type", "web_search_call")
        put("id", "ws_1")
        put("status", status)
        put("action", buildJsonObject {
            put("type", "search")
            put("query", "Kotlin")
        })
    }


    @Test
    fun `summary only in done event is rendered once and final snapshot corrects partial text`() {
        val decoder = ResponseApiStreamDecoder()
        val frames = listOf(
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"reasoning","id":"rs_test","summary":[]}}""",
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Partial"}""",
            """{"type":"response.reasoning_summary_text.done","item_id":"rs_test","summary_index":0,"text":"Final summary"}""",
            """{"type":"response.reasoning_summary_part.done","item_id":"rs_test","summary_index":0,"part":{"type":"summary_text","text":"Final summary"}}""",
            """{"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_test","encrypted_content":"opaque","summary":[{"type":"summary_text","text":"Final summary"}]}}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"Final summary"}]}],"usage":{"input_tokens":12,"output_tokens":6,"input_tokens_details":{"cached_tokens":4},"output_tokens_details":{"reasoning_tokens":3}}}}"""
        )
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage(role = me.rerere.ai.core.MessageRole.USER, parts = listOf(UIMessagePart.Text("test"))))
        frames.forEach { frame ->
            decoder.accept(SseEvent(event = null, data = frame)).chunks.forEach { chunk ->
                messages = handler.handle(messages, chunk)
            }
        }
        val final = messages.last()
        val part = final.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Final summary", part.reasoning)
        assertEquals(ReasoningType.SUMMARY_TEXT, part.reasoningType)
        assertEquals("opaque", part.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
        assertTrue(part.finishedAt != null)
        assertEquals(TokenUsage(promptTokens=12, completionTokens=6, cachedTokens=4, totalTokens=18), final.usage)
    }

    @Test
    fun `terminal output can supply multiple public summary parts without deltas`() {
        val decoder = ResponseApiStreamDecoder()
        val frames = listOf(
            """{"type":"response.output_item.added","item":{"type":"reasoning","id":"rs_test"}}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"One"},{"type":"summary_text","text":"Two"}],"encrypted_content":"opaque"}]}}"""
        )
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage(role = me.rerere.ai.core.MessageRole.USER, parts = listOf(UIMessagePart.Text("test"))))
        frames.forEach { frame ->
            decoder.accept(SseEvent(event = null, data = frame)).chunks.forEach { chunk -> messages = handler.handle(messages, chunk) }
        }
        val parts = messages.last().parts.filterIsInstance<UIMessagePart.Reasoning>()
        assertEquals(listOf("One", "Two"), parts.map { it.reasoning })
        assertTrue(parts.all { it.reasoningType == ReasoningType.SUMMARY_TEXT })
        assertTrue(parts.all { it.finishedAt != null })
    }

    @Test
    fun `terminal reasoning snapshot replaces earlier opaque metadata for the same item`() {
        val decoder = ResponseApiStreamDecoder()
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage(role = me.rerere.ai.core.MessageRole.USER, parts = listOf(UIMessagePart.Text("test"))))
        listOf(
            """{"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"Visible"}],"encrypted_content":"item-opaque"}}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"Visible"}],"encrypted_content":"terminal-opaque"}]}}"""
        ).forEach { frame ->
            decoder.accept(SseEvent(event = null, data = frame)).chunks.forEach { messages = handler.handle(messages, it) }
        }
        val part = messages.last().parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Visible", part.reasoning)
        assertEquals("terminal-opaque", part.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
    }

    @Test
    fun `late terminal summary corrects a previously closed item without duplicate part`() {
        val decoder = ResponseApiStreamDecoder()
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage(role = me.rerere.ai.core.MessageRole.USER, parts = listOf(UIMessagePart.Text("test"))))
        listOf(
            """{"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"Partial"}]}}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_test","summary":[{"type":"summary_text","text":"Corrected"}]}]}}"""
        ).forEach { frame ->
            decoder.accept(SseEvent(event = null, data = frame)).chunks.forEach { messages = handler.handle(messages, it) }
        }
        assertEquals("Corrected", messages.last().parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
    }

    @Test
    fun `empty instructions fallback is opt in and never overrides existing prompts`() {
        val body = buildJsonObject {}
        val enabled = ResponseProviderCapabilities(emptyInstructionsFallback = true)
        val system = UIMessage(role = me.rerere.ai.core.MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text("original")))
        assertEquals(body, applyResponsesEmptyInstructionsFallback(body, ResponseProviderCapabilities(), emptyList()))
        assertTrue(applyResponsesEmptyInstructionsFallback(body, enabled, emptyList()).containsKey("instructions"))
        assertEquals(body, applyResponsesEmptyInstructionsFallback(body, enabled, listOf(system)))
        val explicit = buildJsonObject { put("instructions", "explicit") }
        assertEquals(explicit, applyResponsesEmptyInstructionsFallback(explicit, enabled, emptyList()))
        val developer = buildJsonObject {
            put("input", buildJsonArray { add(buildJsonObject { put("role", "developer"); put("content", "keep") }) })
        }
        assertEquals(developer, applyResponsesEmptyInstructionsFallback(developer, enabled, emptyList()))
    }

    private fun publicSummaryFrames(vararg frames: String): UIMessage {
        val decoder = ResponseApiStreamDecoder()
        val handler = StreamChunkHandler()
        var messages = listOf(UIMessage.user("hello"))
        frames.forEach { frame ->
            decoder.accept(SseEvent(data = frame)).chunks.forEach { messages = handler.handle(messages, it) }
        }
        decoder.onClosed().forEach { messages = handler.handle(messages, it) }
        return messages.last()
    }

    @Test
    fun `index-only public summary before item mapping survives an empty done snapshot`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Early "}""",
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"reasoning","id":"rs_late","summary":[]}}""",
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"visible"}""",
            """{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","id":"rs_late","summary":[],"encrypted_content":"opaque"}}"""
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Early visible", part.reasoning)
        assertEquals(ReasoningType.SUMMARY_TEXT, part.reasoningType)
        assertEquals("rs_late", part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertEquals("opaque", part.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
        assertTrue(part.finishedAt != null)
    }

    @Test
    fun `terminal output resolves early summary index and replaces rather than duplicates text`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Partial"}""",
            """{"type":"response.reasoning_summary_text.delta","output_index":1,"summary_index":0,"delta":"Separate"}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_first","summary":[{"type":"summary_text","text":"Corrected final"}]},{"type":"reasoning","id":"rs_second","summary":[]}]}}"""
        )
        val parts = message.parts.filterIsInstance<UIMessagePart.Reasoning>()
        assertEquals(listOf("Corrected final", "Separate"), parts.map { it.reasoning })
        assertEquals(listOf("rs_first", "rs_second"), parts.map { it.metadataAs<OpenAIReasoningMetadata>()?.reasoningId })
        assertTrue(parts.all { it.finishedAt != null })
    }

    @Test
    fun `deferred fragments do not append behind a full item-id-only snapshot`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Early"}""",
            """{"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_full","summary":[{"type":"summary_text","text":"Early final"}]}}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_full","summary":[]}]}}"""
        )
        assertEquals("Early final", message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
    }

    @Test
    fun `deferred early fragments prepend before later item-id-only deltas`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Early "}""",
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_tail","summary_index":0,"delta":"tail"}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_tail","summary":[]}]}}"""
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Early tail", part.reasoning)
        assertEquals("rs_tail", part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
    }

    @Test
    fun `unbound summary is visible on close but not replayed as a provider reasoning item`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Local text"}""",
            """{"type":"response.output_text.delta","item_id":"msg_answer","output_index":1,"content_index":0,"delta":"Answer"}""",
            "[DONE]"
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Local text", part.reasoning)
        assertEquals(ReasoningType.SUMMARY_TEXT, part.reasoningType)
        assertEquals(null, part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertTrue(part.finishedAt != null)
        val input = api.buildMessages(listOf(message))
        assertFalse(input.any { it.jsonObject["type"]?.jsonPrimitive?.content == "reasoning" })
        assertTrue(input.toString().contains("Answer"))
        assertFalse(input.toString().contains("Local text"))
    }

    @Test
    fun `terminal visible summary missing a provider id remains local only`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Partial"}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","summary":[{"type":"summary_text","text":"Final"}],"encrypted_content":"opaque"}]}}"""
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Final", part.reasoning)
        assertEquals(null, part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertEquals(null, part.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
        assertTrue(api.buildMessages(listOf(message)).isEmpty())
    }

    @Test
    fun `direct summary item id remains real provider identity without lifecycle`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_real","summary_index":0,"delta":"Visible"}""",
            "[DONE]"
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Visible", part.reasoning)
        assertEquals("rs_real", part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        val upload = api.buildMessages(listOf(message)).single().jsonObject
        assertEquals("rs_real", upload["id"]?.jsonPrimitive?.content)
    }

    @Test
    fun `missing identity on reasoning lifecycle preserves public text and does not expose opaque state`() {
        val message = publicSummaryFrames(
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"reasoning","summary":[]}}""",
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"Partial"}""",
            """{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","summary":[{"type":"summary_text","text":"Public full"}],"encrypted_content":"opaque"}}""",
            """{"type":"response.output_text.delta","item_id":"msg","output_index":1,"delta":"Answer"}""",
            "[DONE]"
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Public full", part.reasoning)
        assertEquals(null, part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertEquals(null, part.metadataAs<OpenAIReasoningMetadata>()?.encryptedContent)
        assertFalse(api.buildMessages(listOf(message)).toString().contains("Public full"))
        assertTrue(api.buildMessages(listOf(message)).toString().contains("Answer"))
    }

    @Test
    fun `abbreviated reasoning lifecycle can later acquire genuine id and terminal correction`() {
        val message = publicSummaryFrames(
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"reasoning","summary":[{"type":"summary_text","text":"Early"}]}}""",
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":" text"}""",
            """{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","summary":[{"type":"summary_text","text":"Early text"}]}}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_real","summary":[{"type":"summary_text","text":"Corrected"}]}]}}"""
        )
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Corrected", part.reasoning)
        assertEquals("rs_real", part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
    }

    @Test
    fun `summary completion discards late duplicate deltas but accepts terminal correction`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_part.added","item_id":"rs_real","summary_index":0,"part":{"type":"summary_text","text":"Initial"}}""",
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_real","summary_index":0,"delta":" suffix"}""",
            """{"type":"response.reasoning_summary_text.done","item_id":"rs_real","summary_index":0,"text":"Initial suffix"}""",
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_real","summary_index":0,"delta":" suffix"}""",
            "[DONE]"
        )
        assertEquals("Initial suffix", message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
        val corrected = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.done","item_id":"rs_real","summary_index":0,"text":"Partial"}""",
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_real","summary_index":0,"delta":"Partial"}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_real","summary":[{"type":"summary_text","text":"Corrected"}]}]}}"""
        )
        assertEquals("Corrected", corrected.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
    }

    @Test
    fun `deferred final snapshot cannot be a prefix of later duplicate delta`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.done","output_index":0,"summary_index":0,"text":"Finished"}""",
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_real","summary_index":0,"delta":"Finished"}""",
            """{"type":"response.completed","response":{"output":[{"type":"reasoning","id":"rs_real","summary":[]}]}}"""
        )
        assertEquals("Finished", message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
    }

    @Test
    fun `conflicting explicit identity never steals another summary index binding`() {
        val message = publicSummaryFrames(
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_first","output_index":0,"summary_index":0,"delta":"A"}""",
            """{"type":"response.reasoning_summary_text.delta","item_id":"rs_other","output_index":0,"summary_index":0,"delta":"B"}""",
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"summary_index":0,"delta":"+"}""",
            "[DONE]"
        )
        val parts = message.parts.filterIsInstance<UIMessagePart.Reasoning>()
        assertEquals(listOf("A+", "B"), parts.map { it.reasoning })
        assertEquals(listOf("rs_first", "rs_other"), parts.map { it.metadataAs<OpenAIReasoningMetadata>()?.reasoningId })
    }

    @Test
    fun `non streaming missing provider identity keeps only public summary locally`() {
        val raw = """{"id":"resp_1","model":"test-model","status":"completed","output":[{"type":"reasoning","summary":[{"type":"summary_text","text":"Public"}],"encrypted_content":"opaque","content":[{"type":"reasoning_text","text":"private transport"}]}]}"""
        val message = api.parseResponseOutput(json.parseToJsonElement(raw).jsonObject).message
        val part = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Public", part.reasoning)
        assertEquals(ReasoningType.SUMMARY_TEXT, part.reasoningType)
        assertEquals(null, part.metadataAs<OpenAIReasoningMetadata>()?.reasoningId)
        assertTrue(api.buildMessages(listOf(message)).isEmpty())
    }

    private fun reasoningItemEvent(type: String, encryptedContent: String? = null) = buildJsonObject {
        put("type", type)
        put("item", buildJsonObject {
            put("type", "reasoning")
            put("id", "rs_test")
            encryptedContent?.let { put("encrypted_content", it) }
        })
    }

    private fun ResponseApiStreamDecoder.decode(payload: kotlinx.serialization.json.JsonObject): List<StreamChunk> =
        accept(SseEvent(
            event = payload["type"]?.jsonPrimitive?.content,
            data = json.encodeToString(payload),
        )).chunks
}
