package me.rerere.rikkahub.data.ai.tools

import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.DeferredAttachmentContext
import me.rerere.document.DocxParser
import me.rerere.document.EpubParser
import me.rerere.document.PdfParser
import me.rerere.document.PptxParser

internal fun attachmentReader(deferred: DeferredAttachmentContext) = Tool(
    name = DeferredAttachmentContext.READ_TOOL,
    description = "Read a user-uploaded local attachment by its exact att_ ID in this conversation. Text uses Unicode character offset and limit (max 2000); continue with nextOffset. A supported image can be returned at offset 0 for a vision model. Never pass a file path, infer missing content, or fetch external data. The original is unchanged; older read pages do not stay in the model context.",
    parameters = {
        InputSchema.Obj(properties = buildJsonObject {
            put("id", buildJsonObject { put("type", "string") })
            put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0) })
            put("limit", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", DeferredAttachmentContext.MAX_PAGE_CHARACTERS) })
        }, required = listOf("id"))
    },
    execute = { arguments ->
        val args = arguments.jsonObject
        val id = args["id"]?.jsonPrimitive?.content.orEmpty()
        val offset = if ("offset" in args) args["offset"]?.jsonPrimitive?.intOrNull ?: -1 else 0
        val limit = if ("limit" in args) args["limit"]?.jsonPrimitive?.intOrNull ?: -1 else DeferredAttachmentContext.MAX_PAGE_CHARACTERS
        withContext(Dispatchers.IO) { deferred.read(id, offset, limit) }
    }
)

/** Existing local document parsers, invoked only by explicit read; conservative size guards. */
internal fun extractDeferredDocument(file: File, mime: String): String? {
    val extension = file.extension.lowercase()
    if (file.length() !in 1..(4L * 1024 * 1024)) return null
    val kind = when {
        mime == "application/pdf" || extension == "pdf" -> "pdf"
        mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" || extension == "docx" -> "docx"
        mime == "application/vnd.openxmlformats-officedocument.presentationml.presentation" || extension == "pptx" -> "pptx"
        mime == "application/epub+zip" || extension == "epub" -> "epub"
        else -> return null
    }
    if (kind == "pdf" && file.length() > 2L * 1024 * 1024) return null
    if (kind != "pdf" && !isBoundedZip(file)) return null
    val text = when (kind) {
        "pdf" -> PdfParser.parserPdfBounded(file)
        "docx" -> DocxParser.parse(file)
        "pptx" -> PptxParser.parse(file)
        "epub" -> EpubParser.parse(file)
        else -> return null
    }
    return text.takeIf { !it.startsWith("Error parsing", ignoreCase = true) && it.isNotBlank() }
}

/** Validate actual decompressed bytes before invoking parsers, not just ZIP metadata. */
private fun isBoundedZip(file: File): Boolean = runCatching {
    ZipInputStream(file.inputStream().buffered()).use { zip ->
        var count = 0
        var expanded = 0L
        val buffer = ByteArray(8192)
        while (zip.nextEntry != null) {
            if (++count > 1024) return false
            while (true) {
                val size = zip.read(buffer)
                if (size < 0) break
                expanded += size
                if (expanded > 16L * 1024 * 1024) return false
            }
            zip.closeEntry()
        }
        count > 0
    }
}.getOrDefault(false)
