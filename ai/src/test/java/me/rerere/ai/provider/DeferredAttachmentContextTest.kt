package me.rerere.ai.provider

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class DeferredAttachmentContextTest {
    @Test fun repeatedAttachmentAndPageDoNotConsumeTheNextPageBudget() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val source = source(File(root, "file.txt").apply { writeText("abcd") })
            val user = source.copy(parts = source.parts + source.parts.last())
            val context = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), true, false)
            val id = ref(context, listOf(user))
            val tools = listOf(0, 0, 2).mapIndexed { index, offset ->
                UIMessagePart.Tool(toolCallId = "call_$index", toolName = DeferredAttachmentContext.READ_TOOL,
                    input = """{"id":"$id","offset":$offset,"limit":2}""", output = context.read(id, offset, 2))
            }
            val history = listOf(user, UIMessage(role = MessageRole.ASSISTANT, parts = tools))
            val projected = context.project(history, history)
            assertEquals(1, idPattern.findAll(projected.first().toText()).count())
            val returned = projected.last().getTools()
            assertEquals(tools.map { it.toolCallId }, returned.map { it.toolCallId })
            assertEquals(tools.first().output, returned.first().output)
            assertTrue(returned[1].output != tools[1].output)
            assertEquals(tools.last().output, returned.last().output)
            assertTrue("error" in output(context, id, -1))
            assertTrue("error" in output(context, id, 0, 2001))
            assertTrue("error" in output(context, id, 5))
            val longer = tools[1].copy(input = tools[1].input.replace("limit\":2", "limit\":4"),
                output = context.read(id, 0, 4))
            val mixed = listOf(user, history.last().copy(parts = listOf(tools.first(), longer)))
            assertEquals(longer.output, context.project(mixed, mixed).last().getTools().last().output)
            val reverse = listOf(user, history.last().copy(parts = listOf(longer, tools.first(), tools.last())))
            val result = context.project(reverse, reverse).last().getTools()
            assertTrue(result[1].output != tools.first().output)
            assertEquals(tools.last().output, result.last().output)
            assertEquals(3, user.parts.size)
        } finally { root.deleteRecursively() }
    }

    @Test
    fun attachmentPrefixPreservesPairs() {
        assertEquals("a", "a😀b".attachmentPrefix(2))
        assertEquals("a😀", "a😀b".attachmentPrefix(3))
        assertEquals("", "😀".attachmentPrefix(0))
    }

    private val idPattern = Regex("att_[a-f0-9]{64}")
    private fun source(file: File, fileName: String = file.name) = UIMessage(
        role = MessageRole.USER, parts = listOf(UIMessagePart.Text("question"),
            UIMessagePart.Document(file.toURI().toString(), fileName, "text/plain")))
    private fun ref(context: DeferredAttachmentContext, history: List<UIMessage>): String =
        idPattern.find(context.project(history, history).last { it.role == MessageRole.USER }.toText())!!.value
    private fun output(context: DeferredAttachmentContext, id: String, offset: Int = 0, limit: Int = 2000) =
        Json.parseToJsonElement((context.read(id, offset, limit).first() as UIMessagePart.Text).text).jsonObject

    @Test fun `tiny and huge documents never automatically inject and original history is unchanged`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val small = File(root, "small.txt").apply { writeText("PRIVATE_TINY") }
            val big = File(root, "big.txt").apply { writeText("PRIVATE_BIG".repeat(120_000)) }
            val history = listOf(source(small), source(big))
            val context = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), true, true)
            val projected = context.project(history, history)
            assertTrue(projected.none { it.parts.any { p -> p is UIMessagePart.Document } })
            assertTrue(projected.none { "PRIVATE_TINY" in it.toText() || "PRIVATE_BIG" in it.toText() })
            assertEquals(2, history.count { it.parts.any { p -> p is UIMessagePart.Document } })
            assertTrue(projected.sumOf { it.toText().length } < 1600)
            val id = ref(context, history)
            assertTrue(output(context, id).getValue("text").jsonPrimitive.content.startsWith("PRIVATE_BIG"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `restart stable reference and Unicode pages without duplicate full text`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val chat = Uuid.random(); val assistant = Uuid.random()
        try {
            val text = "甲😀乙".repeat(4000)
            val file = File(root, "data.txt").apply { writeText(text) }
            val history = listOf(source(file))
            val first = DeferredAttachmentContext(root, chat, assistant, true, false)
            val id = ref(first, history)
            val restarted = DeferredAttachmentContext(root, chat, assistant, true, false)
            assertEquals(id, ref(restarted, history))
            val one = output(restarted, id, 0, 2000)
            val next = one.getValue("nextOffset").jsonPrimitive.int
            val two = output(restarted, id, next, 2000)
            val end = two.getValue("nextOffset").jsonPrimitive.int
            assertEquals(text.substring(0, text.offsetByCodePoints(0, next)), one.getValue("text").jsonPrimitive.content)
            assertEquals(text.substring(text.offsetByCodePoints(0, next), text.offsetByCodePoints(0, end)),
                two.getValue("text").jsonPrimitive.content)
            assertTrue(one.toString().toByteArray().size <= 8192)
            file.delete()
            assertNotNull(output(restarted, id)["error"])
        } finally { root.deleteRecursively() }
    }

    @Test fun `other assistant conversation and hidden branch cannot read prior references`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val chat = Uuid.random(); val assistant = Uuid.random()
        try {
            val file = File(root, "secret.txt").apply { writeText("scope secret") }
            val other = File(root, "other.txt").apply { writeText("other") }
            val original = source(file)
            val context = DeferredAttachmentContext(root, chat, assistant, true, false)
            val id = ref(context, listOf(original))
            val otherChat = DeferredAttachmentContext(root, Uuid.random(), assistant, true, false)
            otherChat.updateSelectedHistory(listOf(original))
            val otherAssistant = DeferredAttachmentContext(root, chat, Uuid.random(), true, false)
            otherAssistant.updateSelectedHistory(listOf(original))
            assertNotNull(output(otherChat, id)["error"])
            assertNotNull(output(otherAssistant, id)["error"])
            context.updateSelectedHistory(listOf(source(other)))
            assertNotNull(output(context, id)["error"])
            val external = kotlin.io.path.createTempFile().toFile()
            try {
                val projected = context.project(listOf(source(external)), listOf(source(external)))
                assertNull(idPattern.find(projected.single().toText()))
                assertNotNull(output(context, external.absolutePath)["error"])
            } finally { external.delete() }
        } finally { root.deleteRecursively() }
    }

    @Test fun `vision first request allows only bounded image and all future requests use reference`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val file = File(root, "photo.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val user = UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Image(file.toURI().toString())))
            val context = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), true, true)
            val first = context.project(listOf(user), listOf(user)).single()
            assertTrue(first.parts.any { it is UIMessagePart.Image && it.url.startsWith("file:///") })
            val id = idPattern.find(first.toText())!!.value
            val historical = listOf(user, UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("done"))))
            assertTrue(context.project(historical, historical).none { it.parts.any { p -> p is UIMessagePart.Image } })
            assertTrue(context.read(id, 0, 1).any { it is UIMessagePart.Image })
            val disabled = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), false, false)
            assertFalse(disabled.project(listOf(user), listOf(user)).single().parts.any { it is UIMessagePart.Image })
        } finally { root.deleteRecursively() }
    }

    @Test fun `fresh tool page reaches next request and older output becomes a paired receipt`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val file = File(root, "file.txt").apply { writeText("SENSITIVE_PAGE".repeat(300)) }
            val user = source(file)
            val context = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), true, false)
            val id = ref(context, listOf(user))
            val tool = UIMessagePart.Tool(toolCallId = "call_a", toolName = DeferredAttachmentContext.READ_TOOL,
                input = """{"id":"$id","offset":0,"limit":100}""", output = context.read(id, 0, 100))
            val assistant = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool))
            val active = listOf(user, assistant)
            val fresh = context.project(active, active).last().parts.single() as UIMessagePart.Tool
            assertEquals("call_a", fresh.toolCallId)
            assertTrue((fresh.output.first() as UIMessagePart.Text).text.contains("SENSITIVE_PAGE"))
            val answered = listOf(user, assistant.copy(parts = listOf(tool, UIMessagePart.Text("answer"))),
                UIMessage.user("next"))
            val old = context.project(answered, answered)[1].getTools().single()
            assertEquals("call_a", old.toolCallId)
            assertTrue(old.isExecuted)
            assertFalse((old.output.first() as UIMessagePart.Text).text.contains("SENSITIVE_PAGE"))
            assertTrue((tool.output.first() as UIMessagePart.Text).text.contains("SENSITIVE_PAGE"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `no tool mode only previews first plain text and never historical source`() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val file = File(root, "fallback.txt").apply { writeText("tiny preview") }
            val user = source(file)
            val context = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), false, false)
            val first = context.project(listOf(user), listOf(user)).single()
            assertTrue(first.toText().contains("tiny preview"))
            val older = listOf(user, UIMessage.user("continue"))
            assertFalse(context.project(older, older)[0].toText().contains("tiny preview"))
            assertFalse(context.exposesReader())
            val id = idPattern.find(first.toText())!!.value
            assertNotNull(output(context, id)["error"])
        } finally { root.deleteRecursively() }
    }
}
