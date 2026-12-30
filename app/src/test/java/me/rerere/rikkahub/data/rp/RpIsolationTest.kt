package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.pages.chat.renderStory
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.*
import org.junit.Test

class RpIsolationTest {
    private fun source(find: String, replacement: String) = buildJsonObject {
        put("regex_scripts", buildJsonArray {
            add(buildJsonObject {
                put("findRegex", find)
                put("replaceString", replacement)
                put("placement", buildJsonArray { add(2) })
                put("markdownOnly", true)
            })
        })
    }

    private val a = RpCharacterCard("2", RpProfile(character = "A", description = "ROLE_A"),
        firstMessage = "hello", source = source("COLOR", "RED"))
    private val b = a.copy(profile = RpProfile(character = "B", description = "ROLE_B"), source = source("COLOR", "BLUE"))
    private val p = basicRpPreset().copy(source = source("STYLE", "PRESET"))
    private val manual = RpRule("manual", "CUSTOM", "USER_RULE")
    private val base = RpConfig(enabled = true, extensions = RpExtensions(
        rules = listOf(manual), rulesEnabled = true,
    )).withCard(a).replacePreset(p, true)

    private fun reload(config: RpConfig) = JsonInstant.decodeFromString<RpConfig>(JsonInstant.encodeToString(config))

    @Test fun switchChecksWorldOriginAndFinalRequest() = runBlocking {
        val book = RpWorld("内嵌 · A", listOf(WorldRow("test", "LORE_A", listOf("ping"), false, true, true)))
        val old = base.copy(world = book, extensions = base.extensions.copy(
            mvu = RpMvuOptions(true, RpMvu.initialValues("""{"gold":99}""")),
        ))
        val choice = RpImportConfirmation(b, old)
        choice.cancel()
        assertNull(choice.consume(old))
        val saved = JsonInstant.encodeToString(old)
        for (origin in listOf(true, false, null)) {
            for (keep in listOf(false, true)) {
                val next = reload(old.copy(world = book.copy(cardBound = origin))).withCard(b, keep).forIndependentStory()
                assertEquals(p, next.preset)
                assertEquals(RpMvuOptions(), next.extensions.mvu)
                val sent = assembleRpRequest(next, listOf(UIMessage.user("ping"))).messages.map { it.toText() }
                val retained = origin == false || (origin == null && keep)
                assertEquals(if (retained) 1 else 0, sent.count { it == "LORE_A" })
                assertEquals(1, sent.count { it == "ROLE_B" })
                assertFalse(sent.contains("ROLE_A"))
                assertEquals("ping", sent.last())
            }
        }
        assertEquals(old.extensions.mvu, old.withCard(b, keepMvu = true).extensions.mvu)
        assertEquals(saved, JsonInstant.encodeToString(old))
    }

    @Test fun restoredRenderAndBasicPresetKeepManualRule() = runBlocking {
        val initial = base.copy(useCardSystemPrompt = true, extensions = base.extensions.copy(
            bindings = mapOf("key" to "old"), presetSampling = true, interactiveHtml = true,
        ))
        val restored = reload(initial.withCard(b).restoreRole(initial))
        assertTrue(restored.useCardSystemPrompt)
        val message = UIMessage.assistant("COLOR STYLE CUSTOM")
        assertEquals("RED PRESET USER_RULE", (checkNotNull(renderStory(restored, message, 0)).parts.single() as UIMessagePart.Text).text)
        for (next in listOf(restored, restored.replacePreset(p.copy(source = b.source), false))) {
            val basic = reload(next.replacePreset(basicRpPreset(), false))
            assertEquals("RED STYLE USER_RULE", (checkNotNull(renderStory(basic, message, 0)).parts.single() as UIMessagePart.Text).text)
            assertTrue(basic.extensions.bindings.isEmpty())
            assertFalse(basic.extensions.interactiveHtml || basic.extensions.presetSampling)
            assertEquals("COLOR STYLE CUSTOM", message.toText())
        }
    }

    @Test fun eitherOwnerSurvivesWithOptOutAcrossReload() {
        for (first in listOf("card", "preset")) {
            val other = if (first == "card") "preset" else "card"
            val one = RpExtensions().withPresetCards(a.source, first)
            val disabled = one.copy(rules = listOf(one.rules.single().copy(enabled = false)))
            val both = reload(base.copy(extensions = disabled.withPresetCards(a.source, other))).extensions
            for (removed in listOf(first, other)) {
                val survivor = both.replaceVisualSlot(removed, emptyList()).rules.single()
                assertFalse(survivor.enabled)
                assertEquals(if (removed == first) other else first, survivor.autoVisualSource)
            }
        }
    }

    @Test fun consentFollowsCardChangeEvenWhenReplayIsTemporarilyDisabled() {
        val old = base.copy(extensions = base.extensions.copy(mvu = RpMvuOptions(enabled = true)))
        val changed = old.withCard(b)
        assertTrue(changed.requiresHistoryConsent(old, hasHistory = true))
        assertFalse(changed.requiresHistoryConsent(old, hasHistory = false))
        assertFalse(changed.restoreRole(old).requiresHistoryConsent(old, hasHistory = true))
        assertFalse(old.replacePreset(basicRpPreset(), false).requiresHistoryConsent(old, hasHistory = true))
        val pending = RpImportConfirmation(b, old)
        assertNull(pending.consume(changed))
        assertNull(pending.consume(old))
    }

    @Test fun sameOpeningStartsIndependentMvuHistories() {
        val source = base.copy(extensions = base.extensions.copy(
            askUserConversation = "old", tavernPagePresetConversation = "old",
            mvu = RpMvuOptions(true, RpMvu.initialValues("""{"count":1}""")),
        ))
        val left = reload(source.copy(compactMvuBaseline = source.extensions.mvu.initialValues).forIndependentStory())
        assertNull(left.compactMvuBaseline)
        val right = reload(source.forIndependentStory())
        assertEquals("hello", right.openingMessage())
        assertNull(right.extensions.askUserConversation)
        assertNull(right.extensions.tavernPagePresetConversation)
        val update = RpMvu.complete(left, UIMessage.assistant("ok<UpdateVariable>_.add('count', 3);</UpdateVariable>"))
        assertEquals("4", RpMvu.replay(left, listOf(update)).currentData["stat_data"]!!.jsonObject["count"].toString())
        assertEquals("1", RpMvu.replay(right, emptyList()).currentData["stat_data"]!!.jsonObject["count"].toString())
    }

    @Test fun boundedSourceChangesMatchIndependentOwnerSet() {
        for (seed in listOf(20806, 20810, 20818)) {
            val random = kotlin.random.Random(seed)
            val owners = mutableSetOf<String>()
            var ext = RpExtensions(rules = listOf(manual))
            repeat(200) { step ->
                val slot = if (random.nextBoolean()) "card" else "preset"
                val add = random.nextBoolean()
                if (add) owners.add(slot) else owners.remove(slot)
                ext = ext.replaceVisualSlot(slot, if (add) listOf(RpRule("r", "x", "y")) else emptyList())
                val trace = "seed=$seed step=$step owners=$owners actual=${ext.rules}"
                assertEquals(trace, manual, ext.rules.first())
                assertEquals(trace, if (owners.isEmpty()) 1 else 2, ext.rules.size)
                assertTrue(trace, owners.all { ext.rules.last().belongsTo(it) })
            }
        }
    }
}
