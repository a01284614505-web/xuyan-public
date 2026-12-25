package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.ai.tools.local.evaluateJavascript
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CreativeWorkspaceTest {
    @get:Rule val temp = TemporaryFolder()
    private val alice = "0950e2dc-9bd5-4801-afa3-aa887aa36b4e"
    private val bob = "0950e2dc-9bd5-4801-afa3-aa887aa36b4f"
    private fun skill(name: String, body: String = "Do a useful task") =
        "---\nname: $name\ndescription: A helpful skill\n---\n\n$body"

    @Test fun optInPersistsWithoutSharingAndOffImmediatelyRevokes() {
        val dir = temp.newFolder()
        val initial = CreativeWorkspace(dir)
        assertNull(initial.enabledOwner())
        assertTrue(runCatching { initial.saveSkill(alice, "helper", skill("helper")) }.isFailure)
        initial.authorize(alice)
        initial.saveSkill(alice, "helper", skill("helper"))
        val reopened = CreativeWorkspace(dir)
        assertEquals(alice, reopened.enabledOwner())
        assertEquals("helper", reopened.agentList(alice).single().name)
        assertTrue(reopened.list(bob).isEmpty())
        assertTrue(runCatching { reopened.agentRead(bob, CreationKind.SKILL, "helper") }.isFailure)
        reopened.saveSkill(alice, "helper", skill("helper", "Revised"))
        assertTrue(reopened.agentRead(alice, CreationKind.SKILL, "helper").endsWith("Revised"))
        reopened.authorize(bob)
        assertTrue(runCatching { initial.agentList(alice) }.isFailure)
        assertTrue(runCatching { initial.saveSkill(alice, "helper", skill("helper")) }.isFailure)
        assertEquals(1, initial.list(alice).size) // user may still inspect
        reopened.authorize(null)
        assertNull(initial.enabledOwner())
        assertTrue(runCatching { initial.agentList(bob) }.isFailure)
        assertTrue(initial.delete(alice, CreationKind.SKILL, "helper"))
        assertTrue(initial.list(alice).isEmpty())
    }

    @Test fun rejectsTraversalSymlinksAndInvalidSkillFrontmatter() {
        val dir = temp.newFolder()
        val workspace = CreativeWorkspace(dir)
        workspace.authorize(alice)
        for (name in listOf("../escaped", "a/b", "a\\b", ".hidden", "/root", "x".repeat(100))) {
            assertTrue(runCatching { workspace.saveSkill(alice, name, skill(name)) }.isFailure)
        }
        assertTrue(runCatching { workspace.saveSkill(alice, "valid", skill("other")) }.isFailure)
        assertTrue(runCatching { workspace.saveSkill(alice, "big", skill("big", "x".repeat(100_000))) }.isFailure)
        assertTrue(runCatching { workspace.savePlugin(alice, CreativePlugin(name = "big", description = "Test", source = "x".repeat(40_000))) }.isFailure)
        workspace.saveSkill(alice, "good", skill("good"))
        val external = temp.newFile().apply { writeText("do not change") }
        val artifact = File(dir, "$alice/skills/good/SKILL.md")
        assertTrue(artifact.delete())
        Files.createSymbolicLink(artifact.toPath(), external.toPath())
        assertTrue(runCatching { workspace.saveSkill(alice, "good", skill("good", "Overwritten")) }.isFailure)
        assertTrue(runCatching { workspace.agentRead(alice, CreationKind.SKILL, "good") }.isFailure)
        assertTrue(runCatching { workspace.delete(alice, CreationKind.SKILL, "good") }.isFailure)
        assertEquals("do not change", external.readText())
    }

    @Test(timeout = 20_000) fun registeredPluginCanActuallyRunAndCannotAccessHostApis() = runBlocking {
        val workspace = CreativeWorkspace(temp.newFolder())
        workspace.authorize(alice)
        workspace.savePlugin(alice, CreativePlugin(name = "sum", description = "Sum values", source = "input => input.values.reduce((a,b)=>a+b,0)"))
        assertEquals("sum", workspace.agentList(alice).single().name)
        val code = workspace.invocation(alice, "sum", "{\"values\":[1,2,3]}")
        val result = Json.parseToJsonElement(evaluateJavascript(code, 1000)).jsonObject
        assertEquals("6", result["result"]?.jsonPrimitive?.content)
        workspace.savePlugin(alice, CreativePlugin(name = "inspect", description = "Inspect host capabilities", source = "input => [typeof require, typeof fetch, typeof process, typeof readFile, typeof __rikkahubLog]"))
        val host = Json.parseToJsonElement(evaluateJavascript(workspace.invocation(alice, "inspect", "null"), 1000)).jsonObject
        assertEquals("[\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\"]", host["result"]?.jsonPrimitive?.content)
        workspace.savePlugin(alice, CreativePlugin(name = "loop", description = "Debug loop", source = "() => { while(true) {} }"))
        val timeout = Json.parseToJsonElement(evaluateJavascript(workspace.invocation(alice, "loop", "{}"), 100)).jsonObject
        assertTrue(timeout["error"]!!.jsonPrimitive.content.contains("timed out"))
        assertTrue(runCatching { workspace.invocation(alice, "sum", "not JSON") }.isFailure)
        workspace.authorize(null)
        assertTrue(runCatching { workspace.invocation(alice, "sum", "{}") }.isFailure)
    }

    @Test fun enforcesCapacityButExistingEntryCanBeUpdated() {
        val workspace = CreativeWorkspace(temp.newFolder())
        workspace.authorize(alice)
        repeat(24) { workspace.saveSkill(alice, "script-$it", skill("script-$it")) }
        assertTrue(runCatching { workspace.saveSkill(alice, "overflow", skill("overflow")) }.isFailure)
        workspace.saveSkill(alice, "script-0", skill("script-0", "Updated"))
        assertEquals(24, workspace.agentList(alice).size)
    }
}
