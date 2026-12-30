package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.pages.chat.renderStory
import org.junit.Assert.*
import org.junit.Test

class RpReadableMarkupTest {
    @Test fun mixedNarrationTitlesAndArbitraryFoldsPreserveOrder() {
        val source = "**Narration**\n<details><summary>🜁 Amber</summary>**A**\n\n- item\n- [ ] task</details>\nDialogue\n" +
            "<details open><summary>異なる見出し</summary>█░ 25%\nReason: rain</details>\nNext"
        val nodes = RpReadableMarkup.split(source)
        assertEquals(5, nodes.size)
        val first = nodes[1] as RpReadableMarkup.Node.Fold
        val second = nodes[3] as RpReadableMarkup.Node.Fold
        assertEquals("🜁 Amber", first.summary)
        assertTrue(first.body.contains("**A**\n\n- item"))
        assertFalse(first.open)
        assertEquals("異なる見出し", second.summary)
        assertTrue(second.open)
        assertTrue(second.body.contains("█░ 25%"))
        assertTrue((nodes[2] as RpReadableMarkup.Node.Markdown).text.contains("Dialogue"))
    }

    @Test fun nestsLiteralCodeAndIncompleteMarkupWithoutEatingText() {
        val literal = "`<details>x</details>`\n~~~html\n<details><summary>sample</summary>source</details>\n~~~"
        val raw = literal + "\n<details>\n<summary>Outer</summary>\n<details><summary>Nested</summary>body</details>\n</details>\n<details>pending"
        val output = RpReadableMarkup.split(raw)
        val nested = RpReadableMarkup.split(output.filterIsInstance<RpReadableMarkup.Node.Fold>().single().body)
            .filterIsInstance<RpReadableMarkup.Node.Fold>().single()
        assertEquals("Nested", nested.summary)
        assertEquals("body", nested.body)
        assertTrue((output.first() as RpReadableMarkup.Node.Markdown).text.contains(literal))
        assertTrue((output.last() as RpReadableMarkup.Node.Markdown).text.contains("<details>pending"))
    }

    @Test fun sourceCanBeLongAndContainsRepeatedIndependentBlocks() {
        val source = "0".repeat(70_000) + "<details><summary>same</summary>first</details>" +
            "<details><summary>same</summary>second</details>"
        val folds = RpReadableMarkup.split(source).filterIsInstance<RpReadableMarkup.Node.Fold>()
        assertEquals(2, folds.size)
        assertNotEquals(folds[0].offset, folds[1].offset)
        assertEquals(listOf("first", "second"), folds.map { it.body })
        assertEquals(70_000, folds[0].offset)
    }

    @Test fun imageSourcesRequireWorkspaceOrExplicitRemoteApprovalAndRejectUnsafePaths() {
        assertEquals(RpReadableMarkup.ImageSource.Remote("https://example.invalid/a.png", "example.invalid"),
            RpReadableMarkup.imageSource("https://example.invalid/a.png"))
        assertEquals(RpReadableMarkup.ImageSource.Workspace("/workspace/card image.webp"),
            RpReadableMarkup.imageSource("/workspace/card image.webp"))
        for (unsafe in listOf("file:///data/private.jpg", "content://provider/img.png", "/etc/passwd.png",
            "/workspace/../secret.png", "/workspace/%2e%2e/secret.png", "javascript:alert(1)", "http://x/a.png",
            "/workspace/a.svg", "//x/a.png", "https://user:pw@x/a.png"))
            assertEquals(unsafe, RpReadableMarkup.ImageSource.Unavailable, RpReadableMarkup.imageSource(unsafe))
        val img = RpReadableMarkup.split("Before <img src='https://example.invalid/a.png' alt='星光' onerror='bad()'> after")
            .filterIsInstance<RpReadableMarkup.Node.Image>().single()
        assertEquals("星光", img.alt)
        assertEquals("https://example.invalid/a.png", img.src)
    }

    @Test fun directHtmlRetainsNativeFoldMarkdownAndStaticVisuals() = runBlocking {
        val source = "Before\n<details><summary>Summary</summary>**Markdown** ![picture](https://example.invalid/a.jpg)</details>\n" +
            "<svg viewBox='0 0 10 10'><rect width='10' height='10'/></svg>\nAfter"
        val config = RpConfig(enabled = true, extensions = RpExtensions(directMarkup = true))
        val message = UIMessage.assistant(source)
        for (cut in 0..source.length) {
            val sliced = message.copy(parts = listOf(UIMessagePart.Text(source.substring(0,cut)), UIMessagePart.Text(source.substring(cut))))
            val output = checkNotNull(renderStory(config, sliced, 0))
            val displayed = output.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
            assertTrue(displayed.contains("**Markdown**"))
            assertTrue(displayed.contains("rp-static-html"))
            assertEquals(1, RpReadableMarkup.split(displayed).filterIsInstance<RpReadableMarkup.Node.Fold>().size)
            assertEquals(source, sliced.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
        }
    }

    @Test fun statusTitleHasNoRawTagAndDoesNotUpdatePersistentVariables() = runBlocking {
        val source = "Narration<status><title>Weather</title>Climate: Clear</status>"
        val config = RpConfig(enabled = true, extensions = RpExtensions(statusEnabled = true))
        val message = UIMessage.assistant(source)
        val displayed = checkNotNull(renderStory(config, message, 0))
        assertEquals("Narration", displayed.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        assertEquals(listOf("Weather\nClimate: Clear"), displayed.status)
        assertEquals(source, message.toText())
    }

    @Test fun staticHtmlImagesArePlaceholdersNotNetworkResources() {
        val safe = RpStaticBeauty.sanitize("<div><img alt='my picture' src='https://example.invalid/tracker' onload='bad()'><progress value='40' max='100'/></div>")
        assertTrue(safe.contains("my picture"))
        assertTrue(safe.contains("<progress"))
        assertFalse(safe.contains("https://"))
        assertFalse(safe.contains("onload"))
        assertFalse(safe.contains("<img"))
    }

    @Test fun importedArbitraryTagRulesRenderLiveChatEntryWithoutTouchingRaw() = runBlocking {
        val raw = "first<arbitrary-panel>Alpha</arbitrary-panel>next<other-marker>Beta</other-marker>end"
        fun rule(name: String, expression: String, output: String, visual: Boolean = true, prompt: Boolean = false) = buildJsonObject {
            put("scriptName", name)
            put("findRegex", expression)
            put("replaceString", output)
            put("placement", buildJsonArray { add(2) })
            put("markdownOnly", visual)
            put("promptOnly", prompt)
        }
        val source = buildJsonObject {
            put("extensions", buildJsonObject {
                put("regex_scripts", buildJsonArray {
                    add(rule("fixture one", "/<arbitrary-panel>([^<]+)(?=<\\/arbitrary-panel>)<\\/arbitrary-panel>/", "<div style='color:red'>$1</div>"))
                    add(rule("fixture two", "/<other-marker>([^<]+)<\\/other-marker>/", "<details><summary>Second</summary>**$1**</details>", false))
                    add(rule("request excluded", "/first/", "not visible", false, true))
                })
            })
        }
        val ext = RpExtensions().withPresetCards(source)
        assertTrue(ext.rulesEnabled)
        assertEquals(2, ext.rules.size)
        assertTrue(ext.rules.first().extendedVisual)
        assertTrue(ext.rules.none { it.request })
        val config = RpConfig(enabled = true, extensions = ext)
        val original = UIMessage.assistant(raw)
        val split = original.copy(parts = listOf(UIMessagePart.Text(raw.take(12)), UIMessagePart.Text(raw.drop(12))))
        val output = checkNotNull(renderStory(config, split, 0))
        val text = output.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        assertTrue(text.contains("rp-static-html"))
        assertTrue(text.contains("**Beta**"))
        assertTrue(text.indexOf("first") < text.indexOf("next"))
        assertTrue(text.indexOf("next") < text.indexOf("end"))
        assertEquals(raw, split.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
        val disabled = config.copy(extensions = config.extensions.copy(visualRulesEnabled = false))
        val unchanged = checkNotNull(renderStory(disabled, original, 0)).parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        assertEquals(raw, unchanged)
    }
    @Test fun autoRulesAreScopedToSelectedSourceAndRetainOptOut() {
        val first = buildJsonObject {
            put("extensions", buildJsonObject {
                put("regex_scripts", buildJsonArray {
                    add(buildJsonObject {
                        put("scriptName", "card output")
                        put("findRegex", "/<card>(.*?)<\\/card>/")
                        put("replaceString", "<div>$1</div>")
                        put("placement", buildJsonArray { add(2) })
                        put("markdownOnly", true)
                    })
                })
            })
        }
        val card = RpCharacterCard("v2", RpProfile(), source = first)
        val started = RpConfig(enabled = true).withCard(card)
        assertEquals("card", started.extensions.rules.single().autoVisualSource)
        val paused = started.copy(extensions = started.extensions.copy(rules = started.extensions.rules.map { it.copy(enabled = false) }))
        assertFalse(paused.withCard(card).extensions.rules.single().enabled)
        val other = RpCharacterCard("v2", RpProfile(), source = buildJsonObject {})
        assertTrue(paused.withCard(other).extensions.rules.isEmpty())
    }

    @Test fun nativeStandaloneGraphicsHaveSourceOrderAndNoNetworkExecution() {
        val raw = "Hi<svg viewBox='0 0 10 10'><rect width='10' height='10'/></svg>" +
            "<progress value='1' max='4'/>End"
        val nodes = RpReadableMarkup.split(raw)
        val cards = nodes.filterIsInstance<RpReadableMarkup.Node.Graphic>()
        assertEquals(2, cards.size)
        assertTrue(cards.first().html.startsWith("<svg"))
        assertTrue(cards.last().html.startsWith("<progress"))
        assertEquals("End", (nodes.last() as RpReadableMarkup.Node.Markdown).text)
    }
}
