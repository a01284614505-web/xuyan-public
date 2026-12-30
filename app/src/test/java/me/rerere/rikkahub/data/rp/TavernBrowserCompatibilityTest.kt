package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class TavernBrowserCompatibilityTest {
    private val token = "12345678-1234-1234-1234-123456789abc"
    private fun proposal(vararg entries: Pair<String,JsonElement>) = JsonObject(
        mapOf("v" to JsonPrimitive(1),"session" to JsonPrimitive(token),"kind" to JsonPrimitive("proposal"),
            "seq" to JsonPrimitive(1)) + entries).toString()

    @Test fun realDomSourceKeepsInteractiveControlsAndPinsOnlyReviewedAssets() {
        val asset = TavernBrowserAsset(listOf("https://example.invalid/pinned.js"),"fixture","MIT",
            TavernAssetKind.CLASSIC,"window.fixture=1")
        val module = TavernBrowserAsset(listOf("local-module"),"module fixture","MIT",
            TavernAssetKind.MODULE,"export const value=3")
        val html = """<form><label>Value<input type='number' value='4' onchange='this.dataset.changed=1'></label>
            <select><option>One</option></select><textarea>text</textarea><button type='button'>Apply</button></form>
            <script src='https://example.invalid/pinned.js'></script>
            <script src='https://unreviewed.invalid/a.js'></script>
            <script type='module'>import {value} from 'local-module';document.querySelector('button').dataset.value=value</script>
            <iframe src='https://bad.invalid'></iframe><base href='https://bad.invalid/'><meta http-equiv='refresh' content='0;url=https://bad.invalid'>"""
        val plan=TavernBrowserPlanner.prepare(TavernPage("fixture",html),emptyList(),listOf(asset,module),false,emptySet())
        assertTrue(plan.html.contains("onchange="))
        assertTrue(plan.html.contains("<input"))
        assertTrue(plan.html.contains("<select"))
        assertTrue(plan.html.contains("<textarea"))
        assertTrue(plan.html.contains("<form"))
        assertTrue(plan.html.contains("importmap"))
        assertFalse(plan.html.contains("unreviewed.invalid"))
        assertFalse(plan.html.contains("<iframe"))
        assertFalse(plan.html.contains("<base"))
        assertFalse(plan.html.contains("http-equiv"))
        assertEquals(2,plan.included.size)
        assertTrue(plan.warnings.any{it.contains("unreviewed.invalid")})
        val resource=plan.frame(buildJsonObject{put("message","</script><script>inert</script>")},token,true,"/* bootstrap */")
        assertFalse(resource.getValue("frame.html").bytes.decodeToString().contains("<script>inert</script>"))
        assertEquals(setOf("frame.html","bootstrap.js")+plan.resources.keys,resource.keys)
    }

    @Test fun reviewedSourceAndModuleBindingChangesInvalidateTrustButInertTextDoesNot() {
        val template="<button onchange='handle()'>CAPTURE</button>"
        val a=TavernPage("A","<button onchange='handle()'>one</button>",template)
        val b=TavernPage("B","<button onchange='handle()'>two</button>",template)
        assertEquals(a.sourceKey(),b.sourceKey())
        val c=TavernPage("C",a.html,template.replace("handle()","other()"))
        assertNotEquals(a.sourceKey(),c.sourceKey())
        assertNotEquals(TavernPage("raw A",a.html).sourceKey(),TavernPage("raw B",b.html).sourceKey())
        val page=TavernPage("module","<script type='module'>import x from 'fixture'</script>")
        val m=TavernBrowserAsset(listOf("fixture"),"local","MIT",TavernAssetKind.MODULE,"export default 1")
        val p1=TavernBrowserPlanner.prepare(page,emptyList(),listOf(m),false,emptySet())
        val p2=TavernBrowserPlanner.prepare(page,emptyList(),listOf(
            TavernBrowserAsset(listOf("fixture"),"local","MIT",TavernAssetKind.MODULE,"export default 2")),false,emptySet())
        assertNotEquals(p1.hash,p2.hash)
    }

    @Test fun reviewedRelativeModuleAssetsRemainLocalAndCssCanPreload() {
        val a=TavernBrowserAsset(listOf("./main.mjs"),"main","MIT",TavernAssetKind.MODULE,"import './helper.mjs';export default 1")
        val b=TavernBrowserAsset(listOf("./helper.mjs"),"helper","MIT",TavernAssetKind.MODULE,"export const helper=2")
        val css=TavernBrowserAsset(listOf("./theme.css"),"theme","MIT",TavernAssetKind.CSS,"button { color: red; }")
        val page=TavernPage("local","<script type='module' src='./main.mjs'></script><button>Apply</button>")
        val plan=TavernBrowserPlanner.prepare(page,emptyList(),listOf(a,b,css),false,setOf("./theme.css"))
        assertTrue(plan.resources.containsKey("assets/main.mjs"))
        assertTrue(plan.resources.containsKey("assets/helper.mjs"))
        assertTrue(plan.resources.containsKey("assets/theme.css"))
        assertTrue(plan.html.contains("./assets/theme.css"))
    }

    @Test fun browserProtocolRejectsUnknownOversizedNestedAndWrongSessionMessages() {
        val draft=proposal("draft" to JsonPrimitive("Safe draft"))
        assertTrue(TavernBrowserProtocol.parse(draft,token,false) is TavernBrowserMessage.Proposal)
        assertNull(TavernBrowserProtocol.parse(draft,"wrong",true))
        assertNull(TavernBrowserProtocol.parse(proposal("tool" to JsonPrimitive("shell")),token,true))
        assertNull(TavernBrowserProtocol.parse(proposal("draft" to JsonPrimitive("/system command")),token,true))
        assertNull(TavernBrowserProtocol.parse(proposal("draft" to JsonPrimitive("x".repeat(262145))),token,true))
        val nested="[".repeat(60)+"0"+"]".repeat(60)
        assertNull(TavernBrowserProtocol.parse("""{"v":1,"session":"$token","kind":"proposal","seq":1,"mutation":{"chat":{"x":$nested}}}""",token,true))
        val fromTimer=proposal("send" to JsonPrimitive("/send proceed"))
        assertNull(TavernBrowserProtocol.parse(fromTimer,token,false))
        val mutation=proposal("mutation" to buildJsonObject{put("statData",buildJsonObject{put("hp",3)})})
        assertNull(TavernBrowserProtocol.parse(mutation,token,false))
        assertTrue(TavernBrowserProtocol.parse(mutation,token,true) is TavernBrowserMessage.Proposal)
    }

    @Test fun oneNativeGestureTicketCannotBeReplayedOrCreatedByJavascript() {
        val gate=TavernBrowserGestureGate(2500)
        assertFalse(gate.accept(1,100))
        gate.arm(200)
        assertFalse(gate.accept(1,2900))
        gate.arm(3000)
        assertTrue(gate.accept(1,3400))
        gate.arm(3500)
        assertFalse(gate.accept(2,3501))
        gate.clear()
        assertFalse(gate.accept(2,3502))
        gate.arm(4000)
        assertFalse(gate.accept(1,4100))
        assertTrue(gate.accept(2,4100))
    }

    @Test fun importedScriptExportIsDataOnlyAndNotAConfusedPreset() {
        val script="const imported='x';"+" ".repeat(2_250_000)
        val exported=buildJsonObject{put("type","script");put("script",script)}.toString()
        assertEquals(script,TavernBrowserAssets.decode(exported.encodeToByteArray(),"script.json",TavernAssetKind.CLASSIC))
        assertTrue(runCatching{TavernBrowserAssets.decode("""{"prompts":[],"script":"do not confuse"}""".encodeToByteArray(),"preset.json",TavernAssetKind.CLASSIC)}.isFailure)
        assertFalse(TavernBrowserAssets.validAlias("../../private.js"))
        assertFalse(TavernBrowserAssets.validAlias("file:///secret.js"))
        assertFalse(TavernBrowserAssets.validAlias("javascript:alert(1)"))
        assertTrue(TavernBrowserAssets.validAlias("./fixture.mjs"))
        assertTrue(TavernBrowserAssets.validAlias("https://example.invalid/pin.js"))
    }

    @Test fun fivePlainOpeningsDiscoverLargeReviewedStatusAndWizardWithoutCapturingCode() = runBlocking {
        val large = "~~~html\n<div>" + "x".repeat(123_500) +
            "</div><script>document.querySelector('button').addEventListener('click',()=>{document.querySelector('input').value=1})</script>" +
            (1..17).joinToString(""){"<button>Action $it</button>"} +
            (1..4).joinToString(""){"<input value='$it'>"}+
            "<select><option>one</option></select><select><option>two</option></select><textarea>state</textarea>\n~~~"
        val wizard = "~~~html\n<div>"+"w".repeat(36_000)+
            "</div><button onclick='Mvu.getMvuData()'>Apply</button><script>const state=Mvu.getMvuData();</script>\n~~~"
        fun rule(name:String, find:String,replace:String,visual:Boolean=true)= buildJsonObject{
            put("scriptName",name);put("findRegex",find);put("replaceString",replace)
            put("placement",buildJsonArray{add(2)});put("markdownOnly",visual);put("promptOnly",!visual)
        }
        val source=buildJsonObject{
            put("extensions",buildJsonObject{put("regex_scripts",buildJsonArray{
                add(rule("status","<badge-marker/>",large))
                add(rule("wizard","<setup-marker>[\\s\\S]*?</setup-marker>",wizard))
                add(rule("prompt cleanup","<setup-marker>[\\s\\S]*?</setup-marker>","",false))
            })})
        }
        val card=RpCharacterCard("v2",RpProfile("Reader","Fixture"),
            firstMessage="Hello {{user}} <badge-marker/> <setup-marker>Begin</setup-marker>",
            alternateGreetings=(1..4).map{"Greeting $it for {{user}} <badge-marker/>"},source=source)
        val config=RpConfig(enabled=true,profile=RpProfile("Reader","Fixture")).withCard(card)
        assertEquals(2,config.extensions.rules.count{it.browserOnly})
        assertTrue(config.extensions.rules.none{it.request})
        val active=config.copy(extensions=config.extensions.copy(interactiveHtml=true))
        for((index,opening) in active.openingMessages().withIndex()){
            assertTrue(opening.contains("Reader"))
            assertFalse(opening.contains("{{user}}"))
            val message=UIMessage.assistant(opening).copy(isRpOpening=true,isSynthetic=true)
            val row=active.tavernHistory(listOf(message)).messages.single()
            val found=TavernPageReader.discover(active,row)
            assertTrue(found.issues.toString(),found.issues.isEmpty())
            assertEquals(if(index==0)2 else 1,found.pages.size)
            assertTrue(found.pages.first().html.length>120000)
            assertTrue(found.pages.first().html.contains("<textarea>"))
            if(index==0)assertTrue(found.pages[1].html.contains("Mvu.getMvuData"))
            assertTrue(row.message.contains("<badge-marker/>"))
            assertFalse(row.message.contains("<script>"))
        }
        // Request filters stay explicit; separately reviewed cleanup affects requests only.
        val reviewed=RpExtensionImporter.fromSource(source,readOnlyProjection=true)
        assertEquals(3,reviewed.accepted.size)
        val explicit=active.copy(extensions=active.extensions.replaceReviewedRules(reviewed))
        val raw=UIMessage.assistant(active.openingMessages().first())
        val request=RpExtensionEngine.request(explicit,listOf(raw),mutableSetOf()).single()
        assertFalse(request.toText().contains("<setup-marker>"))
        assertTrue(raw.toText().contains("<setup-marker>"))
        assertFalse(request.toText().contains("<script>"))
    }

    @Test fun capturedMarkupIsInertAndTrustStaysWithReviewedTemplate() = runBlocking {
        val template="<section>$1</section><button onchange='getVariables()'>Apply</button><script>document.body.dataset.ready='yes';</script>"
        val source=buildJsonObject{put("extensions",buildJsonObject{put("regex_scripts",buildJsonArray{add(buildJsonObject{
            put("findRegex","^scene:(.*)$");put("replaceString",template);put("placement",buildJsonArray{add(2)});put("markdownOnly",true)
        })})})}
        val config=RpConfig(enabled=true).withCard(RpCharacterCard("v2",RpProfile(),source=source))
        fun row(text:String)=config.tavernHistory(listOf(UIMessage.assistant(text))).messages.single()
        val one=TavernPageReader.discover(config,row("scene:normal")).pages.single()
        val two=TavernPageReader.discover(config,row("scene:<img src=x onerror=evil()>")).pages.single()
        assertEquals(one.sourceKey(),two.sourceKey())
        assertTrue(two.html.contains("&lt;img"))
        assertFalse(two.html.contains("<img src=x"))
        // Unrelated, explicitly fenced HTML remains separately eligible; a raw
        // capture with an event attribute must never become its own page.
        val multilineSource = buildJsonObject {
            put("extensions", buildJsonObject {
                put("regex_scripts", buildJsonArray { add(buildJsonObject {
                    put("findRegex", "scene:([^\\n]*)")
                    put("replaceString", template)
                    put("placement", buildJsonArray { add(2) })
                    put("markdownOnly", true)
                }) })
            })
        }
        val mixed = RpConfig(enabled = true).withCard(RpCharacterCard("v2", RpProfile(), source = multilineSource))
        val mixedText = "scene:<img src=x onerror=evil()>\n~~~html\n<button onclick='getVariables()'>Independent</button>\n~~~"
        val mixedRow = mixed.tavernHistory(listOf(UIMessage.assistant(mixedText))).messages.single()
        val pages = TavernPageReader.discover(mixed, mixedRow)
        assertTrue(pages.issues.toString(), pages.issues.isEmpty())
        assertEquals(2, pages.pages.size)
        assertTrue(pages.pages.first().html.contains("&lt;img"))
        assertTrue(pages.pages.last().html.contains("Independent"))
        assertNull(pages.pages.last().reviewedSource)
    }
}
