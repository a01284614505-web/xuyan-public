package me.rerere.rikkahub.data.rp.tavern

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TavernExtensionImporterTest {
    private val manifest = """
        {
          "display_name": "Message Counter",
          "loading_order": 1,
          "requires": [],
          "optional": [],
          "dependencies": [],
          "js": "dist/index.js",
          "css": "",
          "author": "Example",
          "version": "1.2.0",
          "homePage": "https://example.invalid/plugin",
          "auto_update": true
        }
    """.trimIndent()
    private val script = """
        const context = SillyTavern.getContext();
        context.eventSource.on(context.eventTypes.MESSAGE_RECEIVED, () => {
            const count = context.chat.length;
            window.TavernHelper.insertOrAssignVariables({messageCount: count}, {type: "chat"});
        });
    """.trimIndent()

    private fun inspect(text: String, name: String = "index.js") =
        TavernExtensionImporter.inspect(text.byteInputStream(), name)

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun inspectZip(vararg entries: Pair<String, String>) =
        TavernExtensionImporter.inspect(zip(*entries.map { it.first to it.second.encodeToByteArray() }.toTypedArray()).inputStream(), "bundle.zip")

    @Test fun realisticManifestAndSingleLocalEntryAreImportedForReview() {
        val result = inspectZip(
            "counter-main/manifest.json" to manifest,
            "counter-main/dist/index.js" to script,
            "counter-main/README.md" to "Local package"
        )
        assertEquals("Message Counter", result.name)
        assertEquals("Example", result.author)
        assertEquals("1.2.0", result.version)
        assertEquals(script, result.source)
        assertTrue(result.supported)
        assertTrue(result.identifier.startsWith("st-extension:"))
        assertTrue(result.notices.any { it.contains("不会") || it.contains("不访问") })
        assertTrue(result.blockingReasons.isEmpty())
        assertEquals(result.identifier, inspect(script).identifier)
    }

    @Test fun manifestAloneDoesNotAccessReferencedFileOrHomePage() {
        val result = inspect(manifest, "manifest.json")
        assertFalse(result.supported)
        assertNull(result.source)
        assertTrue(result.blockingReasons.any { it.contains("没有本地 JS") })
    }

    @Test fun rootZipAndStandaloneScriptsWorkWithoutBrowser() {
        val result = inspectZip("manifest.json" to manifest, "dist/index.js" to script)
        assertTrue(result.supported)
        assertTrue(inspect("eventOn(tavern_events.MESSAGE_RECEIVED, () => {});").supported)
        assertTrue(inspect("window.SillyTavern.getContext().chat;").supported)
    }

    @Test fun manifestFeaturesAreReportedNotExecuted() {
        val rich = manifest.replace("\"css\": \"\"", "\"css\": \"style.css\"")
            .replace("\"requires\": []", "\"requires\": [\"extras\"]")
            .replace("\"auto_update\": true", "\"auto_update\": true, \"hooks\": {\"activate\": \"init\"}")
        val result = inspectZip("manifest.json" to rich, "dist/index.js" to script, "style.css" to "body {}")
        assertFalse(result.supported)
        assertNull(result.source)
        assertTrue(result.blockingReasons.size >= 3)
    }

    @Test fun incompatibleBrowserModuleNetworkNodeAndResourceApisAreBlocked() {
        val samples = listOf(
            "import { add } from './helper.js';",
            "export function run() {}",
            "import('./remote.js')",
            "document.querySelector('#chat');",
            "window.localStorage.getItem('secret');",
            "fetch('https://example.invalid/data');",
            "const fs = require('fs');",
            "module.exports = {};",
            "const tpl = 'settings.html';",
            "SillyTavern.getContext().generateRaw('test');",
            "async function run() { await fetch('https://example.invalid'); }",
            "const fn = new Function('return 1');",
            "setInterval(() => {}, 100);"
        )
        samples.forEach { code ->
            val result = inspect(code)
            assertFalse(code, result.supported)
            assertNull(result.source)
            assertTrue(code, result.blockingReasons.isNotEmpty())
        }
    }

    @Test fun localAsyncPresetCompatibilityIsReviewedButRequiresConsent() {
        val result = inspect("eventOn(tavern_events.MESSAGE_RECEIVED, async () => { await updatePresetWith('in_use', p => p); });")
        assertTrue(result.supported)
        assertTrue(result.notices.any { it.contains("单独授权") })
        assertFalse(inspect("deletePreset('other');").supported)
    }

    @Test fun harmlessCommentsAndIdentifiersAreNotMistakenForImportsOrNetwork() {
        val code = """
            // example only: fetch('https://example.invalid/data')
            /* Browser document would not exist here. */
            const imported = 1;
            const homepage = "https://example.invalid";
            function generate() { return imported; }
        """.trimIndent()
        assertTrue(inspect(code).supported)
        assertFalse(inspect("export{something};").supported)
        assertFalse(inspect("import{something} from './file.js';").supported)
    }

    @Test fun noEntryCannotBeSubstitutedByOtherScripts() {
        val result = inspectZip("manifest.json" to manifest, "index.js" to script)
        assertFalse(result.supported)
        assertTrue(result.blockingReasons.any { it.contains("缺少") })
    }

    @Test fun rejectsManifestPathTraversalRemoteAndAbsoluteReferences() {
        listOf("../index.js", "/index.js", "https://example.invalid/test.js", "dist/../index.js", "C:/index.js").forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) {
                inspect(manifest.replace("dist/index.js", bad), "manifest.json")
            }
        }
    }

    @Test fun rejectsArchiveTraversalAmbiguousPathsAndMultipleManifests() {
        val base = listOf("manifest.json" to manifest, "dist/index.js" to script)
        listOf(
            "../escape.js" to "test",
            "/absolute.js" to "test",
            "dist/../escape.js" to "test",
            "DIST/INDEX.JS" to "conflicting",
            "extra/manifest.json" to manifest,
            "C:/index.js" to "test"
        ).forEach { extra ->
            assertThrows(IllegalArgumentException::class.java) { inspectZip(*(base + extra).toTypedArray()) }
        }
    }

    @Test fun rejectsOversizedCodeManifestCompressedZipAndInflatedEntries() {
        assertThrows(IllegalArgumentException::class.java) {
            inspect("x".repeat(TavernExtensionImporter.MAX_JS_BYTES + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            inspect(" ".repeat(TavernExtensionImporter.MAX_MANIFEST_BYTES + 1), "manifest.json")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TavernExtensionImporter.inspect(ByteArrayInputStream(ByteArray(TavernExtensionImporter.MAX_ZIP_BYTES + 1)), "oversized.zip")
        }
        val bomb = zip(
            "manifest.json" to manifest.encodeToByteArray(),
            "dist/index.js" to script.encodeToByteArray(),
            "huge.bin" to ByteArray(TavernExtensionImporter.MAX_ZIP_ENTRY_BYTES + 1),
        )
        assertTrue(bomb.size < TavernExtensionImporter.MAX_ZIP_BYTES)
        assertThrows(IllegalArgumentException::class.java) {
            TavernExtensionImporter.inspect(bomb.inputStream(), "compressed-bomb.zip")
        }
        val aggregate = zip(
            "manifest.json" to manifest.encodeToByteArray(), "dist/index.js" to script.encodeToByteArray(),
            *Array(5) { i -> "asset-$i.bin" to ByteArray(TavernExtensionImporter.MAX_ZIP_ENTRY_BYTES) }
        )
        assertTrue(aggregate.size < TavernExtensionImporter.MAX_ZIP_BYTES)
        assertThrows(IllegalArgumentException::class.java) {
            TavernExtensionImporter.inspect(aggregate.inputStream(), "aggregate-bomb.zip")
        }
    }

    @Test fun rejectsTooManyEntriesAndInvalidUtf8() {
        val many = zip("manifest.json" to manifest.encodeToByteArray(),
            *Array(TavernExtensionImporter.MAX_ZIP_ENTRIES) { i -> "entry-$i.txt" to byteArrayOf(1) })
        assertThrows(IllegalArgumentException::class.java) {
            TavernExtensionImporter.inspect(many.inputStream(), "many.zip")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TavernExtensionImporter.inspect(byteArrayOf(0xc0.toByte(), 0xaf.toByte()).inputStream(), "index.js")
        }
    }

    @Test fun rejectsMalformedManifestAndUnknownFileType() {
        assertThrows(IllegalArgumentException::class.java) { inspect("{bad", "manifest.json") }
        assertThrows(IllegalArgumentException::class.java) { inspect("{\"js\":\"index.js\"}", "manifest.json") }
        assertThrows(IllegalArgumentException::class.java) { inspect("const x = 1", "index.mjs") }
    }
}
