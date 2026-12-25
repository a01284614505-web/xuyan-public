package me.rerere.rikkahub.data.rp

import org.junit.Assert.*
import org.junit.Test

class StActionTest {
    @Test fun sendAsKeepsExplicitSpeaker() {
        assertEquals(StAction.Send("Story Guide: go", true),
            parseStAction("/sendas name=\"Story Guide\" compact=true go"))
        assertEquals(StAction.Send("向前"), parseStAction("/send 向前"))
        assertEquals(StAction.Draft("向前"), parseStAction("/setinput 向前"))
        assertEquals(StAction.Trigger, parseStAction("/trigger"))
    }

    @Test fun noCommandsOrPipelines() {
        listOf("/send go|/trigger", "/send /run", "/sendas name=a", "/trigger now",
            "/send " + "x".repeat(4096)).forEach { assertNull(parseStAction(it)) }
    }

    @Test fun optionalInputTemplateAndTrailingContent() {
        val scripts = kotlinx.serialization.json.Json.parseToJsonElement("""
            [{"findRegex":"<small>1️⃣2️⃣3️⃣4️⃣tips","replaceString":"option-btn /setinput hello",
              "placement":[2],"markdownOnly":true}]
        """) as kotlinx.serialization.json.JsonArray
        val rule = RpExtensionImporter.rules(scripts).accepted.single()
        assertTrue(rule.choiceDraft)
        val config = RpConfig(enabled = true, extensions = RpExtensions(
            rulesEnabled = true, choicesEnabled = true, rules = listOf(rule)))
        val raw = "前<small>方向 1️⃣ 东 2️⃣ 南 3️⃣ 西 4️⃣ 北 tips：选</small>后"
        assertEquals("前后", RpExtensionEngine.choices(config, raw)?.text)
    }

    @Test fun bindingsDoNotCrossSessionsOrExecuteMacros() {
        val warnings = linkedSetOf<String>()
        val first = RpMacros(emptyList(), warnings, mapOf("story.note" to "{{char}}"))
        assertEquals("{{char}}", first.resolve("xbgetvar::story.note"))
        assertNull(RpMacros(emptyList(), warnings).resolve("xbgetvar::story.note"))
        assertTrue(warnings.isNotEmpty())
    }
}
