package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.pages.chat.renderStory
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.withRpDraft
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.bettertext.markdown.parseMarkdown
import me.rerere.bettertext.markdown.MarkdownBlock
import kotlin.uuid.Uuid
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

    private fun embedded(): RpPreset {
        val scripts = buildJsonArray {
            add(rule("/<note>([\\s\\S]*?)<\\/note>/s",
                "<style>.demo{color:#112233}</style><details class=\"demo\"><summary>More</summary><p>$1</p></details>"))
            add(rule("/<status>(.*?)\\|(.*?)\\|(.*?)\\|(.*?)\\|(.*?)\\|(.*?)\\|(.*?)\\|([\\s\\S]*?)<\\/status>/",
                "<div style=\"text-align:right\"><span>$1 $2 $3 $4 $5 $6 $7 $8</span></div>"))
            add(rule("unused","<div>off</div>",disabled=true))
            add(rule("dialogue","change",display=false,request=true))
            add(rule("danger","<script>alert(1)</script>"))
        }
        return RpImporter.importPreset(buildJsonObject {
            put("prompts",buildJsonArray {})
            put("extensions",buildJsonObject { put("regex_scripts",scripts) })
        }.toString())
    }

    @Test fun safeImportPreservesOptOutOrderAndRequestIsolation() = runBlocking {
        val preset = embedded()
        val source = preset.source
        val staged = RpExtensions().withPresetCards(source)
        val staticRules = staged.rules.filterNot { it.browserOnly }
        assertEquals(3, staticRules.size)
        assertEquals(listOf(true,true,false), staticRules.map { it.enabled })
        val browser = staged.rules.single { it.browserOnly }
        assertEquals("danger", browser.expression)
        assertEquals("<script>alert(1)</script>", browser.replacement)
        assertTrue(browser.enabled && browser.display && browser.autoVisualSource == "preset")
        assertEquals(staticRules + browser, staged.rules)
        assertEquals(listOf("<note>", "<status>", "unused"), staticRules.map { it.expression.substringBefore("(") })
        assertTrue(staged.rules.all { it.staticHtml && !it.request })
        assertTrue(staged.rulesEnabled && !staged.interactiveHtml && !staged.choicesEnabled)
        assertNull(staged.tavernPagePresetConversation)
        val cfg = RpConfig(enabled=true, preset=preset, extensions=staged)
        assertFalse(TavernPageReader.hasUnreviewedBrowserTemplates(cfg))
        assertTrue(TavernPageReader.hasUnreviewedBrowserTemplates(cfg.copy(extensions=staged.copy(rules=staticRules))))
        val active = cfg.copy(extensions=staged.copy(interactiveHtml=true))
        val raw = "dialogue danger"
        val message = UIMessage.assistant(raw)
        assertEquals(raw, RpExtensionEngine.viewCompatible(cfg, raw).text)
        assertEquals("dialogue 〔本楼层互动页面〕", RpExtensionEngine.viewCompatible(active, raw).text)
        for (config in listOf(cfg, active)) {
            assertEquals(raw, RpExtensionEngine.request(config, listOf(message), linkedSetOf()).single().toText())
        }
        val row = active.tavernHistory(listOf(message)).messages.single()
        val page = TavernPageReader.discover(active, row).pages.single()
        assertTrue(page.html.contains(browser.replacement))
        assertNotNull(page.reviewedSource)
        val disabled = active.extensions.copy(rules=staticRules + browser.copy(enabled=false)).withPresetCards(source)
        assertTrue(TavernPageReader.discover(active.copy(extensions=disabled), row).pages.isEmpty())
        val off = staged.copy(rulesEnabled=false, visualRulesEnabled=false,
            rules=staged.rules.map { it.copy(enabled=false) })
        assertEquals(off, off.withPresetCards(source))
        val old = RpExtensions(rules=listOf(RpRule("old","hello","existing",request=true)),rulesEnabled=false)
        val merged = old.withPresetCards(source)
        assertEquals(old.rules.first(),merged.rules.first())
        assertFalse(merged.rulesEnabled)
        assertEquals(old.rules + staged.rules, merged.rules)
    }

    @Test fun completedChatMatchesPreviewAcrossChunksAndKeepsModelInput() = runBlocking {
        val preset = embedded()
        val config = RpConfig(enabled=true, preset=preset,
            extensions=RpExtensions(statusEnabled=true).withPresetCards(preset.source))
        val story = "dialogue".repeat(1800) + "TAIL"
        val status = "<status>A|B|C|D|E|F|G|H</status>"
        val raw = "<note>$story</note>\n$status"
        val message = UIMessage.assistant(raw).copy(parts=listOf(
            UIMessagePart.Text("<no"), UIMessagePart.Text("te>$story</note>\n<sta"),
            UIMessagePart.Text(status.drop(4))))
        assertEquals(raw, RpExtensionEngine.viewCompatible(config, raw, complete=false).text)
        val preview = RpExtensionEngine.viewCompatible(config, raw)
        val rendered = checkNotNull(renderStory(config, message, 0))
        val text = (rendered.parts.single() as UIMessagePart.Text).text
        assertEquals(preview.text, text)
        assertTrue(rendered.status.isEmpty())
        val blocks = cards(text)
        assertEquals(2, blocks.size)
        assertTrue(blocks[0].contains("<details") && blocks[0].contains("<summary>More</summary>"))
        assertTrue(blocks[0].contains("#112233") && blocks[0].contains(story))
        assertTrue(blocks[1].contains("text-align:right") && blocks[1].contains("A B C D E F G H"))
        assertEquals(1, cards(RpExtensionEngine.viewCompatible(config, raw.drop(1)).text).size)
        val fallback = RpExtensionEngine.viewCompatible(config.copy(extensions=config.extensions.copy(
            visualRulesEnabled=false)),raw)
        assertEquals("A|B|C|D|E|F|G|H", fallback.status)
        val outbound = RpExtensionEngine.request(config, listOf(message), linkedSetOf())
        assertSame(message, outbound.single())
        assertEquals(3, message.parts.size)
        assertEquals(raw, message.parts.joinToString("") { (it as UIMessagePart.Text).text })
    }

    @Test fun renderedCardsNeverEnterResponsesOrDisplaceWorldAndProfile() = runBlocking {
        val source = embedded().source
        val preset = RpImporter.importPreset("""{"prompts":[
            {"identifier":"charDescription","enabled":true,"marker":true},
            {"identifier":"style","enabled":true,"content":"STYLE"},
            {"identifier":"chatHistory","enabled":true,"marker":true},
            {"identifier":"plot","enabled":true,"content":"PLOT","injection_position":1,"injection_depth":0}
        ]}""")
        val config = RpConfig(enabled=true, preset=preset, profile=RpProfile(character="C", description="PROFILE"),
            world=RpWorld("fixture", listOf(
                WorldRow("before","WORLD",listOf("ping"),false,true,true),
                WorldRow("off","DISABLED",emptyList(),true,false,true))),
            extensions=RpExtensions().withPresetCards(source))
        val history = listOf(UIMessage.user("ping"), UIMessage.assistant("<note>PLAIN</note>"))
        val displayed = checkNotNull(renderStory(config, history.last(), 0))
        assertEquals(1, cards((displayed.parts.single() as UIMessagePart.Text).text).size)
        val report = assembleRpRequest(config, history)
        val sent = java.util.concurrent.atomic.AtomicReference<String>()
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = okio.Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            sent.set(buffer.readUtf8())
            throw java.io.IOException("local test")
        }.build()
        try {
            me.rerere.ai.provider.providers.openai.OpenAIProvider(client).generateText(
                me.rerere.ai.provider.ProviderSetting.OpenAI(apiKey="fixture",useResponseApi=true),
                report.messages,
                me.rerere.ai.provider.TextGenerationParams(model=me.rerere.ai.provider.Model(
                    modelId="fixture",displayName="fixture")))
        } catch (_: java.io.IOException) { /* captured before transport */ }
        val body = Json.parseToJsonElement(checkNotNull(sent.get())).jsonObject
        for (marker in listOf("WORLD","PROFILE","STYLE","PLOT","PLAIN","ping")) {
            assertEquals(1, body.toString().split(marker).size - 1)
        }
        assertFalse(body.toString().contains("DISABLED"))
        assertFalse(body.toString().contains("rp-static-html"))
        assertTrue(body.getValue("input").toString().contains("<note>PLAIN</note>"))
    }

    @Test fun reviewedReplacementPersistsThroughBothConversationPathsAndMarkdown() = runBlocking {
        val preset = embedded()
        val previous = RpConfig(enabled=true, preset=preset, extensions=RpExtensions(visualRulesEnabled=false))
        val reviewed = previous.extensions.replaceReviewedRules(RpExtensionImporter.fromSource(preset.source))
        val draft = previous.copy(extensions=reviewed)
        val raw = "<note>FIRST\nLAST</note>\n<status>A|B|C|D|E|F|G|H</status>"
        val message = UIMessage.assistant(raw)
        for (fresh in listOf(true,false)) {
            val initial = Conversation(assistantId=Uuid.random(),messageNodes=emptyList(),newConversation=fresh,
                config=ConversationConfig(rp=if (fresh) RpConfig() else previous))
            val current = if (fresh) initial else initial.updateCurrentMessages(listOf(message))
            val safe = draft.tavernMigrate(current.config?.rp, current.currentMessages)
            val saved = current.withRpDraft(safe, emptyList())
            val restored = JsonInstant.decodeFromString<ConversationConfig>(
                JsonInstant.encodeToString(checkNotNull(saved.config))).rp
            assertEquals(reviewed.rules,restored.extensions.rules)
            assertTrue(restored.enabled && restored.extensions.rulesEnabled && restored.extensions.visualRulesEnabled)
            assertFalse(restored.extensions.rules[2].enabled)
            val output = checkNotNull(renderStory(restored,message,0))
            val markdown = (output.parts.single() as UIMessagePart.Text).text
            val blocks = parseMarkdown(markdown).blocks.filterIsInstance<MarkdownBlock.CodeBlock>()
            assertEquals(2,blocks.size)
            val html = blocks.map {
                assertTrue(it.closed)
                assertEquals(RpStaticBeauty.LANGUAGE,it.language)
                RpStaticBeauty.document(RpStaticBeauty.decode(it.code),"#111111","#ffffff",false)
            }
            assertTrue(html[0].contains("<summary>More</summary>") && html[0].contains("LAST"))
            assertTrue(html[1].contains("text-align:right") && html[1].contains("A B C D E F G H"))
        }
    }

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

    @Test fun mobileStaticCardRetainsSafePaletteAndEmbeddedRasterWithoutNetwork(){
        val png="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jfZkAAAAASUVORK5CYII="
        assertTrue(RpStaticBeauty.isAllowedInlineRaster(png))
        val safe=RpStaticBeauty.sanitize("<style>:root{--accent:#ab45cd}.badge{color:var(--accent);display:grid;grid-template-areas:'icon title';aspect-ratio:1/1}</style>"+
            "<div class='badge'><img src='$png' alt='portrait'><img src='https://bad.invalid/x' alt='remote'><img src='data:image/svg+xml;base64,PHN2Zz4=' alt='svg'></div>")
        assertTrue(safe.contains("--accent:#ab45cd"))
        assertTrue(safe.contains("color:var(--accent)"))
        assertTrue(safe.contains("aspect-ratio:1/1"))
        assertTrue(safe.contains(png))
        assertTrue(safe.contains("remote · 图片未加载"))
        assertFalse(safe.contains("bad.invalid"))
        assertFalse(safe.contains("image/svg"))
        assertEquals(RpReadableMarkup.ImageSource.InlineRaster(png),RpReadableMarkup.imageSource(png))
        val broken=java.util.Base64.getDecoder().decode(png.substringAfter(","))
        broken[16]=0x7f.toByte()
        assertFalse(RpStaticBeauty.isAllowedInlineRaster("data:image/png;base64,"+java.util.Base64.getEncoder().encodeToString(broken)))
        val doc=RpStaticBeauty.document(safe,"#ffffff","#111111",true)
        assertTrue(doc.contains("img-src data:"))
        assertFalse(doc.contains("img-src *"))
        assertFalse(doc.contains("https://bad.invalid"))
    }
}
