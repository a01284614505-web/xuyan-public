package me.rerere.rikkahub.data.rp

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.plugin.TavernHelperPlugin
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

/** Synthetic preference storage; no real files, external services, or Android device. */
class TavernHelperBuiltinTest {
    private val initialState = TavernRuntimeState(
        variables = mapOf("chat" to JsonObject(mapOf("score" to JsonPrimitive(7)))),
        buttons = mapOf("trusted" to listOf("Next")),
    )

    private val script = RpTavernScript(
        id = "trusted", name = "Trusted", content = "getVariables()", enabled = true,
        buttons = listOf(RpTavernButton("Next", true)),
    )
    private val config = RpConfig(enabled = true, extensions = RpExtensions(
        tavernScripts = listOf(script), tavernRuntimeState = initialState,
        bindings = mapOf("manual" to "preserved"),
    ))

    /** Read/write the actual production preference methods using an in-memory SharedPreferences proxy. */
    private fun prefs(values: MutableMap<String, Any>): SharedPreferences =
        Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean", "getLong" -> values[args!![0] as String] ?: args[1]
                "edit" -> {
                    val pending = mutableMapOf<String, Any>()
                    Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(SharedPreferences.Editor::class.java)) { proxy, edit, input ->
                        when (edit.name) {
                            "putBoolean", "putLong" -> {
                                pending[input!![0] as String] = input[1]!!
                                proxy
                            }
                            "apply" -> { values.putAll(pending); null }
                            else -> error("Unsupported test edit: ${edit.name}")
                        }
                    }
                }
                else -> error("Unsupported test preference operation: ${method.name}")
            }
        } as SharedPreferences

    private fun returned(score: Int) = """{"result":"{\"variables\":{\"chat\":{\"score\":$score}},\"once\":[],\"buttons\":[{\"name\":\"Next\",\"visible\":true}]}"}"""

    @Test fun builtInStartsEnabledAndTogglePersistsAcrossNewReaders() {
        val values = mutableMapOf<String, Any>()
        val fresh = TavernHelperPlugin.read(prefs(values))
        assertTrue(fresh.enabled)
        assertEquals(0L, fresh.revision)

        TavernHelperPlugin.setEnabled(prefs(values), false)
        val off = TavernHelperPlugin.read(prefs(values))
        assertFalse(off.enabled)
        assertFalse(fresh.permits(off))

        TavernHelperPlugin.setEnabled(prefs(values), true)
        val on = TavernHelperPlugin.read(prefs(values))
        assertTrue(on.enabled)
        assertEquals(2L, on.revision)
        assertFalse(fresh.permits(on))
        assertTrue(on.permits(on))
        TavernHelperPlugin.setEnabled(prefs(values), true)
        assertEquals(on, TavernHelperPlugin.read(prefs(values)))
    }

    @Test fun defaultRuntimeExposesTheExistingBoundedHelperAndNoGlobalScriptInstall() = runBlocking {
        var calls = 0
        val result = TavernRuntime.dispatch(config, emptyList(), TavernRuntime.INIT, evaluator = { code, _ ->
            calls++
            assertTrue(code.contains("TavernHelper:helper"))
            returned(8)
        })
        assertEquals(1, calls)
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals("8", result.state.promptBindings()["score"])
        // There is no implicit script registry entry supplied by the built-in capability.
        val empty = RpConfig(enabled = true)
        TavernRuntime.dispatch(empty, emptyList(), TavernRuntime.INIT, evaluator = { _, _ -> error("unexpected script") })
        assertTrue(empty.enabledTavernScripts().isEmpty())
    }

    @Test fun disabledGateNeverInvokesEvenAnExplicitlyEnabledScriptAndPreservesState() = runBlocking {
        val off = TavernRuntime.dispatch(config, emptyList(), TavernRuntime.INIT,
            evaluator = { _, _ -> error("paused runtime invoked evaluator") }, pluginAvailable = { false })
        val button = TavernRuntime.dispatch(config, emptyList(), TavernRuntime.buttonEvent("Next"),
            targetScriptId = script.id, evaluator = { _, _ -> error("paused button executed") }, pluginAvailable = { false })
        for (result in listOf(off, button)) {
            assertEquals(initialState, result.state)
            assertTrue(result.buttons.isEmpty())
            assertTrue(result.errors.isEmpty())
            assertNull(result.replyDraft)
        }
        val enabledAgain = TavernRuntime.dispatch(config.copy(extensions = config.extensions.copy(
            tavernRuntimeState = off.state)), emptyList(), TavernRuntime.INIT,
            evaluator = { code, _ -> assertTrue(code.contains("score")); returned(9) }, pluginAvailable = { true })
        assertEquals("9", enabledAgain.state.promptBindings()["score"])
        assertEquals(listOf("Next"), enabledAgain.buttons[script.id])
    }

    @Test fun disabledPromptAndButtonsAreProjectionsNotDestructiveChanges() {
        val messages = listOf(UIMessage.user("visible"))
        val stored = config.withTavernCheckpoint(config.tavernHistory(messages), 1, initialState)
        val before = stored.extensions.tavernCheckpoints
        val off = stored.tavernForPrompt(messages, pluginEnabled = false)
        assertSame(stored, off)
        assertNull(off.extensions.bindings["score"])
        assertEquals("preserved", off.extensions.bindings["manual"])
        assertTrue(stored.tavernButtons(messages, pluginEnabled = false).isEmpty())
        assertEquals(before, stored.extensions.tavernCheckpoints)
        assertEquals(initialState, stored.tavernState(messages))
        assertEquals("7", stored.tavernForPrompt(messages, pluginEnabled = true).extensions.bindings["score"])
        assertEquals("Next", stored.tavernButtons(messages, pluginEnabled = true).single().label)
    }

    @Test fun inFlightResultCannotCommitAfterDisableAndReenable() = runBlocking {
        var current = TavernHelperPlugin.Snapshot()
        val started = current
        val result = TavernRuntime.dispatch(config, emptyList(), TavernRuntime.INIT, evaluator = { _, _ ->
            current = TavernHelperPlugin.Snapshot(false, 1)
            current = TavernHelperPlugin.Snapshot(true, 2)
            returned(999)
        }, pluginAvailable = { started.permits(current) })
        assertEquals(initialState, result.state)
        assertNull(result.replyDraft)
        assertTrue(result.buttons.isEmpty())
    }

    @Test fun importedExternalScriptsStillDefaultOffAndBlockedImportsNeverRun() = runBlocking {
        val imported = RpTavernImporter.parse("""{"name":"external","type":"script","content":"fetch('https://example.invalid')","enabled":true}""").scripts.single()
        assertTrue(imported.sourceEnabled)
        assertFalse(imported.enabled)
        val remote = RpTavernImporter.parse("""{"name":"remote","type":"script","content":"import('https://example.invalid/s.js')","enabled":true}""").scripts.single()
        assertFalse(remote.enabled)
        assertTrue(remote.blockedReasons.isNotEmpty())
        val scripts = RpTavernImporter.append(listOf(script), listOf(imported, remote.copy(enabled = true)))
        assertTrue(scripts.first().enabled)
        assertTrue(scripts.drop(1).none { it.enabled })
        val attempt = RpConfig(enabled = true, extensions = RpExtensions(
            tavernScripts = listOf(imported, remote.copy(enabled = true))))
        val result = TavernRuntime.dispatch(attempt, emptyList(), TavernRuntime.INIT,
            evaluator = { _, _ -> error("unapproved or blocked script executed") })
        assertTrue(result.errors.isEmpty())
        assertTrue(attempt.enabledTavernScripts().isEmpty())
        assertEquals(TavernRuntimeState(), result.state)
    }
}
