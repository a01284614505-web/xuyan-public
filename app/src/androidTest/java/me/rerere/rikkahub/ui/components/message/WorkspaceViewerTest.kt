package me.rerere.rikkahub.ui.components.message

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceViewerTest {
    @Suppress("DEPRECATION")
    @Test fun revokedAndFailedLaunchTokensCannotReopen() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        lateinit var token: Uri
        var failLaunch = false
        val capture = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                val view = checkNotNull(intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
                token = checkNotNull(view.data)
                check((view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
                check((view.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0)
                check(!failLaunch)
            }
        }
        fun read() = checkNotNull(app.contentResolver.openInputStream(token)).bufferedReader().use { it.readText() }
        val temp = File.createTempFile("fixture", ".txt", app.cacheDir)
        try {
            temp.writeText("synthetic")
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { file ->
                check(temp.delete())
                var allowed = true
                WorkspaceViewer.open(capture, "fixture.txt", file) { check(allowed) }
                assertEquals("synthetic", read())
                allowed = false
                assertTrue(runCatching { read() }.isFailure)
                allowed = true
                assertTrue(runCatching { read() }.isFailure)
                failLaunch = true
                assertTrue(runCatching { WorkspaceViewer.open(capture, "fixture.txt", file) {} }.isFailure)
                assertTrue(runCatching { read() }.isFailure)
            }
        } finally {
            temp.delete()
        }
    }
}
