package me.rerere.rikkahub.data.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.rerere.document.LocalDocument
import org.junit.Test

class DocumentOcrTest {
    private val approved = OcrConsent(selected = true, acknowledged = true)
    private val pdf = PdfSelection(byteArrayOf(1), 2, "original")
    private val calls = mutableListOf<Int>()
    private var enabled = true
    private var model: String? = "chosen"

    private suspend fun preview(
        consent: OcrConsent = approved,
        input: PdfSelection = pdf,
        target: String? = "chosen",
        render: () -> List<Int> = { (1..input.pages).toList() },
        response: (Int) -> String = { "page $it" },
    ) = consent.confirm(input, target, { model }, { check(enabled) }, { render() }) { chosen, page ->
        check(chosen == "chosen")
        calls.add(page)
        response(page)
    }

    @Test fun explicitConsentAndExactModelRequired() = runBlocking {
        for (value in listOf(OcrConsent(), OcrConsent(true), OcrConsent(false, true))) {
            check(runCatching { preview(value) }.isFailure)
        }
        enabled = false
        check(runCatching { preview() }.isFailure)
        enabled = true
        model = null
        check(runCatching { preview(target = null) }.isFailure)
        model = "different"
        check(runCatching { preview() }.isFailure)
        check(calls.isEmpty())
    }

    @Test fun rejectBeforeUpload() = runBlocking {
        for (pages in listOf(0, 6)) {
            check(runCatching { preview(input = PdfSelection(pdf.bytes, pages, null)) }.isFailure)
        }
        for (size in listOf(0, 2097153)) {
            check(runCatching { preview(input = PdfSelection(ByteArray(size), 1, null)) }.isFailure)
        }
        check(runCatching { preview(render = { listOf(1) }) }.isFailure)
        check(runCatching { preview(render = { error("bad page") }) }.isFailure)
        check(calls.isEmpty())
    }

    @Test fun sequentialPreviewOnly() = runBlocking {
        val input = PdfSelection(ByteArray(2097152), 5, "original")
        check(preview(input = input) == (1..5).joinToString("\n\n") { "page $it" })
        check(calls == (1..5).toList())
        check(input.localText == "original")
    }

    @Test fun stopWithoutRetry() = runBlocking {
        check(runCatching { preview { enabled = false; "page" } }.isFailure)
        check(calls == listOf(1))
        enabled = true
        check(runCatching { preview { error("failed") } }.isFailure)
        check(runCatching { preview { "" } }.isFailure)
        check(runCatching { preview { "a".repeat(LocalDocument.MAX_TEXT + 1) } }.isFailure)
        check(calls == listOf(1, 1, 1, 1))
    }

    @Test fun cancellationStopsNextPage() = runBlocking {
        val job = launch {
            preview { cancel(); "page" }
            error("unexpected preview")
        }
        job.join()
        check(job.isCancelled && calls == listOf(1))
        check(runCatching { preview { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }
}
