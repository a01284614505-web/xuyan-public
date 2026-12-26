package me.rerere.document

import me.rerere.document.pdf.PdfFile
import me.rerere.document.pdf.PdfFilters
import me.rerere.document.pdf.PdfDecodeBudgetExceeded
import me.rerere.document.pdf.PdfTextExtractor
import java.io.File

object PdfParser {
    fun parserPdf(file: File): String = parse(file, false)

    /** Explicit local attachment read; do not let a small compressed PDF inflate without bound. */
    fun parserPdfBounded(file: File): String {
        require(file.length() in 1..(2L * 1024 * 1024))
        return PdfFilters.withDecodedBudget(16L * 1024 * 1024) { parse(file, true) }
    }

    private fun parse(file: File, bounded: Boolean): String {
        val pdf = PdfFile(file.readBytes())
        val extractor = PdfTextExtractor(pdf)
        val pages = pdf.pages()
        if (pages.isEmpty()) throw IllegalStateException("No pages found in PDF")
        if (bounded) require(pages.size <= 256) { "PDF has too many pages for bounded extraction" }
        val result = StringBuilder()
        pages.forEachIndexed { i, page ->
            result.append("---")
            result.append("Page ${i + 1}:\n")
            val text = try {
                extractor.extract(page)
            } catch (e: PdfDecodeBudgetExceeded) {
                throw e
            } catch (e: Exception) {
                "[Failed to extract text from this page: ${e.message}]"
            }
            if (bounded) {
                PdfFilters.ensureBudget()
                require(text.length <= 2 * 1024 * 1024 - result.length) { "PDF text exceeds bounded extraction" }
            }
            result.append(text)
            result.appendLine()
        }
        return result.toString()
    }
}
