package me.rerere.rikkahub.data.plugin

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.rikkahub.data.ai.transformers.OcrTransformer
import java.io.File
import java.io.OutputStream

internal suspend fun PdfSelection.recognize(
    cacheDir: File,
    consent: OcrConsent,
    target: OcrTransformer.Target,
    checkEnabled: () -> Unit,
): String {
    val files = mutableListOf<File>()
    fun temporary(extension: String) = File.createTempFile("doc-ocr-", extension, cacheDir).also { files.add(it) }
    try {
        return consent.confirm(this, target, OcrTransformer::documentTarget, checkEnabled, render = {
            val snapshot = temporary(".pdf").also { it.writeBytes(bytes) }
            ParcelFileDescriptor.open(snapshot, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    check(renderer.pageCount == pages)
                    List(pages) { index ->
                        currentCoroutineContext().ensureActive()
                        checkEnabled()
                        val file = temporary(".jpg")
                        renderer.openPage(index).use { it.saveImage(file) }
                        Uri.fromFile(file).toString()
                    }
                }
            }
        }, recognize = OcrTransformer::transcribePage)
    } finally {
        files.forEach { it.delete() }
    }
}

private fun PdfRenderer.Page.saveImage(file: File) {
    require(width > 0 && height > 0)
    val scale = 1536.0 / maxOf(width, height)
    val bitmap = Bitmap.createBitmap(
        (width * scale).toInt().coerceIn(1, 1536),
        (height * scale).toInt().coerceIn(1, 1536),
        Bitmap.Config.ARGB_8888,
    )
    try {
        require(bitmap.allocationByteCount <= 9 * 1024 * 1024)
        bitmap.eraseColor(Color.WHITE)
        render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        file.outputStream().use { output ->
            val bounded = object : OutputStream() {
                var remaining = 2 * 1024 * 1024
                override fun write(b: Int) {
                    require(remaining-- > 0)
                    output.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    require(len <= remaining)
                    remaining -= len
                    output.write(b, off, len)
                }
            }
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bounded))
        }
        check(file.length() in 1L..2097152L)
    } finally {
        bitmap.recycle()
    }
}
