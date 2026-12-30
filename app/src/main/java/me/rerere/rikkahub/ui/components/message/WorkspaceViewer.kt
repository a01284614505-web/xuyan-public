package me.rerere.rikkahub.ui.components.message

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Only an anonymous snapshot is shared. Death of this process invalidates every token. */
class WorkspaceViewer : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val entry = synchronized(entries) { active(uri) }
        // Recheck even if the chooser remained open while the user unbound the workspace.
        try {
            runBlocking(Dispatchers.IO) { withTimeout(3000L) { entry.verify() } }
        } catch (_: Exception) {
            revoke(requireNotNull(context), uri)
            throw FileNotFoundException()
        }
        return synchronized(entries) {
            val file = active(uri).file
            ParcelFileDescriptor.open(File("/proc/self/fd/${file.fd}"), ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    override fun getType(uri: Uri) = mime(uri)

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): MatrixCursor = synchronized(entries) {
        val entry = active(uri)
        val columns = listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val requested = projection?.filter { it in columns } ?: columns
        MatrixCursor(requested.toTypedArray()).apply {
            addRow(requested.map<String, Any?> { if (it == OpenableColumns.SIZE) entry.file.statSize else uri.lastPathSegment })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private const val TTL = 300_000L
        private data class Entry(val file: ParcelFileDescriptor, val until: Long, val verify: suspend () -> Unit)
        private val entries = mutableMapOf<Uri, Entry>()

        private fun active(uri: Uri) = entries[uri]?.takeIf { SystemClock.elapsedRealtime() < it.until }
            ?: throw FileNotFoundException()

        private fun mime(uri: Uri) = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty())
            ?: "application/octet-stream"

        private fun revoke(app: Context, uri: Uri) {
            val old = synchronized(entries) { entries.remove(uri) } ?: return
            runCatching { old.file.close() }
            runCatching { app.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }

        internal fun open(
            context: Context,
            name: String,
            file: ParcelFileDescriptor,
            verify: suspend () -> Unit,
        ) {
            val uri = Uri.Builder().scheme("content").authority("${context.packageName}.workspaceviewer")
                .appendPath(UUID.randomUUID().toString()).appendPath(name).build()
            val app = context.applicationContext
            synchronized(entries) {
                check(entries.size < 8)
                entries[uri] = Entry(ParcelFileDescriptor.dup(file.fileDescriptor), SystemClock.elapsedRealtime() + TTL, verify)
            }
            try {
                check(Handler(Looper.getMainLooper()).postDelayed({ revoke(app, uri) }, TTL))
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(uri))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(view, null))
            } catch (failure: Throwable) {
                revoke(app, uri)
                throw failure
            }
        }
    }
}
