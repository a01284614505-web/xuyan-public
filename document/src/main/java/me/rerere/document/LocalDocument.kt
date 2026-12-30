package me.rerere.document

import me.rerere.document.pdf.PdfFile
import me.rerere.document.pdf.PdfFilters
import me.rerere.document.pdf.PdfTextExtractor
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
internal val WORD_NAMESPACES = setOf(WORD, "http://purl.oclc.org/ooxml/wordprocessingml/main")

class NoPdfText : IllegalArgumentException()

object LocalDocument {
    const val MAX_TEXT = 128 * 1024
    const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private const val MIB = 1024 * 1024

    fun read(input: InputStream, name: String, mime: String?, onPdf: (ByteArray, Int) -> Unit = { _, _ -> }): String {
        val type = mime?.substringBefore(';')?.trim()?.lowercase()
        val extension = name.substringAfterLast('.', "").lowercase()
        val allowed = when (extension) {
            "pdf" -> setOf("application/pdf")
            "docx" -> setOf(DOCX, "application/zip")
            "txt" -> setOf("text/plain")
            "md", "markdown" -> setOf("text/plain", "text/markdown", "text/x-markdown")
            else -> error("Unsupported format")
        }
        require(type.isNullOrEmpty() || type == "application/octet-stream" || type in allowed)
        val data = input.bounded(2 * MIB)
        val text = when (extension) {
            "pdf" -> pdf(data, onPdf)
            "docx" -> word(data)
            else -> data.utf8().also { require(!it.startsWith("%PDF-")) }
        }
        validate(text)
        return text
    }

    fun validate(text: String) {
        require(text.length <= MAX_TEXT && text.isNotBlank())
        require(text.none { (it.isISOControl() && it !in "\t\n\r") || it in "\uFFFE\uFFFF\uFFFD" })
        text.encodeToByteArray(throwOnInvalidSequence = true)
    }

    fun InputStream.bounded(limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (count < 0) return output.toByteArray()
            require(count in 1..(limit - output.size()))
            output.write(buffer, 0, count)
        }
    }

    private fun ByteArray.utf8() = decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")

    private fun pdf(bytes: ByteArray, onPdf: (ByteArray, Int) -> Unit): String = PdfFilters.withDecodedBudget(16L * MIB) {
        require(bytes.size >= 10 && bytes.decodeToString(0, 5) == "%PDF-")
        require(bytes.decodeToString(maxOf(0, bytes.size - 64)).trimEnd().endsWith("%%EOF"))
        val file = PdfFile(bytes, strict = true)
        val extractor = PdfTextExtractor(file, strict = true)
        val pages = file.pages()
        require(pages.size in 1..256)
        buildString {
            for (page in pages) {
                val part = extractor.extract(page).trim()
                PdfFilters.ensureBudget()
                if (part.isEmpty()) continue
                if (isNotEmpty()) append("\n\n")
                require(part.length <= MAX_TEXT - length)
                append(part)
            }
        }.also { onPdf(bytes, pages.size) }.ifBlank { throw NoPdfText() }
    }

    private fun word(bytes: ByteArray): String {
        require(bytes.size >= 22 && bytes.decodeToString(0, 4) == "PK\u0003\u0004")
        fun u16(index: Int) = (bytes[index].toInt() and 255) or ((bytes[index + 1].toInt() and 255) shl 8)
        val end = (bytes.size - 22 downTo maxOf(0, bytes.size - 65557)).first {
            u16(it) == 0x4b50 && u16(it + 2) == 0x0605 && it + 22 + u16(it + 20) == bytes.size
        }
        val count = u16(end + 10)
        require(count in 2..256 && u16(end + 8) == count)
        fun u32(index: Int) = u16(index).toLong() + (u16(index + 2).toLong() shl 16)
        val directory = u32(end + 16)
        require(directory + u32(end + 12) == end.toLong() && u32(end + 4) == 0L)
        var cursor = directory.toInt()
        val checksums = mutableMapOf<String, Long>()
        repeat(count) {
            require(cursor + 46 <= end && u32(cursor) == 0x02014b50L && u16(cursor + 8) and 1 == 0)
            val nameEnd = cursor + 46 + u16(cursor + 28)
            val name = bytes.decodeToString(cursor + 46, nameEnd, throwOnInvalidSequence = true)
            require(checksums.put(name, u32(cursor + 16)) == null)
            cursor = nameEnd + u16(cursor + 30) + u16(cursor + 32)
        }
        require(cursor == end)
        val names = mutableSetOf<String>()
        var remaining = 8 * MIB
        var xml: String? = null
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(names.size < count && names.add(entry.name))
                val main = entry.name == "word/document.xml"
                val part = zip.bounded(minOf(remaining, if (main) 2 * MIB else 8 * MIB))
                require(entry.crc == checksums[entry.name])
                remaining -= part.size
                if (main) xml = part.utf8()
                if (entry.name == "[Content_Types].xml") {
                    val types = part.utf8()
                    require("wordprocessingml.document.main+xml" in types && "<!DOCTYPE" !in types)
                }
            }
        }
        require(names.size == count && "[Content_Types].xml" in names)
        val body = requireNotNull(xml)
        require("<!DOCTYPE" !in body && "<!ENTITY" !in body && '\u0000' !in body)
        return DocxParser.render(body.byteInputStream(), strict = true)
    }

    fun write(output: OutputStream, format: String, text: String) {
        validate(text)
        if (format != "docx") {
            require(format == "md" || format == "txt")
            output.write(text.encodeToByteArray())
            return
        }
        ZipOutputStream(output).use { zip ->
            fun part(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.encodeToByteArray())
                zip.closeEntry()
            }
            val pkg = "http://schemas.openxmlformats.org/package/2006"
            val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"
            part("[Content_Types].xml", """<Types xmlns="$pkg/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Override PartName="/word/document.xml" ContentType="$DOCX.main+xml"/></Types>""")
            part("_rels/.rels", """<Relationships xmlns="$pkg/relationships">
                <Relationship Id="rId1" Type="$rel" Target="word/document.xml"/></Relationships>""")
            zip.putNextEntry(ZipEntry("word/document.xml"))
            val writer = zip.bufferedWriter()
            writer.write("""<w:document xmlns:w="$WORD"><w:body>""")
            for (line in text.lineSequence()) {
                writer.write("""<w:p><w:r><w:t xml:space="preserve">""")
                writer.write(line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                writer.write("</w:t></w:r></w:p>")
            }
            writer.write("</w:body></w:document>")
            writer.flush()
            zip.closeEntry()
        }
    }
}
