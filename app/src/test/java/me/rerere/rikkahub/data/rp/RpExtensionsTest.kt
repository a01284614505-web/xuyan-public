package me.rerere.rikkahub.data.rp

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class RpExtensionsTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private val cfg = RpConfig(true, profile = RpProfile("旅人", "向导"))
    private val engine = RpExtensionEngine

    @Test fun selectiveDepthCaseAndPriority() {
        val book = WorldImporter.parse(obj("""{"scan_depth":2,"entries":[
            {"content":"low","constant":true},
            {"content":"WIN","priority":5,"keys":["A"],"case_sensitive":true,"selective":true,"secondary_keys":["港"]}
        ]}"""), "sample").book.copy(characterBudget = 3)
        fun select(vararg texts: String) = book.resolve(texts.map { UIMessage.user(it) }, cfg.profile, linkedSetOf()) { true }.single().second
        assertEquals("WIN", select("A", "港"))
        assertEquals("low", select("a", "港"))
        assertEquals("low", select("A", "B", "港"))
        assertEquals("low", select("A"))
    }

    @Test fun independentBookDoesNotSilentlyIgnoreUnsupportedStrategies() {
        val result = WorldImporter.parse(obj("""{"entries":{"0":{"key":["雨"],"content":"雨声","position":0,"disable":false},
            "1":{"content":"不能误发","constant":true,"probability":33,"vectorized":true}}}"""), "test")
        assertTrue(result.book.rows.single().before)
        assertEquals(1, result.skipped.size)
    }

    @Test fun requestKeepsOriginalAndSkipsCheckpoints() {
        val imported = RpExtensionImporter.fromSource(obj("""{"data":{"extensions":{"regex_scripts":[
            {"findRegex":"/(port)/gi","replaceString":"港$1","placement":[1],"promptOnly":true},
            {"findRegex":"/(?<=a)b/g","replaceString":"x","placement":[1]}
        ]}}}"""))
        assertEquals(1, imported.issues.size)
        assertEquals(1, imported.accepted.size)
        val config = cfg.copy(extensions = RpExtensions(rules = imported.accepted, rulesEnabled = true))
        val old = UIMessage.user("Port").copy(isContextCheckpoint = true)
        val msg = UIMessage.user("Port port")
        val result = RpAssembler.assemble(config, listOf(old, msg)).messages
        assertSame(old, result.single { it.id == old.id })
        assertEquals("港Port 港port", result.single { it.id == msg.id }.toText())
        assertEquals("Port port", msg.toText())
        assertEquals("Port", engine.view(config, "Port", true).text)
        assertSame(msg, RpAssembler.assemble(config.copy(enabled = false), listOf(msg)).messages.single())
    }

    @Test fun visualAndStatusWaitForCompletion() {
        val rule = RpRule("cloud", "雨", "雪")
        val config = cfg.copy(extensions = RpExtensions(statusEnabled = true, rulesEnabled = true, rules = listOf(rule)))
        val raw = "雨<status>灯塔</status>"
        assertEquals(raw, engine.view(config, raw, complete = false).text)
        val view = engine.view(config, raw)
        assertEquals("雪", view.text)
        assertEquals("灯塔", view.status)
        assertEquals("雪<status>", engine.view(config, "雨<status>").text)
        assertNull(engine.view(config, "<status><b>雨</b></status>").status)
        assertNull(engine.view(config.copy(enabled = false), raw).status)
    }

    @Test fun onlyManualRepliesRoundTrip() {
        val draft = RpExtensionImporter.replies(obj("""{"qrList":[{"label":"问候","message":"你好，{{char}}"},
            {"message":"/send text"},{"message":"no","executeOnStartup":true}]}"""))
        assertEquals(2, draft.issues.size)
        val active = cfg.copy(extensions = RpExtensions(repliesEnabled = true, replies = draft.accepted))
        assertEquals("你好，向导", engine.draft(Json.decodeFromString<RpConfig>(Json.encodeToString(active)), 0))
        assertNull(engine.draft(cfg, 0))
        assertEquals(RpExtensions(), Json.decodeFromString<RpConfig>("{}").extensions)
    }

    @Test fun limitsAndBadRulesPreserveText() {
        val config = cfg.copy(extensions = RpExtensions(rulesEnabled = true,
            rules = listOf(RpRule("broken", "[", ""), RpRule("expand", "a", "aa"))))
        val view = engine.view(config, "a".repeat(600))
        assertEquals("a".repeat(600), view.text)
        assertEquals(2, view.warnings.size)
        val long = "b".repeat(70000)
        assertEquals(long, engine.view(config, long).text)
    }

    @Test fun standaloneKeywordsSurviveCredentialFilter() {
        val raw = obj("""{"key":"secret","entries":{"0":{"uid":0,"key":["Port"],"keysecondary":[],
            "content":"lighthouse","selective":true,"caseSensitive":null,"disable":false,
            "position":0,"probability":100,"useProbability":true,"group":"","sticky":0,"api_key":"secret"}}}""")
        val clean = RpImporter.redact(raw).jsonObject
        assertFalse(clean.toString().contains("secret"))
        assertEquals(listOf("Port"), WorldImporter.parse(clean, "ST").book.rows.single().keys)
    }

    @Test fun cardWorldAndBranchStayIsolatedAfterRestore() {
        val bytes = checkNotNull(javaClass.getResource("/rp/station-world.json")).readBytes()
        val card = RpCardImporter.importCard(bytes)
        val parsed = WorldImporter.parse(checkNotNull(card.embeddedBook), "test")
        assertEquals(1, parsed.skipped.size)
        val config = cfg.withCard(card).copy(world = parsed.book, openingIndex = 1)
        val restored = Json.decodeFromString<RpConfig>(Json.encodeToString(config))
        val a = RpAssembler.assemble(restored, listOf(UIMessage.user(restored.openingMessage())))
        val b = RpAssembler.assemble(restored.copy(openingIndex = 0), listOf(UIMessage.user("你好")))
        assertTrue(a.messages.any { "旧书店" in it.toText() })
        assertFalse(b.messages.any { "旧书店" in it.toText() })
        assertFalse(a.messages.any { "寄存柜" in it.toText() || "栈桥" in it.toText() })
        assertTrue(a.messages.any { "银色徽章" in it.toText() })
        assertEquals(a.messages.size, a.sources.size)
    }

    @Test fun depthAndEditMatchOnlyDialogue() {
        val draft = RpExtensionImporter.rules(obj("""{"rules":[{"findRegex":"/cat/g","replaceString":"dog",
            "placement":[1],"minDepth":1,"maxDepth":1,"runOnEdit":true,"promptOnly":true,"markdownOnly":true}]}""")["rules"]!!.jsonArray)
        val config = cfg.copy(extensions = RpExtensions(rulesEnabled = true, rules = draft.accepted))
        val old = UIMessage.user("cat")
        val now = UIMessage.user("cat")
        val result = engine.request(config, listOf(old, UIMessage.user("cat").copy(isSynthetic = true), now), linkedSetOf())
        assertEquals(listOf("dog", "cat", "cat"), result.map { it.toText() })
        assertEquals("dog", engine.view(config, "cat", user = true, depth = 1, editing = true).text)
        assertEquals("cat", engine.view(config, "cat", user = true, depth = 0).text)
    }

    @Test fun choiceAdapterIsOptInAndNeverExecutesScripts() {
        val raw = "正文<small>方向 1️⃣ 东 2️⃣ 南 3️⃣ 西 4️⃣ 北 tips：请选择</small>"
        val c = cfg.copy(extensions = RpExtensions(choicesEnabled = true))
        val result = checkNotNull(engine.choices(c, raw))
        assertEquals("正文", result.text)
        assertEquals(listOf("东","南","西","北"), result.options)
        assertNull(engine.choices(cfg, raw))
        assertNull(engine.choices(c, raw, false))
        assertNull(engine.choices(c, raw.replace("西","<script>")))
        assertNull(engine.choices(c, raw.replace("北","/send hello")))
    }

    @Test fun macroScopeAndNonRecursiveHistory() {
        val msg = UIMessage.user("{{setvar::x::private}}")
        val warnings = linkedSetOf<String>()
        val m = RpMacros(listOf(msg), warnings)
        m.resolve("setvar::x::3")
        m.resolve("addvar::x::2")
        assertEquals("5", m.resolve("getvar::x"))
        assertEquals(msg.toText(), m.resolve("lastUserMessage"))
        assertEquals("5", m.resolve("getvar::x"))
        val second = RpMacros(listOf(msg), warnings)
        assertEquals("", second.resolve("getvar::x"))
        assertEquals(m.resolve("roll:1d4"), second.resolve("roll:1d4"))
        assertNull(second.resolve("roll::1d0"))
    }

    @Test fun depthOneStaysBeforeNewestTurn() {
        val preset = RpImporter.importPreset("""{"prompts":[{"identifier":"note","content":"{{setvar::text::test}}{{getvar::text}}","enabled":true,"injection_position":1,"injection_depth":1}]}""")
        val history = listOf(UIMessage.user("a"), UIMessage.user("b"))
        val result = RpAssembler.assemble(cfg.copy(preset = preset), history)
        assertEquals(listOf("a", "test", "b"), result.messages.map { it.toText() })
    }
}
