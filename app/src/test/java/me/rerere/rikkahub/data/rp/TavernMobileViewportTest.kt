package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class TavernMobileViewportTest {
    private val session="12345678-1234-1234-1234-123456789abc"
    private fun layout(height: Int=180, up:Boolean=false,down:Boolean=false,control:Boolean=false)=
        TavernBrowserMessage.Layout(height,up,down,control)

    @Test fun shortPagesShrinkAndLongPagesStayWithinActualMobileWindow() {
        assertEquals(80,TavernMobileViewport.height(640f,80,false))
        assertEquals(397,TavernMobileViewport.height(640f,100000,false))
        assertEquals(550,TavernMobileViewport.height(640f,100000,true))
        assertEquals(48,TavernMobileViewport.height(200f,1,false))
        assertEquals(280,TavernMobileViewport.height(Float.NaN,null,false))
        for(width in listOf(341,411,600)){
            val prepared=TavernBrowserPlanner.prepare(TavernPage("mobile-$width",
                "<meta name='viewport' content='width=980,user-scalable=no'><div style='width:100%'><button>Read</button></div>"),
                emptyList(),emptyList(),false,emptySet())
            val doc=org.jsoup.Jsoup.parse(prepared.html)
            assertEquals("width=device-width,initial-scale=1",doc.select("meta[name=viewport]").single().attr("content"))
            assertTrue(prepared.html.contains("xuyan-mobile-defaults"))
        }
    }

    @Test fun verticalEdgeHandoffAndLongPressNeverAuthorizeMutation(){
        val none:(Int)->Boolean={false}
        assertFalse(TavernMobileViewport.keepTouchInPage(1f,-20f,-5f,8f,layout(),none))
        assertTrue(TavernMobileViewport.keepTouchInPage(1f,-20f,-5f,8f,layout(down=true),none))
        assertFalse(TavernMobileViewport.keepTouchInPage(1f,20f,5f,8f,layout(down=true),none))
        assertTrue(TavernMobileViewport.keepTouchInPage(1f,20f,5f,8f,layout(up=true),none))
        assertTrue(TavernMobileViewport.keepTouchInPage(30f,10f,-5f,8f,layout(),none))
        assertTrue(TavernMobileViewport.keepTouchInPage(1f,20f,5f,8f,layout(control=true),none))
        assertTrue(TavernMobileViewport.keepTouchInPage(1f,20f,5f,8f,null,none))
        val url="https://xuyan-tavern.invalid/test/frame.html"
        assertTrue(TavernMobileViewport.isLocalFrameNavigation("$url#section",url))
        assertTrue(TavernMobileViewport.isLocalFrameNavigation(url,url))
        assertFalse(TavernMobileViewport.isLocalFrameNavigation("$url?data=1",url))
        assertFalse(TavernMobileViewport.isLocalFrameNavigation("$url/../../outside",url))
        assertFalse(TavernMobileViewport.isLocalFrameNavigation("https://other.invalid/#section",url))
        assertTrue(TavernMobileViewport.tapEligible(false,100,1f,2f,8f))
        assertFalse(TavernMobileViewport.tapEligible(false,501,1f,2f,8f))
        assertFalse(TavernMobileViewport.tapEligible(true,100,1f,2f,8f))
        assertFalse(TavernMobileViewport.tapEligible(false,100,1f,10f,8f))
    }

    @Test fun boundedLayoutProtocolNeverArmsOrConsumesProposalTicket(){
        val base=buildJsonObject{
            put("v",1);put("session",session);put("kind","layout")
            put("height",180);put("up",false);put("down",true);put("control",false)
        }
        val gate=TavernBrowserGestureGate(2500)
        repeat(1000){assertEquals(layout(down=true),TavernBrowserProtocol.parse(base.toString(),session,false))}
        assertFalse(gate.accept(1,100))
        gate.arm(200)
        assertTrue(TavernBrowserProtocol.parse(base.toString(),session,true) is TavernBrowserMessage.Layout)
        assertTrue(gate.accept(1,300))
        repeat(100){TavernBrowserProtocol.parse(base.toString(),session,true)}
        assertFalse(gate.accept(2,400))
        gate.clear()
        assertFalse(gate.accept(2,401))
        gate.arm(402)
        assertTrue(gate.accept(2,403))
        for(bad in listOf(JsonObject(base+("height" to JsonPrimitive(100001))),
            JsonObject(base+("height" to JsonPrimitive("180"))),
            JsonObject(base+("control" to JsonPrimitive("false"))),
            JsonObject(base+("seq" to JsonPrimitive(1))),
            JsonObject(base+("session" to JsonPrimitive("other"))))){
            assertNull(TavernBrowserProtocol.parse(bad.toString(),session,true))
        }
    }

    @Test fun historicalFloorIsBoundToSelectedPrefixNotFutureState(){
        val cfg=RpConfig(enabled=true)
        val first=UIMessage.assistant("historical text")
        val middle=UIMessage.user("later user")
        val last=UIMessage.assistant("later assistant secret")
        val history=listOf(first,middle,last)
        val floor=TavernPageReader.floor(cfg,history,first.id.toString())!!
        assertEquals(2,floor.depth)
        assertEquals(listOf(first),floor.history)
        val data=TavernPageReader.browserData(cfg,floor.history,false)
        assertEquals("historical text",data["message"]!!.jsonPrimitive.content)
        assertFalse(data.toString().contains("later"))
        assertNull(data["preset"])
        assertNull(TavernPageReader.floor(cfg,history,"deleted"))
    }

    @Test fun onlyExplicitHtmlIslandsCanOwnNarrative() {
        val first = "<section><button>One</button></section>"
        val second = "<div><button>Two</button></div> <script>start()</script>"
        assertEquals(listOf(first, second), TavernPageReader.rawIslands("序言🙂$first 中间 $second 尾声"))
        assertEquals(listOf(first), TavernPageReader.rawIslands("<div>未闭合 $first 尾声"))
        val document = "<html><body>标题$first</body></html>"
        assertEquals(listOf(document), TavernPageReader.rawIslands(document))
    }

    @Test(timeout=20000) fun rawMarkupOutsideCodeAndReviewedManualRuleLongFloor()=runBlocking{
        val raw="Narrative before\n~~~javascript\nconst demo='<script>bad()</script>'\n~~~\n`<button>example</button>`\n"+
            "<details><summary>Local</summary><button onclick='triggerSlash(\"/setinput yes\")'>Yes</button></details>\nNarrative after"
        val cfg=RpConfig(enabled=true)
        val found=TavernPageReader.discover(cfg,cfg.tavernHistory(listOf(UIMessage.assistant(raw))).messages.single())
        assertEquals(found.issues.toString(),1,found.pages.size)
        assertTrue(found.pages.single().html.contains("Local"))
        assertFalse(found.pages.single().html.contains("Narrative"))
        assertFalse(found.pages.single().html.contains("bad()"))
        assertFalse(found.pages.single().html.contains("example"))
        val rule=RpRule(name="manual",expression="MARKER:([^\\n]*)",replacement="<div>$1</div><button>Continue</button><script>document.body.dataset.ready='yes'</script>",
            staticHtml=true,display=true,request=false,browserOnly=true)
        val configured=cfg.copy(extensions=RpExtensions(rulesEnabled=true,visualRulesEnabled=true,rules=listOf(rule)))
        val long="ordinary ".repeat(9000)+"\nMARKER:normal"
        val page=TavernPageReader.discover(configured,configured.tavernHistory(listOf(UIMessage.assistant(long))).messages.single()).pages.single()
        assertTrue(page.html.contains("normal"))
        assertNotNull(page.reviewedSource)
        assertFalse(page.html.contains("ordinary"))
        val suspicious=TavernPageReader.discover(configured,configured.tavernHistory(listOf(UIMessage.assistant("MARKER:{{dynamicCode}}"))).messages.single()).pages.single()
        assertNotEquals(page.sourceKey(),suspicious.sourceKey())
        assertNull(suspicious.reviewedSource)
    }

    @Test(timeout=20000) fun explicitlyReviewedActiveOnlyRuleCanBecomeInteractivePage()=runBlocking{
        val item=buildJsonObject{
            put("scriptName","button-only");put("findRegex","marker");
            put("replaceString","<button onclick=\"triggerSlash('/setinput go')\">Go</button>")
            put("placement",buildJsonArray{add(2)});put("markdownOnly",true)
        }
        assertTrue(RpExtensionImporter.rules(JsonArray(listOf(item))).accepted.isEmpty())
        val imported=RpExtensionImporter.rules(JsonArray(listOf(item)),readOnlyProjection=true)
        assertTrue(imported.issues.toString(),imported.accepted.single().browserOnly)
        val cfg=RpConfig(enabled=true,extensions=RpExtensions(rulesEnabled=true,visualRulesEnabled=true,rules=imported.accepted))
        val page=TavernPageReader.discover(cfg,cfg.tavernHistory(listOf(UIMessage.assistant("marker"))).messages.single()).pages.single()
        assertTrue(page.html.contains("<button"))
        assertFalse(imported.accepted.single().request)
    }
}
