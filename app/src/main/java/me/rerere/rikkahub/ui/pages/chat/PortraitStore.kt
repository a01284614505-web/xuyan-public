package me.rerere.rikkahub.ui.pages.chat

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.InputStream
import java.io.OutputStream

internal class LocalPortraitPicker : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

internal class PortraitStore(context: Context, key: String) {
    private val directory = File(context.noBackupFilesDir, "portraits/$key")
    private val settings = AtomicFile(File(directory, "settings"))
    private fun image(slot: Int) = AtomicFile(File(directory, "$slot.png"))

    fun load() = try {
        settings.openRead().use { PortraitConfig.read(it) }
    } catch (_: Exception) {
        PortraitConfig()
    }

    fun save(config: PortraitConfig) = settings.replace(config::write)

    fun read(slot: Int) = try {
        image(slot).openRead().use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) {
        null
    }

    fun remove(slot: Int) {
        val file = image(slot)
        file.delete()
        check(!file.baseFile.exists())
    }

    fun importImage(context: Context, slot: Int, uri: Uri) {
        require(uri.scheme == "content")
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use(InputStream::portraitBytes)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        with(options) {
            require(validPortrait(outMimeType, outWidth, outHeight, bytes.size))
            inJustDecodeBounds = false
            inSampleSize = 1
            while (maxOf(outWidth, outHeight) / inSampleSize > 1024) inSampleSize *= 2
        }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        try {
            image(slot).replace { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun AtomicFile.replace(write: (OutputStream) -> Unit) {
        val stream = startWrite()
        try {
            write(stream)
            finishWrite(stream)
        } catch (e: Exception) {
            failWrite(stream)
            throw e
        }
    }
}
