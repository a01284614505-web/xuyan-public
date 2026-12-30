package me.rerere.rikkahub.data.sync

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.sync.importer.CherryStudioProviderImporter
import me.rerere.rikkahub.data.sync.importer.newProvidersFor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class BackupTransferTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun providerOnlyOrForeignSettingsCannotResetOtherPreferences() {
        fun checkEnvelope(text: String) = validateSettingsEnvelope(Json.parseToJsonElement(text).jsonObject)
        for (input in listOf("{}", """{"providers":[]}""", """{"providers":{},"assistants":[]}""")) {
            assertTrue(runCatching { checkEnvelope(input) }.exceptionOrNull() is IllegalArgumentException)
        }
        checkEnvelope("""{"providers":[],"assistants":[]}""")
        checkEnvelope("""{"chatModelId":"a","fastModelId":"b"}""")
    }

    @Test fun exactLimitAndOneByteOver() = runBlocking {
        val bytes = ByteArray(65537) { it.toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(65537L, bytes.inputStream().copyBackupTo(out, 65537L))
        assertArrayEquals(bytes, out.toByteArray())
        out.reset()
        val failed = runCatching { bytes.inputStream().copyBackupTo(out, 65536L) }
        assertTrue(failed.exceptionOrNull() is IllegalArgumentException)
        assertEquals(65536, out.size())
    }

    @Test fun cherryRetryWithFreshGeneratedIdsDoesNotDuplicateProviders() = runBlocking {
        val file = folder.newFile()
        val llm = """{"providers":[{"type":"openai","apiKey":"synthetic","apiHost":"https://fixture.invalid"}]}"""
        val persisted = buildJsonObject { put("llm", llm) }
        val data = buildJsonObject {
            put("localStorage", buildJsonObject { put("persist:cherry-studio", persisted.toString()) })
        }
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("data.json"))
            it.write(data.toString().encodeToByteArray())
            it.closeEntry()
        }
        val first = CherryStudioProviderImporter.importProviders(file)
        assertEquals(1, first.size)
        val second = CherryStudioProviderImporter.importProviders(file)
        assertTrue(second.newProvidersFor(first).isEmpty())
    }

    @Test fun cancellationDuringReadDiscardsLateChunk() = runBlocking {
        val out = ByteArrayOutputStream()
        val child = launch {
            val job = checkNotNull(coroutineContext[Job])
            val input = object : ByteArrayInputStream(byteArrayOf(1)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    job.cancel()
                    return super.read(b, off, len)
                }
            }
            input.copyBackupTo(out, 1)
        }
        child.join()
        assertTrue(child.isCancelled)
        assertEquals(0, out.size())
    }

    @Test fun zipLimitUsesExpandedSizeAndChecksCrc() = runBlocking {
        val file = folder.newFile()
        val data = ByteArray(8192)
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("settings.json"))
            it.write(data)
            it.closeEntry()
        }
        ZipFile(file).use { zip ->
            val entry = checkNotNull(zip.getEntry("settings.json"))
            assertTrue(runCatching { zip.readBackupEntry(entry, 8191) }.isFailure)
            assertArrayEquals(data, zip.readBackupEntry(entry, 8192))
            entry.crc = entry.crc xor 1L
            assertTrue(runCatching { zip.readBackupEntry(entry, 8192) }.isFailure)
        }
    }
}
