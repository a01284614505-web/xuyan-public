package me.rerere.rikkahub.data.rp

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** These entry points initialize Android's native ICU-backed Regex, not desktop JVM Pattern. */
@RunWith(AndroidJUnit4::class)
class TavernAndroidRegexTest {
    @Test
    fun opensRpAndDiscoversInteractivePageWithoutStaticInitializerFailure() = runBlocking {
        val config = RpConfig(enabled = true)
        assertFalse(TavernPageReader.hasUnreviewedBrowserTemplates(config))
        val history = listOf(UIMessage.assistant("<button>Continue</button>"))
        val result = TavernPageReader.discover(config, config.tavernHistory(history).messages.single())
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(1, result.pages.size)
        assertTrue(result.pages.single().html.contains("Continue"))
    }

    @Test
    fun visualMatchMacroIsActuallyConverted() {
        val rules = RpExtensionImporter.rules(Json.parseToJsonElement(
            """[{"findRegex":"/foo/g","placement":[2],"markdownOnly":true,"replaceString":"{{MaTcH}}"}]"""
        ).jsonArray)
        assertTrue(rules.issues.toString(), rules.issues.isEmpty())
        assertEquals(1, rules.accepted.size)
        assertEquals("\$0", rules.accepted.single().replacement)
    }

    @Test
    fun schemaImportAliasesAreLocalizedButUnknownNetworksRemain() {
        val source = """
            import { registerMvuSchema as setup } from 'https://cdn.jsdelivr.net/gh/StageDog/tavern_resource/dist/util/mvu_zod.js';
            import { z } from 'zod/v4';
            export const Schema = z.object({});
            import { registerMvuSchema } from 'https://unapproved.example/mvu_zod.js';
        """.trimIndent()
        val localized = TavernSchemaSource.localize(source)
        assertTrue(localized.contains("const setup = registerMvuSchema;"))
        assertTrue(localized.contains("const Schema = z.object({});"))
        assertFalse(localized.contains("from 'zod/v4'"))
        assertTrue(localized.contains("https://unapproved.example/mvu_zod.js"))
    }
}
