package me.rerere.document.pdf

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream
import me.rerere.document.PdfParser
import org.junit.Assert.*
import org.junit.Test

class PdfDeferredBudgetTest {
    @Test fun boundedPdfMatchesExistingParserOnSmallFixture() {
        val file = File(javaClass.getResource("/pdf/filters_encodings.pdf")!!.toURI())
        assertEquals(PdfParser.parserPdf(file), PdfParser.parserPdfBounded(file))
    }

    @Test fun compressedExpansionBudgetAbortsAndOtherCallsStillWork() {
        val source = ByteArray(64 * 1024) { 65 }
        val output = ByteArrayOutputStream()
        DeflaterOutputStream(output).use { it.write(source) }
        val compressed = output.toByteArray()
        try {
            PdfFilters.withDecodedBudget(4096) { PdfFilters.inflate(compressed) }
            fail("Expected bounded extraction failure")
        } catch (_: PdfDecodeBudgetExceeded) { }
        assertArrayEquals(source, PdfFilters.inflate(compressed))
    }
}
