package me.rerere.document

import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalDocumentTest {
    private fun read(bytes: ByteArray, ext: String, mime: String? = null) =
        LocalDocument.read(bytes.inputStream(), "card.$ext", mime)

    private fun reject(bytes: ByteArray, ext: String, mime: String? = null) {
        check(runCatching { read(bytes, ext, mime) }.exceptionOrNull() is Exception)
    }

    @Test fun textAndExport() {
        val text = "# 漢字 🌍 <&> {{user}}"
        for (ext in listOf("txt", "md", "docx")) {
            val bytes = ByteArrayOutputStream().also { LocalDocument.write(it, ext, text) }.toByteArray()
            val original = bytes.copyOf()
            check(read(bytes, ext) == text)
            check(bytes.contentEquals(original))
        }
        check(read("\uFEFF$text".encodeToByteArray(), "MD", "text/plain") == text)
    }

    @Test fun badInput() {
        reject(byteArrayOf(-61, 40), "txt")
        reject("a\u0000b".encodeToByteArray(), "md")
        reject("text".encodeToByteArray(), "txt", "application/pdf")
        reject("fake".encodeToByteArray(), "pdf")
        reject("PK\u0003\u0004".encodeToByteArray(), "docx")
        reject(ByteArray(LocalDocument.MAX_TEXT + 1) { 65 }, "txt")
        reject(ByteArray(2 * 1024 * 1024 + 1) { 65 }, "pdf")
    }

    private fun archive(xml: String, extra: Int = 0) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write("""<Types Type="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""".encodeToByteArray())
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(xml.encodeToByteArray())
            zip.putNextEntry(ZipEntry("media.bin"))
            repeat(extra) { zip.write(ByteArray(8192)) }
        }
    }.toByteArray()

    @Test fun zipAndXml() {
        val xml = """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>
            <w:p><w:r><w:t>Hello</w:t></w:r></w:p></w:body></w:document>"""
        check(read(archive(xml), "docx") == "Hello")
        reject(archive(xml, 1024), "docx")
        reject(archive(xml.dropLast(8)), "docx")
        reject(archive("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///invalid'>]>$xml"), "docx")
        reject(archive(xml).copyOf(120), "docx")
    }

    private fun pdf(content: String): ByteArray {
        val body = StringBuilder("%PDF-1.4\n")
        val offsets = mutableListOf<Int>()
        fun obj(value: String) {
            offsets.add(body.length)
            body.append(offsets.size).append(" 0 obj\n$value\nendobj\n")
        }
        obj("<< /Type /Catalog /Pages 2 0 R >>")
        obj("<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 400] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>")
        obj("<< /Length " + content.length + " >>\nstream\n$content\nendstream")
        obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        val xref = body.length
        body.append("xref\n0 6\n0000000000 65535 f \n")
        offsets.forEach { body.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
        return body.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n").toString().encodeToByteArray()
    }

    @Test fun selectedPdfSnapshot() {
        for (content in listOf("q Q", "BT /F1 12 Tf 10 100 Td (Hello) Tj ET")) {
            val data = pdf(content)
            var count = 0
            try {
                LocalDocument.read(data.inputStream(), "selected.pdf", "application/pdf") { snapshot, pages ->
                    check(snapshot.contentEquals(data))
                    count = pages
                }
            } catch (_: NoPdfText) {
                check(content == "q Q")
            }
            check(count == 1)
        }
    }

    @Test fun pdfAndScan() {
        check(read(pdf("BT /F1 12 Tf 10 100 Td (Hello) Tj ET"), "pdf", "application/pdf") == "Hello")
        check(runCatching { read(pdf("q Q"), "pdf") }.exceptionOrNull() is NoPdfText)
        reject(pdf("BT").copyOf(60), "pdf")
        for (file in listOf("encrypted_user_password.pdf", "encrypted_aes_128.pdf")) {
            javaClass.getResourceAsStream("/pdf/$file")!!.use {
                check(runCatching { LocalDocument.read(it, file, null) }.isFailure)
            }
        }
    }
}
