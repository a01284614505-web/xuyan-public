package me.rerere.rikkahub.data.plugin

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.document.LocalDocument

internal class PdfSelection(val bytes: ByteArray, val pages: Int, val localText: String?) {
    val eligible get() = pages in 1..5 && bytes.size in 1..(2 * 1024 * 1024)
}

internal data class OcrConsent(val selected: Boolean = false, val acknowledged: Boolean = false) {
    suspend fun <T : Any, Image> confirm(
        pdf: PdfSelection,
        target: T?,
        currentTarget: () -> T?,
        checkEnabled: () -> Unit,
        render: suspend () -> List<Image>,
        recognize: suspend (T, Image) -> String,
    ): String {
        check(selected && acknowledged && pdf.eligible)
        checkNotNull(target)
        suspend fun guard() {
            currentCoroutineContext().ensureActive()
            checkEnabled()
            check(target == currentTarget())
        }
        guard()
        // Preflight every page before sending any of them.
        val images = render()
        check(images.size == pdf.pages)
        val preview = StringBuilder()
        for (image in images) {
            guard()
            val text = recognize(target, image)
            guard()
            LocalDocument.validate(text)
            if (preview.isNotEmpty()) preview.append("\n\n")
            require(text.length <= LocalDocument.MAX_TEXT - preview.length)
            preview.append(text)
        }
        return preview.toString()
    }
}
