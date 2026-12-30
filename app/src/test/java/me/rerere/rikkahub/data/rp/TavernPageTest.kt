package me.rerere.rikkahub.data.rp

import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test

class TavernPageTest {
    private val rp = RpConfig(enabled = true)
    private val story = listOf(UIMessage.assistant("opening"))

    @Test(timeout = 20000)
    fun cardReplacementKeepsCapturesInertAndClickStateLocal() = runBlocking {
        val card = RpCardImporter.importCard("""
            {"name":"Journey","extensions":{"regex_scripts":[{
              "findRegex":"/^scene:(.*)$/","placement":[2],"markdownOnly":true,
              "replaceString":"<section>$1</section><p id='count'></p><button>East</button><script>let n=0; document.querySelector('button').addEventListener('click',()=>{document.getElementById('count').textContent=++n;triggerSlash('/setinput East '+n)})</script>"
            }]}}
        """.trimIndent().encodeToByteArray())
        val config = rp.copy(card = card, extensions = RpExtensions().withPresetCards(card.source, "card"))
        val history = listOf(UIMessage.assistant("scene:<script>throw Error(1)</script>"))
        val found = TavernPageReader.discover(config, config.tavernHistory(history).messages.single())
        assertTrue(found.issues.toString(), found.issues.isEmpty())
        val input = TavernPageReader.input(found.pages.single(), config, history, false)
        assertFalse(input.getValue("source").jsonPrimitive.content.contains("throw Error"))
        repeat(2) {
            var step = 0
            runTavernPage(input) { frame ->
                assertEquals(listOf("East"), frame.choices)
                val html = RpStaticBeauty.decode(frame.encoded!!)
                assertFalse(html.contains("<script"))
                assertTrue(html.contains("throw Error"))
                assertEquals(if (step == 0) null else "East $step", frame.draft)
                if (step++ < 2) 0 else null
            }
            assertEquals(3, step)
        }
        assertTrue(config.extensions.tavernCheckpoints.isEmpty())
    }

    @Test(timeout = 20000)
    fun boundedChoicesAndReadyHandlers() = runBlocking {
        val seed = 207
        val random = Random(seed)
        val html = """
            ~~~html
            <div id="score"></div>
            <script>
            document.addEventListener('DOMContentLoaded',()=>{
              let score=0;
              const display=document.getElementById('score');
              display.textContent=score;
              for(const delta of [-1,1]){
                const b=document.createElement('button');
                b.textContent=delta;
                b.onclick=()=>{score+=delta;display.textContent=score;};
                document.body.appendChild(b);
              }
            });
            </script>
            ~~~
        """.trimIndent()
        val history = listOf(UIMessage.assistant(html))
        val page = TavernPageReader.discover(rp, rp.tavernHistory(history).messages.single()).pages.single()
        var expected = 0
        var step = 0
        runTavernPage(TavernPageReader.input(page, rp, history, false)) { frame ->
            val actual = org.jsoup.Jsoup.parse(RpStaticBeauty.decode(frame.encoded!!)).text()
            assertEquals("seed=$seed step=$step", expected.toString(), actual)
            assertEquals(listOf("-1", "1"), frame.choices)
            if (step++ == 24) null else random.nextInt(2).also { expected += if (it == 0) -1 else 1 }
        }
        assertEquals(25, step)
    }

    @Test(timeout = 20000)
    fun bookConsentAndSelectedBranchSurviveSnapshotRestore() = runBlocking {
        val script = RpTavernScript(id = "s", name = "s", content = "1", enabled = true)
        val world = RpWorld("file-path", listOf(WorldRow("entry", "book-only", emptyList(), true, true, true)))
        val base = rp.copy(world = world, extensions = RpExtensions(tavernScripts = listOf(script)))
        val state = TavernRuntimeState(variables = mapOf("chat" to buildJsonObject { put("route", "left") }))
        val saved = base.withTavernCheckpoint(base.tavernHistory(story), 1, state)
        val restored = Json.decodeFromString(RpConfig.serializer(), Json.encodeToString(RpConfig.serializer(), saved))
        val page = TavernPage("preview", """
            <p></p><script>
              document.querySelector('p').textContent=getVariables().route+' '+getChatWorldbookName('current');
            </script>
        """.trimIndent())
        val denied = TavernPageReader.input(page, restored, story, false)
        assertFalse(denied.toString().contains("book-only"))
        assertTrue(runCatching { runTavernPage(denied) { null } }.isFailure)
        val granted = TavernPageReader.input(page, restored, story, true)
        assertFalse(granted.toString().contains("file-path"))
        assertTrue(granted.toString().contains("book-only"))
        runTavernPage(granted) {
            assertTrue(RpStaticBeauty.decode(it.encoded!!).contains("left current"))
            null
        }
        val other = TavernPageReader.input(page, restored, listOf(UIMessage.assistant("other")), false)
        assertTrue(other.getValue("chat").jsonObject.isEmpty())
    }

    @Test(timeout = 20000)
    fun longPageReadsNativeFloorWithoutWritingIt() = runBlocking {
        val config = rp.copy(extensions = RpExtensions(mvu = RpMvuOptions(
            enabled = true, initialValues = buildJsonObject { put("coins", 5) },
        )))
        val page = TavernPage("long", "<p>" + "x".repeat(70000) + "</p>" + """
            <button>read</button>
            <script>
              document.querySelector('button').onclick=()=>{
                const snapshot=Mvu.getMvuData({type:'message',message_id:-1});
                snapshot.stat_data.coins=42;
                const data=getChatMessages(getCurrentMessageId())[0].data;
                triggerSlash('/setinput coins '+_.get(data,'stat_data.coins'));
              };
            </script>
        """.trimIndent())
        var count = 0
        runTavernPage(TavernPageReader.input(page, config, story, false)) { frame ->
            assertNull(frame.encoded)
            assertTrue(frame.warnings.isNotEmpty())
            assertEquals(70000, frame.readingText.sumOf { part -> part.count { it == 'x' } })
            if (++count == 1) 0 else {
                assertEquals("coins 5", frame.draft)
                null
            }
        }
        assertEquals(2, count)
    }

    @Test(timeout = 20000)
    fun unsupportedAndInvalidClicksFailClosed() = runBlocking {
        for (html in listOf(
            "<script src='remote.js'></script>",
            "<button onclick=\"triggerSlash('/send go')\">go</button>",
            "<script>triggerSlash('/setinput auto')</script>",
            "<button onclick=\"fetch('blocked')\">go</button>",
            "<button>empty</button>",
            "<button onclick='1'>go</button>".repeat(49),
        )) {
            var frames = 0
            val result = runCatching {
                val input = TavernPageReader.input(TavernPage("sample", html), rp, story, false)
                runTavernPage(input) { if (++frames == 1) 0 else null }
            }
            assertTrue(html, result.isFailure)
            assertTrue(frames <= 1)
        }
    }

    @Test(timeout = 20000)
    fun tailOrderAndMvuBudgetAreObservable() = runBlocking {
        val script = RpTavernScript(id = "s", name = "s", enabled = true, content = """
            let order='';
            eventMakeLast(tavern_events.MESSAGE_RECEIVED,()=>{order+='a'});
            eventOn(tavern_events.MESSAGE_RECEIVED,()=>{
              insertOrAssignVariables({order:order+'b'});
              insertOrAssignVariables({hp:Mvu.getCurrentMvuData().stat_data.hp});
            });
        """.trimIndent())
        val config = rp.copy(extensions = RpExtensions(tavernScripts = listOf(script)))
        val rows = config.tavernHistory(story).messages
        suspend fun dispatch(size: Int) = TavernRuntime.dispatch(
            config, rows, TavernRuntime.MESSAGE_RECEIVED, mvuData = mapOf(rows.single().id to buildJsonObject {
                put("stat_data", buildJsonObject { put("hp", 7); put("text", "x".repeat(size)) })
            }),
        )
        val normal = dispatch(40000)
        assertTrue(normal.errors.toString(), normal.errors.isEmpty())
        assertEquals(JsonPrimitive("ab"), normal.state.variables["chat"]?.get("order"))
        assertEquals(JsonPrimitive(7), normal.state.variables["chat"]?.get("hp"))
        // Native snapshots now have a 384 KiB aggregate budget. Test a genuinely over-budget floor.
        val over = dispatch(385 * 1024)
        assertTrue(over.errors.isNotEmpty())
        assertEquals(TavernRuntimeState(), over.state)
    }
}
