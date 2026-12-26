package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class RpStaticBeautyTest {
    private fun rule(find: String, replace: String, display: Boolean = true, request: Boolean = false,
        disabled: Boolean = false, trim: List<String> = emptyList(), target: Int = 2): JsonObject = buildJsonObject {
        put("findRegex",find)
        put("replaceString",replace)
        put("placement",buildJsonArray { add(target) })
        put("markdownOnly",display)
        put("promptOnly",request)
        put("disabled",disabled)
        put("trimStrings",JsonArray(trim.map(::JsonPrimitive)))
    }

    private fun config(vararg rules: JsonObject): RpConfig {
        val result=RpExtensionImporter.rules(JsonArray(rules.toList()))
        assertTrue(result.issues.toString(),result.issues.isEmpty())
        return RpConfig(enabled=true,extensions=RpExtensions(rulesEnabled=true,rules=result.accepted))
    }

    private fun cards(text: String) = Regex("~~~rp-static-html\\n([A-Za-z0-9+/=]+)\\n~~~")
        .findAll(text).map { RpStaticBeauty.decode(it.groupValues[1]) }.toList()

    @Test fun entireMessageCanBeWrappedOrRemovedButNotEmpty() {
        val c=config(rule("^([\\s\\S]*)$","<inputs>\n$1\n</inputs>",target=1),
            rule("^([\\s\\S]*)$","",display=false,request=true,target=1))
        assertEquals("<inputs>\nHello\n</inputs>",RpExtensionEngine.view(c,"Hello",user=true).text)
        assertEquals("",RpExtensionEngine.view(c,"",user=true).text)
        val source=UIMessage.user("Hello")
        val result=RpExtensionEngine.request(c,listOf(source),linkedSetOf())
        assertEquals("",result.single().toText())
        assertEquals("Hello",source.toText())
    }

    @Test fun styledCapturesAreIsolatedAndPlainStoryStaysMarkdown() {
        val c=config(
            rule("/<title>([\\s\\S]*?)<\\/title>/s",
                "<style>@import url('https://example.invalid/theme.css'); .title{color:#333;text-align:center;}</style>" +
                    "<div class='title' style='background:linear-gradient(90deg, transparent, #fff)'>$1</div>"),
            rule("/<memo>([\\s\\S]*?)<\\/memo>/s",
                "<details class='entry'><summary>Memo</summary><div style='white-space:pre-line'>$1</div></details>"),
            rule("/<status>(.*?)\\|(.*?)<\\/status>/s","<div style='display:flex;gap:6px'><span>$1</span><span>$2</span></div>"),
        )
        val raw="<title>Harbor</title>\n\nBody **plain**.\n\n<memo>Line A\n\nLine B</memo>\n<status>A|B</status>"
        val view=RpExtensionEngine.view(c,raw)
        val fragments=cards(view.text)
        assertEquals(3,fragments.size)
        assertTrue(view.text.contains("Body **plain**."))
        assertTrue(view.warnings.toString(),view.warnings.isEmpty())
        assertTrue(fragments[0].contains("Harbor"))
        assertTrue(fragments[0].contains("linear-gradient"))
        assertTrue(fragments[0].contains("text-align:center"))
        assertFalse(fragments[0].contains("example.invalid"))
        assertTrue(fragments[1].contains("<details"))
        assertTrue(fragments[1].contains("<summary>Memo</summary>"))
        assertTrue(fragments[1].contains("Line A\n\nLine B"))
        assertTrue(fragments[2].contains("display:flex"))
        val source=UIMessage.assistant(raw)
        assertEquals(raw,RpExtensionEngine.request(c,listOf(source),linkedSetOf()).single().toText())
        assertEquals(raw,source.toText())
        assertEquals(raw,RpExtensionEngine.view(c.copy(extensions=c.extensions.copy(visualRulesEnabled=false)),raw).text)
        assertEquals(raw,RpExtensionEngine.view(c,raw,complete=false).text)
    }

    @Test fun largeStaticReplacementAndDisabledRuleAreRetained() {
        val c=config(rule("/x/","<div>"+"z".repeat(1600)+"</div>"),
            rule("/y/","<div>inactive</div>",disabled=true))
        assertEquals(2,c.extensions.rules.size)
        assertEquals(1,c.extensions.rules.count { it.enabled })
        val view=RpExtensionEngine.view(c,"x y")
        assertEquals(1,cards(view.text).size)
        assertTrue(view.text.contains(" y"))
        assertFalse(view.text.contains("inactive"))
    }

    @Test fun dangerousHtmlDoesNotBecomeExecutable() {
        val result=RpExtensionImporter.rules(JsonArray(listOf(
            rule("/x/","<div onclick='doBad()'>x</div>"),
            rule("/x/","<script>doBad()</script>"),
            rule("/x/","<div>x</div>",request=true)
        )))
        assertEquals(0,result.accepted.size)
        assertEquals(3,result.issues.size)
        val fragment=RpStaticBeauty.sanitize(
            "<style>@import url('https://bad.invalid/x'); .ok{color:#abc;background:url(https://bad.invalid/y)}</style>"+
            "<div class='ok' onclick='bad()' style='display:flex;color:#abc;background-image:u\\72l(https://bad.invalid/z)'>"+
            "<img src='https://bad.invalid/i'><a href='https://bad.invalid/'>text</a><script>bad()</script></div>"
        )
        assertTrue(fragment.contains("color:#abc"))
        assertTrue(fragment.contains("display:flex"))
        assertTrue(fragment.contains("text"))
        assertFalse(fragment.contains("bad.invalid"))
        assertFalse(fragment.contains("onclick"))
        assertFalse(fragment.contains("<script"))
        assertFalse(fragment.contains("href="))
        val document=RpStaticBeauty.document(fragment,"#eeeeee","#111111",true)
        assertTrue(document.contains("script-src 'none'"))
        assertTrue(document.contains("connect-src 'none'"))
        assertFalse(document.contains("bad.invalid"))
    }

    @Test fun captureEscapingAndCssBoundaryProtection() {
        val c=config(rule("/<note>([\\s\\S]*?)<\\/note>/s","<div>$1</div>"))
        val view=RpExtensionEngine.view(c,"<note><img src='https://bad.invalid/x'>good</note>")
        val fragment=cards(view.text).single()
        assertFalse(fragment.contains("<img"))
        assertTrue(fragment.contains("&lt;img"))
        assertTrue(fragment.contains("good"))
        val c2=config(rule("/<level>(.*?)<\\/level>/s","<div style='width:$1%'>Meter</div>"))
        assertTrue(cards(RpExtensionEngine.view(c2,"<level>45</level>").text).single().contains("width:45%"))
        val unsafe="<level>45;display:none</level>"
        val blocked=RpExtensionEngine.view(c2,unsafe)
        assertEquals(unsafe,blocked.text)
        assertTrue(blocked.warnings.isNotEmpty())
    }

    @Test fun trimsAndMatchMacroAreDisplayOnly() {
        val c=config(rule("/<x>(.*?)<\\/x>/","<div>{{match}}/$1</div>",trim=listOf("remove")))
        val fragment=cards(RpExtensionEngine.view(c,"<x>removeHello</x>").text).single()
        assertTrue(fragment.contains("&lt;x&gt;Hello&lt;/x&gt;/Hello"))
    }

    @Test fun namedGroupsAndEscapedRoleMacrosAreSafe() {
        val named = rule("/{{char}}: (?<word>[^ ]+)/", "<div>{{user}} · $<word></div>") +
            ("substituteRegex" to JsonPrimitive(2))
        val cfg = config(JsonObject(named)).copy(profile = RpProfile(user = "Reader", character = "A+B"))
        assertTrue(cards(RpExtensionEngine.view(cfg, "A+B: hi").text).single().contains("Reader · hi"))
        assertEquals("AAAB: hi", RpExtensionEngine.view(cfg, "AAAB: hi").text)
        val plain = config(rule("/(?<letter>a)/", "$<letter>$2"))
        assertEquals("a", RpExtensionEngine.view(plain, "a").text)
    }

    @Test fun staticBlockCountLimitFallsBackToOriginal() {
        val c=config(rule("/x/g","<span>x</span>"))
        val raw="x".repeat(13)
        val view=RpExtensionEngine.view(c,raw)
        assertEquals(raw,view.text)
        assertTrue(view.warnings.isNotEmpty())
    }


    @Test fun ordinaryDirectMarkupAndSvgStaySeparateFromMarkdown() {
        val fence = "~~~html\n<div>code sample</div>\n~~~"
        val raw = "Before **Markdown**.\n\n<div style='display:flex'><span>HTML</span></div>\n\n"+
            fence+"\n\n<svg viewBox='0 0 100 50'><rect x='2' y='3' width='30' height='20' fill='#aabbcc'/>"+
            "<path d='M 0 0 L 20 20' stroke='red'/><foreignObject><div>unsafe</div></foreignObject>"+
            "<script>bad()</script><image href='https://bad.invalid/image'/></svg>\n\nAfter."
        val displayed = RpStaticBeauty.directMarkdown(raw)
        val fragments = cards(displayed)
        assertEquals(2,fragments.size)
        assertTrue(fragments[0].contains("HTML"))
        assertTrue(fragments[0].contains("display:flex"))
        assertTrue(fragments[1].contains("<svg"))
        assertTrue(fragments[1].contains("<rect"))
        assertTrue(fragments[1].contains("viewBox",ignoreCase=true))
        assertTrue(fragments[1].contains("M 0 0 L 20 20"))
        assertFalse(fragments[1].contains("bad.invalid"))
        assertFalse(fragments[1].contains("foreignObject",ignoreCase=true))
        assertFalse(fragments[1].contains("<script"))
        assertTrue(displayed.contains(fence))
        assertTrue(displayed.contains("Before **Markdown**."))
        assertTrue(displayed.contains("After."))
        assertFalse(RpConfig().extensions.directMarkup)
    }

    @Test fun advancedLookaheadAndBackreferenceRespectReplacementOrder() = runBlocking {
        val cfg=config(rule("/<x>([\\s\\S]*?)(?=END)/","<div>$1</div>"),
            rule("/END/"," done"),rule("/(a)\\1/","single"))
        val viewed=RpExtensionEngine.viewCompatible(cfg,"<x>bodyEND aa")
        assertTrue(viewed.warnings.toString(),viewed.warnings.isEmpty())
        assertTrue(cards(viewed.text).single().contains("body"))
        assertTrue(viewed.text.contains(" done single"))
    }

    @Test fun boundedAdvancedRegexFallsBackIfUnproductive() = runBlocking {
        val cfg=config(rule("/(?=a)/","b"))
        val raw="a"
        val viewed=RpExtensionEngine.viewCompatible(cfg,raw)
        assertEquals(raw,viewed.text)
        assertTrue(viewed.warnings.isNotEmpty())
        val slow=config(rule("/^(a+)+\\1$/","x"))
        val long="a".repeat(5000)+"!"
        val result=RpExtensionEngine.viewCompatible(slow,long)
        assertEquals(long,result.text)
    }
    @Test fun oldConfigurationDefaultsAndSerializationPreserveRuleSwitches() {
        val c=config(rule("/x/","<div>enabled</div>"),rule("/y/","<div>disabled</div>",disabled=true))
        val restored=Json.decodeFromString<RpConfig>(Json.encodeToString(RpConfig.serializer(),c))
        assertEquals(c,restored)
        assertTrue(Json.decodeFromString<RpConfig>("{}").extensions.visualRulesEnabled)
        assertFalse(restored.extensions.rules[1].enabled)
    }
}
